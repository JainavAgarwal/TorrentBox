package com.torrentbox.personal.server

import android.content.Context
import android.util.Log
import com.torrentbox.personal.auth.TotpAuthenticator
import com.torrentbox.personal.auth.TotpStore
import com.torrentbox.personal.data.TransferRepository
import com.torrentbox.personal.data.TrustedDevice
import com.torrentbox.personal.data.TrustedDeviceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticates peers on the HTTP server using a Google Authenticator
 * compatible TOTP (6-digit rotating code, HMAC-SHA1, 30-second window).
 *
 * The class is still named `PinAuth` for historical compatibility with the
 * rest of the codebase, but as of v0.3.0 the 6-digit PIN model is gone. The
 * receiver enters a code from their authenticator app; if it verifies, a
 * 24-hour signed session cookie is issued.
 *
 * Two tokens:
 *   • sid  — session id, valid for 24 h after a successful TOTP verification.
 *   • tdid — trusted-device id, valid across server restarts (up to 30 days).
 *            Only issued if the peer ticks "Remember this device".
 *
 * Cookies are HMAC-SHA256 signed with a server-per-start secret so they
 * can't be forged even if the peer knows the token id.
 *
 * Recovery codes (generated at enrollment) are accepted in place of a TOTP
 * code; each code can only be used once and is then invalidated.
 */
