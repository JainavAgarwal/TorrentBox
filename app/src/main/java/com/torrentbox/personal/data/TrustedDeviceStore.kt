package com.torrentbox.personal.data

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * A browser/device that has been granted long-lived trust to skip the PIN
 * unlock step on the LAN server. Stored hashed (id = sha256 of raw token)
 * so a backup/export never reveals bearer tokens.
 */
data class TrustedDevice(
    val id: String,             // sha256 hex of the raw token
    val label: String,          // e.g. "Chrome on Mac"
    val firstSeenAt: Long,
    val lastUsedAt: Long,
    val userAgentSample: String // truncated UA string for diagnostics
)

/**
 * DataStore-backed persistence for trusted devices. Single-file JSON array.
 * Writes are serialized through a Mutex to avoid racey overwrites when
 * multiple browsers hit the server concurrently.
 */
object TrustedDeviceStore {

    private val mutex = Mutex()

    /** Loads current list from disk and publishes it to the repository. */
    suspend fun load(context: Context): List<TrustedDevice> {
        val json = AppPrefs.trustedDevicesJson(context).first()
        val list = parse(json)
        TransferRepository.setTrustedDevices(list)
        return list
    }

    suspend fun get(context: Context, id: String): TrustedDevice? {
        return current(context).firstOrNull { it.id == id }
    }

    suspend fun add(context: Context, device: TrustedDevice) = mutex.withLock {
        val list = current(context).filterNot { it.id == device.id } + device
        persist(context, list)
    }

    suspend fun remove(context: Context, id: String) = mutex.withLock {
        val list = current(context).filterNot { it.id == id }
        persist(context, list)
    }

    suspend fun clearAll(context: Context) = mutex.withLock {
        persist(context, emptyList())
    }

    private suspend fun current(context: Context): List<TrustedDevice> {
        // Prefer already-loaded repository copy for speed, fall back to disk.
        val cached = TransferRepository.trustedDevices.value
        if (cached.isNotEmpty()) return cached
        return load(context)
    }

    private suspend fun persist(context: Context, list: List<TrustedDevice>) {
        val arr = JSONArray()
        list.forEach { d ->
            arr.put(JSONObject().apply {
                put("id", d.id)
                put("label", d.label)
                put("firstSeenAt", d.firstSeenAt)
                put("lastUsedAt", d.lastUsedAt)
                put("ua", d.userAgentSample)
            })
        }
        AppPrefs.setTrustedDevicesJson(context, arr.toString())
        TransferRepository.setTrustedDevices(list)
    }

    private fun parse(json: String?): List<TrustedDevice> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                TrustedDevice(
                    id = o.optString("id").ifBlank { return@mapNotNull null },
                    label = o.optString("label", "Trusted device"),
                    firstSeenAt = o.optLong("firstSeenAt"),
                    lastUsedAt = o.optLong("lastUsedAt"),
                    userAgentSample = o.optString("ua")
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
