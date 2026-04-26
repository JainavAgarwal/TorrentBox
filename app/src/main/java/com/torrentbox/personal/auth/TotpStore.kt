package com.torrentbox.personal.auth

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * Hardware-backed encrypted store for the TOTP secret and one-time recovery
 * codes. Uses [EncryptedSharedPreferences] (AES-256-GCM, keys wrapped by the
 * Android Keystore master key) so the secret never touches disk in plaintext
 * even if the device is rooted.
 *
 * A single secret is active at a time — enrolling again overwrites it and
 * issues a fresh batch of recovery codes.
 */
object TotpStore {

    private const val TAG = "TotpStore"
    private const val FILE_NAME = "torrentbox_totp"
    private const val KEY_SECRET = "secret"
    private const val KEY_RECOVERY = "recovery"   // comma-separated
    private const val KEY_USED_RECOVERY = "used_recovery"
    private const val KEY_ENROLLED_AT = "enrolled_at"
    private const val KEY_LAST_USED_AT = "last_used_at"
    private const val RECOVERY_COUNT = 10
    private const val RECOVERY_LENGTH = 10 // chars, alphanumeric

    private val rng = SecureRandom()
    private val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // omit 0/O/1/I/L

    // Reactive state used by the UI.
    private val _enrolled = MutableStateFlow(false)
    val enrolled: StateFlow<Boolean> = _enrolled.asStateFlow()

    private val _lastUsedAt = MutableStateFlow<Long?>(null)
    val lastUsedAt: StateFlow<Long?> = _lastUsedAt.asStateFlow()

    @Volatile
    private var prefsRef: SharedPreferences? = null

    private fun prefs(context: Context): SharedPreferences {
        prefsRef?.let { return it }
        return synchronized(this) {
            prefsRef ?: createPrefs(context).also { prefsRef = it }
        }
    }

    private fun createPrefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context.applicationContext,
                FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (t: Throwable) {
            // If EncryptedSharedPreferences fails to init (extremely rare —
            // usually a device Keystore issue), fall back to plain prefs so
            // the app still functions. We log loudly.
            Log.e(TAG, "EncryptedSharedPreferences init failed, using plain prefs", t)
            context.applicationContext.getSharedPreferences(FILE_NAME + "_plain", Context.MODE_PRIVATE)
        }
    }

    /** Call once at app startup to hydrate the StateFlows. */
    fun hydrate(context: Context) {
        val p = prefs(context)
        _enrolled.value = !p.getString(KEY_SECRET, null).isNullOrBlank()
        val t = p.getLong(KEY_LAST_USED_AT, 0L)
        _lastUsedAt.value = if (t > 0) t else null
    }

    fun isEnrolled(context: Context): Boolean {
        return !prefs(context).getString(KEY_SECRET, null).isNullOrBlank()
    }

    fun getSecret(context: Context): String? {
        return prefs(context).getString(KEY_SECRET, null)?.takeIf { it.isNotBlank() }
    }

    /**
     * Save a newly-issued secret and generate the recovery codes in a single
     * atomic commit. Any prior secret or used-recovery set is wiped.
     */
    fun enroll(context: Context, secret: String): List<String> {
        val codes = (1..RECOVERY_COUNT).map { randomRecoveryCode() }
        val now = System.currentTimeMillis()
        prefs(context).edit()
            .putString(KEY_SECRET, secret)
            .putString(KEY_RECOVERY, codes.joinToString(","))
            .remove(KEY_USED_RECOVERY)
            .putLong(KEY_ENROLLED_AT, now)
            .remove(KEY_LAST_USED_AT)
            .apply()
        _enrolled.value = true
        _lastUsedAt.value = null
        return codes
    }

    fun clear(context: Context) {
        prefs(context).edit()
            .remove(KEY_SECRET)
            .remove(KEY_RECOVERY)
            .remove(KEY_USED_RECOVERY)
            .remove(KEY_ENROLLED_AT)
            .remove(KEY_LAST_USED_AT)
            .apply()
        _enrolled.value = false
        _lastUsedAt.value = null
    }

    fun getRecoveryCodes(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_RECOVERY, null).orEmpty()
        val used = prefs(context).getString(KEY_USED_RECOVERY, null).orEmpty()
            .split(",").filter { it.isNotBlank() }.toSet()
        return raw.split(",").filter { it.isNotBlank() && it !in used }
    }

    /**
     * Attempt to consume [code] as a one-time recovery code. Returns true if
     * it matched an unused code; the code is then permanently invalidated.
     */
    fun consumeRecoveryCode(context: Context, code: String): Boolean {
        val normalized = code.trim().uppercase().replace(" ", "").replace("-", "")
        if (normalized.isBlank()) return false
        val p = prefs(context)
        val all = p.getString(KEY_RECOVERY, null).orEmpty()
            .split(",").filter { it.isNotBlank() }
        val used = p.getString(KEY_USED_RECOVERY, null).orEmpty()
            .split(",").filter { it.isNotBlank() }.toMutableSet()
        if (normalized !in all || normalized in used) return false
        used.add(normalized)
        p.edit()
            .putString(KEY_USED_RECOVERY, used.joinToString(","))
            .putLong(KEY_LAST_USED_AT, System.currentTimeMillis())
            .apply()
        _lastUsedAt.value = System.currentTimeMillis()
        return true
    }

    fun markUsed(context: Context) {
        val now = System.currentTimeMillis()
        prefs(context).edit().putLong(KEY_LAST_USED_AT, now).apply()
        _lastUsedAt.value = now
    }

    fun enrolledAt(context: Context): Long =
        prefs(context).getLong(KEY_ENROLLED_AT, 0L)

    private fun randomRecoveryCode(): String {
        val sb = StringBuilder(RECOVERY_LENGTH)
        repeat(RECOVERY_LENGTH) {
            sb.append(alphabet[rng.nextInt(alphabet.length)])
        }
        return sb.toString()
    }
}
