package com.torrentbox.personal.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * DataStore-backed app preferences. Used for:
 *   • Telemetry opt-in/out flag (default on)
 *   • Persisted session id (so a device has a stable identifier across launches)
 *   • First-launch banner flag
 */
private val Context.dataStore by preferencesDataStore(name = "torrentbox_prefs")

object AppPrefs {
    private val KEY_TELEMETRY_ENABLED = booleanPreferencesKey("telemetry_enabled")
    private val KEY_SESSION_ID = stringPreferencesKey("telemetry_sid")
    private val KEY_SESSION_STARTED_AT = longPreferencesKey("telemetry_started_at")
    private val KEY_PRIVACY_BANNER_SEEN = booleanPreferencesKey("privacy_banner_seen")
    private val KEY_FOLDER_SOURCES = stringPreferencesKey("folder_sources_json")
    private val KEY_FOLDERS_INITIALIZED = booleanPreferencesKey("folders_initialized")
    private val KEY_REQUIRE_PIN = booleanPreferencesKey("require_pin")
    private val KEY_TRUSTED_DEVICES = stringPreferencesKey("trusted_devices_json")
    private val KEY_STRICT_MODE = booleanPreferencesKey("strict_mode")
    private val KEY_HTTPS_ENABLED = booleanPreferencesKey("https_enabled")
    private val KEY_CLOUD_DEST_URI = stringPreferencesKey("cloud_dest_uri")
    private val KEY_CLOUD_DEST_LABEL = stringPreferencesKey("cloud_dest_label")
    private val KEY_CLOUD_AUTO_UPLOAD = booleanPreferencesKey("cloud_auto_upload")

    fun telemetryEnabled(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[KEY_TELEMETRY_ENABLED] ?: true /* default on */ }

    suspend fun setTelemetryEnabled(context: Context, value: Boolean) {
        context.dataStore.edit { it[KEY_TELEMETRY_ENABLED] = value }
    }

    fun sessionId(context: Context): Flow<String?> =
        context.dataStore.data.map { it[KEY_SESSION_ID] }

    suspend fun setSessionId(context: Context, sid: String, startedAt: Long) {
        context.dataStore.edit {
            it[KEY_SESSION_ID] = sid
            it[KEY_SESSION_STARTED_AT] = startedAt
        }
    }

    suspend fun clearSession(context: Context) {
        context.dataStore.edit {
            it.remove(KEY_SESSION_ID)
            it.remove(KEY_SESSION_STARTED_AT)
        }
    }

    fun sessionStartedAt(context: Context): Flow<Long?> =
        context.dataStore.data.map { it[KEY_SESSION_STARTED_AT] }

    fun privacyBannerSeen(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[KEY_PRIVACY_BANNER_SEEN] ?: false }

    suspend fun setPrivacyBannerSeen(context: Context) {
        context.dataStore.edit { it[KEY_PRIVACY_BANNER_SEEN] = true }
    }

    fun folderSourcesJson(context: Context): Flow<String?> =
        context.dataStore.data.map { it[KEY_FOLDER_SOURCES] }

    suspend fun setFolderSourcesJson(context: Context, json: String) {
        context.dataStore.edit { it[KEY_FOLDER_SOURCES] = json }
    }

    fun foldersInitialized(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[KEY_FOLDERS_INITIALIZED] ?: false }

    suspend fun setFoldersInitialized(context: Context) {
        context.dataStore.edit { it[KEY_FOLDERS_INITIALIZED] = true }
    }

    /** Whether the LAN server requires a 6-digit PIN to browse. Default on. */
    fun requirePin(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[KEY_REQUIRE_PIN] ?: true }

    suspend fun setRequirePin(context: Context, value: Boolean) {
        context.dataStore.edit { it[KEY_REQUIRE_PIN] = value }
    }

    fun trustedDevicesJson(context: Context): Flow<String?> =
        context.dataStore.data.map { it[KEY_TRUSTED_DEVICES] }

    suspend fun setTrustedDevicesJson(context: Context, json: String) {
        context.dataStore.edit { it[KEY_TRUSTED_DEVICES] = json }
    }

    /**
     * Strict mode: when enabled, the PIN alone isn't enough for a new peer —
     * the sender must also tap "Allow" on an in-app dialog before access is
     * granted. Devices already trusted skip this step. Default: off.
     */
    fun strictMode(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[KEY_STRICT_MODE] ?: false }

    suspend fun setStrictMode(context: Context, value: Boolean) {
        context.dataStore.edit { it[KEY_STRICT_MODE] = value }
    }

    /**
     * Whether to serve HTTPS (with a locally-generated self-signed cert) in
     * addition to plain HTTP. Default: off. Browsers will show a "not
     * private" warning the first time because the cert isn't CA-signed.
     */
    fun httpsEnabled(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[KEY_HTTPS_ENABLED] ?: false }

    suspend fun setHttpsEnabled(context: Context, value: Boolean) {
        context.dataStore.edit { it[KEY_HTTPS_ENABLED] = value }
    }

    /** Persisted SAF tree URI that auto-uploads target. Null if user hasn't picked one. */
    fun cloudDestUri(context: Context): Flow<String?> =
        context.dataStore.data.map { it[KEY_CLOUD_DEST_URI] }

    /** Friendly label derived from the picked URI (e.g. "Drive · TorrentBox"). */
    fun cloudDestLabel(context: Context): Flow<String?> =
        context.dataStore.data.map { it[KEY_CLOUD_DEST_LABEL] }

    suspend fun setCloudDest(context: Context, uri: String?, label: String?) {
        context.dataStore.edit {
            if (uri == null) {
                it.remove(KEY_CLOUD_DEST_URI)
                it.remove(KEY_CLOUD_DEST_LABEL)
            } else {
                it[KEY_CLOUD_DEST_URI] = uri
                if (label != null) it[KEY_CLOUD_DEST_LABEL] = label
            }
        }
    }

    /** Whether to auto-upload every received file to the picked destination. Default on after a pick. */
    fun cloudAutoUpload(context: Context): Flow<Boolean> =
        context.dataStore.data.map { it[KEY_CLOUD_AUTO_UPLOAD] ?: true }

    suspend fun setCloudAutoUpload(context: Context, value: Boolean) {
        context.dataStore.edit { it[KEY_CLOUD_AUTO_UPLOAD] = value }
    }
}