class PinAuth(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
) {
    companion object {
        private const val TAG = "PinAuth"
        const val COOKIE_SID = "zs_sid"
        const val COOKIE_TDID = "zs_tdid"
        private const val SESSION_TTL_MS = 24L * 60 * 60 * 1000  // 24 h — user's spec
        const val TRUSTED_TTL_MS = 30L * 24 * 60 * 60 * 1000     // 30 days
        private const val RATE_LIMIT_FAILS = 5
        private const val RATE_LIMIT_WINDOW_MS = 60_000L         // per-minute sliding window
        private const val RATE_LIMIT_LOCKOUT_MS = 5 * 60_000L    // 5-min lockout
    }

    private val rng = SecureRandom()

    // Per-server-instance HMAC key: restart invalidates old sids. Trusted
    // device tokens are resolved against persistent storage separately.
    private val hmacKey: ByteArray = ByteArray(32).also { rng.nextBytes(it) }

    // Session store: sidId -> expiry timestamp (ms).
    private val sessions = ConcurrentHashMap<String, Long>()

    // Rate limiting: ip -> list of failed attempt timestamps + lockout expiry.
    private val rateState = ConcurrentHashMap<String, RateEntry>()
    private data class RateEntry(val fails: MutableList<Long>, var lockedUntil: Long = 0L)

    init {
        // Hydrate enrollment + trusted-devices in the background so request
        // handling doesn't block on storage on the first request.
        scope.launch {
            try { TotpStore.hydrate(context) } catch (_: Throwable) {}
            try { TrustedDeviceStore.load(context) } catch (_: Throwable) {}
        }
    }

    /** Wipe ALL sessions (keeps trusted-device list). */
    fun revokeAllSessions() {
        sessions.clear()
    }

    // ---------------- Verification ----------------

    /**
     * Attempt to unlock with a TOTP [code] from an authenticator app
     * (or a one-time recovery code). Issues a 24-hour session cookie on
     * success.
     */
    suspend fun unlock(
        code: String,
        remember: Boolean,
        clientIp: String,
        userAgent: String
    ): AuthResult {
        if (isRateLimited(clientIp)) {
            return AuthResult.RateLimited
        }
        val secret = TotpStore.getSecret(context)
        if (secret.isNullOrBlank()) {
            return AuthResult.NotEnrolled
        }

        val cleaned = code.trim().replace(" ", "").replace("-", "")
        val totpOk = TotpAuthenticator.verify(secret, cleaned)
        val recoveryOk = !totpOk && TotpStore.consumeRecoveryCode(context, cleaned)

        if (!totpOk && !recoveryOk) {
            recordFailure(clientIp)
            return AuthResult.BadCode(remainingAttempts = remainingAttempts(clientIp))
        }
        // Success — clear rate-limit state and mark the store as used.
        rateState.remove(clientIp)
        TotpStore.markUsed(context)

        val sid = issueSession()
        val tdid = if (remember) issueTrustedToken(userAgent) else null
        Log.i(TAG, "Unlock ok (method=${if (totpOk) "totp" else "recovery"}, remember=$remember)")
        return AuthResult.Success(sidCookie = sid, tdidCookie = tdid)
    }

    /**
     * Checks if a peer is already authenticated via sid (session) or tdid
     * (long-lived trusted device). Returns a new tdid if the old one should
     * be rotated (rolling refresh) — caller should set it as a cookie.
     */
    suspend fun validate(sidCookie: String?, tdidCookie: String?): ValidateResult {
        // Try sid first (fast, in-memory).
        if (sidCookie != null && isSidValid(sidCookie)) {
            return ValidateResult.Authorized()
        }
        // Try tdid (persisted, slower).
        if (tdidCookie != null) {
            val tdOk = isTdidValid(tdidCookie)
            if (tdOk != null) {
                // Rotate: invalidate old, issue new. Same session cookie bumps.
                val newTd = rotateTrustedToken(tdOk)
                val newSid = issueSession()
                return ValidateResult.Authorized(
                    newSidCookie = newSid,
                    newTdidCookie = newTd
                )
            }
        }
        return ValidateResult.Unauthorized
    }

    // ---------------- Token internals ----------------

    private fun issueSession(): String {
        val id = randomTokenHex(16)
        sessions[id] = System.currentTimeMillis() + SESSION_TTL_MS
        return sign(id)
    }

    private fun isSidValid(cookie: String): Boolean {
        val id = unsign(cookie) ?: return false
        val exp = sessions[id] ?: return false
        if (System.currentTimeMillis() > exp) {
            sessions.remove(id)
            return false
        }
        return true
    }

    private suspend fun issueTrustedToken(userAgent: String): String {
        val raw = randomTokenHex(24)
        val hash = sha256Hex(raw)
        val label = deriveLabel(userAgent)
        val now = System.currentTimeMillis()
        val entry = TrustedDevice(
            id = hash,
            label = label,
            firstSeenAt = now,
            lastUsedAt = now,
            userAgentSample = userAgent.take(120)
        )
        TrustedDeviceStore.add(context, entry)
        return sign(raw)
    }

    /** Returns the TrustedDevice hash id if valid (pre-rotation), else null. */
    private suspend fun isTdidValid(cookie: String): String? {
        val raw = unsign(cookie) ?: return null
        val hash = sha256Hex(raw)
        val device = TrustedDeviceStore.get(context, hash) ?: return null
        if (System.currentTimeMillis() - device.lastUsedAt > TRUSTED_TTL_MS) {
            TrustedDeviceStore.remove(context, hash)
            return null
        }
        return hash
    }

    private suspend fun rotateTrustedToken(oldHash: String): String {
        // Issue new raw token, replace old entry's id with new hash.
        val newRaw = randomTokenHex(24)
        val newHash = sha256Hex(newRaw)
        val updated = TrustedDeviceStore.get(context, oldHash)?.copy(
            id = newHash,
            lastUsedAt = System.currentTimeMillis()
        )
        if (updated != null) {
            TrustedDeviceStore.remove(context, oldHash)
            TrustedDeviceStore.add(context, updated)
        }
        return sign(newRaw)
    }

    // ---------------- Helpers ----------------

    private fun randomTokenHex(bytes: Int): String {
        val b = ByteArray(bytes)
        rng.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun sign(raw: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
        val sig = mac.doFinal(raw.toByteArray()).joinToString("") { "%02x".format(it) }
        // Keep it reasonably short — first 32 hex chars of HMAC is 128-bit MAC.
        return "$raw.${sig.substring(0, 32)}"
    }

    private fun unsign(cookie: String): String? {
        val dot = cookie.lastIndexOf('.')
        if (dot <= 0) return null
        val raw = cookie.substring(0, dot)
        val given = cookie.substring(dot + 1)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
        val expected = mac.doFinal(raw.toByteArray()).joinToString("") { "%02x".format(it) }
            .substring(0, 32)
        return if (constantTimeEquals(given, expected)) raw else null
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].code xor b[i].code)
        return r == 0
    }

    private fun sha256Hex(s: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun deriveLabel(ua: String): String {
        val lower = ua.lowercase()
        val browser = when {
            "edg/" in lower -> "Edge"
            "opr/" in lower || "opera" in lower -> "Opera"
            "chrome" in lower && "chromium" !in lower -> "Chrome"
            "firefox" in lower -> "Firefox"
            "safari" in lower -> "Safari"
            else -> "Browser"
        }
        val os = when {
            "iphone" in lower -> "iPhone"
            "ipad" in lower -> "iPad"
            "android" in lower -> "Android"
            "mac os x" in lower || "macintosh" in lower -> "Mac"
            "windows" in lower -> "Windows"
            "linux" in lower -> "Linux"
            else -> "Device"
        }
        return "$browser on $os"
    }

    // ---------------- Rate limiting ----------------

    private fun isRateLimited(ip: String): Boolean {
        val entry = rateState[ip] ?: return false
        return entry.lockedUntil > System.currentTimeMillis()
    }

    private fun recordFailure(ip: String) {
        val now = System.currentTimeMillis()
        val entry = rateState.getOrPut(ip) { RateEntry(mutableListOf()) }
        synchronized(entry) {
            entry.fails.add(now)
            entry.fails.removeAll { now - it > RATE_LIMIT_WINDOW_MS }
            if (entry.fails.size >= RATE_LIMIT_FAILS) {
                entry.lockedUntil = now + RATE_LIMIT_LOCKOUT_MS
                Log.w(TAG, "Rate-limited $ip for 5 min (too many bad codes)")
            }
        }
    }

    private fun remainingAttempts(ip: String): Int {
        val entry = rateState[ip] ?: return RATE_LIMIT_FAILS
        return (RATE_LIMIT_FAILS - entry.fails.size).coerceAtLeast(0)
    }
}

/** Result of an unlock attempt. */
sealed class AuthResult {
    data class Success(val sidCookie: String, val tdidCookie: String?) : AuthResult()
    data class BadCode(val remainingAttempts: Int) : AuthResult()
    /** Server is not enrolled — peer must be redirected to /enroll on the phone. */
    object NotEnrolled : AuthResult()
    object RateLimited : AuthResult()
}

/** Result of checking a cookie for validity. */
sealed class ValidateResult {
    /** May optionally include new cookies to rotate. */
    data class Authorized(
        val newSidCookie: String? = null,
        val newTdidCookie: String? = null
    ) : ValidateResult()
    object Unauthorized : ValidateResult()
}
