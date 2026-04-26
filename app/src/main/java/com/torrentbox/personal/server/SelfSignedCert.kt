package com.torrentbox.personal.server

import android.content.Context
import android.util.Log
import io.ktor.network.tls.certificates.buildKeyStore
import io.ktor.network.tls.certificates.saveToFile
import java.io.File
import java.security.KeyStore

/**
 * Manages a per-install self-signed TLS certificate so we can serve HTTPS on
 * the LAN. The keystore is persisted in the app's private files dir so the
 * same cert is reused across restarts — otherwise every "this connection is
 * not private" click the user made would need to be redone every launch.
 *
 * ⚠ Self-signed = browsers will show a warning the first time. That's
 * unavoidable without a real CA. See the HTTPS toggle in Settings for docs.
 */
object SelfSignedCert {

    private const val TAG = "SelfSignedCert"
    private const val ALIAS = "zipshare"
    private const val KEY_PASSWORD = "zipshare"
    private const val STORE_PASSWORD = "zipshare"

    fun load(context: Context): KeyStore {
        val file = File(context.filesDir, "tls/torrentbox-keystore.jks")
        if (file.exists()) {
            return try {
                KeyStore.getInstance("JKS").apply {
                    file.inputStream().use { load(it, STORE_PASSWORD.toCharArray()) }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Existing keystore invalid, regenerating", t)
                generateAndSave(file)
            }
        }
        return generateAndSave(file)
    }

    private fun generateAndSave(file: File): KeyStore {
        file.parentFile?.mkdirs()
        val keystore = buildKeyStore {
            certificate(ALIAS) {
                password = KEY_PASSWORD
                domains = listOf("localhost", "127.0.0.1")
                // Sadly we can't hardcode the LAN IP at generation time (it
                // might change). That's fine — browsers warn either way on
                // self-signed certs, and an IP-match mismatch adds one extra
                // "connect anyway" click but no functional problem.
            }
        }
        keystore.saveToFile(file, STORE_PASSWORD)
        Log.i(TAG, "Generated new self-signed cert at ${file.absolutePath}")
        return keystore
    }

    const val alias = ALIAS
    val keyPassword: CharArray get() = KEY_PASSWORD.toCharArray()
    val storePassword: CharArray get() = STORE_PASSWORD.toCharArray()
}
