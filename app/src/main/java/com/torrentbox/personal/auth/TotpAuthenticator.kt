package com.torrentbox.personal.auth

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * RFC 6238 TOTP (Time-based One-Time Password) — compatible with Google
 * Authenticator, Authy, Microsoft Authenticator, Aegis, Bitwarden, 1Password,
 * etc. Uses HMAC-SHA1 with a 30-second step and 6 digits (the universal
 * defaults that the `otpauth://` URI standard expects when the corresponding
 * parameters are omitted).
 *
 *   • Secret: 20 random bytes (SHA-1 block size) encoded as Base32
 *   • Time step: 30 seconds
 *   • Digits: 6
 *   • Drift tolerance: ±1 window (so up to ±30 s of clock skew accepted)
 *
 * Pure Kotlin; no external deps beyond JDK crypto.
 */
object TotpAuthenticator {

    private const val DIGITS = 6
    private const val STEP_SECONDS = 30L
    private const val SECRET_BYTES = 20
    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    private val rng = SecureRandom()

    /** Generate a new 20-byte random secret, returned as Base32 text. */
    fun generateSecret(): String {
        val bytes = ByteArray(SECRET_BYTES)
        rng.nextBytes(bytes)
        return toBase32(bytes)
    }

    /**
     * Compute the 6-digit code for the given [secret] at [timeMillis] (defaults
     * to now). Returned as a zero-padded 6-character string.
     */
    fun code(secret: String, timeMillis: Long = System.currentTimeMillis()): String {
        val key = fromBase32(secret) ?: return "------"
        val counter = timeMillis / 1000L / STEP_SECONDS
        return hotp(key, counter)
    }

    /**
     * Verify a user-submitted [code] against [secret]. Accepts the current
     * window plus ±[drift] windows (default 1 = ±30 s) to tolerate minor
     * clock skew between the phone and the authenticator app's device.
     *
     * Returns true if the code matches in any of the checked windows.
     */
    fun verify(
        secret: String,
        code: String,
        drift: Int = 1,
        timeMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val cleaned = code.trim().replace(" ", "")
        if (cleaned.length != DIGITS || !cleaned.all { it.isDigit() }) return false
        val key = fromBase32(secret) ?: return false
        val baseCounter = timeMillis / 1000L / STEP_SECONDS
        val attemptBytes = cleaned.toByteArray()
        for (offset in -drift..drift) {
            val expected = hotp(key, baseCounter + offset).toByteArray()
            if (constantTimeEquals(attemptBytes, expected)) return true
        }
        return false
    }

    /**
     * Build an otpauth:// URI for QR-code enrollment. Authenticator apps read
     * this and set up an entry labelled "issuer: account".
     *
     *   otpauth://totp/TorrentBox:MyPhone?secret=XXX&issuer=TorrentBox&algorithm=SHA1&digits=6&period=30
     */
    fun buildOtpauthUri(secret: String, account: String, issuer: String): String {
        val safeIssuer = URLEncoder.encode(issuer, "UTF-8")
        val safeAccount = URLEncoder.encode(account, "UTF-8")
        val label = "$safeIssuer:$safeAccount"
        return "otpauth://totp/$label" +
            "?secret=$secret" +
            "&issuer=$safeIssuer" +
            "&algorithm=SHA1" +
            "&digits=$DIGITS" +
            "&period=$STEP_SECONDS"
    }

    /** Pretty-print a Base32 secret in 4-char groups for manual entry. */
    fun formatSecretForDisplay(secret: String): String {
        return secret.chunked(4).joinToString(" ")
    }

    // ---------------- HOTP ----------------

    private fun hotp(key: ByteArray, counter: Long): String {
        val buf = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val hash = mac.doFinal(buf)
        // Dynamic truncation per RFC 4226 §5.3
        val offset = (hash[hash.size - 1].toInt() and 0x0f)
        val binCode = ((hash[offset].toInt() and 0x7f) shl 24) or
            ((hash[offset + 1].toInt() and 0xff) shl 16) or
            ((hash[offset + 2].toInt() and 0xff) shl 8) or
            (hash[offset + 3].toInt() and 0xff)
        val mod = 1_000_000 // 10^6 — 6 digits
        val otp = binCode % mod
        return otp.toString().padStart(DIGITS, '0')
    }

    // ---------------- Base32 ----------------

    private fun toBase32(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder()
        var buffer = 0
        var bitsLeft = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xff)
            bitsLeft += 8
            while (bitsLeft >= 5) {
                val idx = (buffer shr (bitsLeft - 5)) and 0x1f
                sb.append(BASE32_ALPHABET[idx])
                bitsLeft -= 5
            }
        }
        if (bitsLeft > 0) {
            val idx = (buffer shl (5 - bitsLeft)) and 0x1f
            sb.append(BASE32_ALPHABET[idx])
        }
        // Google Authenticator and similar apps don't require padding; we
        // omit it here to match the convention used by their own issued secrets.
        return sb.toString()
    }

    private fun fromBase32(s: String): ByteArray? {
        if (s.isBlank()) return null
        val clean = s.uppercase().replace(" ", "").replace("=", "")
        if (clean.isEmpty()) return null
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bitsLeft = 0
        for (c in clean) {
            val idx = BASE32_ALPHABET.indexOf(c)
            if (idx < 0) return null
            buffer = (buffer shl 5) or idx
            bitsLeft += 5
            if (bitsLeft >= 8) {
                val byte = (buffer shr (bitsLeft - 8)) and 0xff
                out.write(byte)
                bitsLeft -= 8
            }
        }
        return out.toByteArray()
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].toInt() xor b[i].toInt())
        return r == 0
    }
}
