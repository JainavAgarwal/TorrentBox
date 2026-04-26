package com.torrentbox.personal.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Single source of truth for the app's transfer state.
 * Shared across the UI layer, the foreground service, and the embedded HTTP server.
 */
object TransferRepository {

    // Files the user has selected to share (downloadable via web UI)
    private val _sharedFiles = MutableStateFlow<List<SharedFile>>(emptyList())
    val sharedFiles: StateFlow<List<SharedFile>> = _sharedFiles.asStateFlow()

    // Files received from peers
    private val _receivedFiles = MutableStateFlow<List<ReceivedFile>>(emptyList())
    val receivedFiles: StateFlow<List<ReceivedFile>> = _receivedFiles.asStateFlow()

    // Active and recent transfers
    private val _transfers = MutableStateFlow<List<TransferProgress>>(emptyList())
    val transfers: StateFlow<List<TransferProgress>> = _transfers.asStateFlow()

    // Relay (internet share) upload state per shared-file id.
    private val _relayUploads = MutableStateFlow<Map<String, RelayUploadState>>(emptyMap())
    val relayUploads: StateFlow<Map<String, RelayUploadState>> = _relayUploads.asStateFlow()

    // Browsable folder sources exposed on the LAN server.
    private val _folderSources = MutableStateFlow<List<FolderSource>>(emptyList())
    val folderSources: StateFlow<List<FolderSource>> = _folderSources.asStateFlow()

    // Server runtime state
    private val _serverState = MutableStateFlow(ServerState())
    val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    // Current LAN unlock PIN (6 digits, rotated on server restart or user request).
    private val _currentPin = MutableStateFlow<String?>(null)
    val currentPin: StateFlow<String?> = _currentPin.asStateFlow()

    // Devices the user has explicitly trusted (persisted across restarts).
    private val _trustedDevices = MutableStateFlow<List<TrustedDevice>>(emptyList())
    val trustedDevices: StateFlow<List<TrustedDevice>> = _trustedDevices.asStateFlow()

    // Pending peer-approval requests (strict mode only). The receiver's
    // /unlock flow parks on a /api/pending endpoint until the sender taps
    // Allow or Deny on the in-app dialog.
    private val _pendingPeer = MutableStateFlow<PendingPeer?>(null)
    val pendingPeer: StateFlow<PendingPeer?> = _pendingPeer.asStateFlow()

    // Per-received-file cloud upload status (keyed by file path).
    private val _cloudUploadStatus = MutableStateFlow<Map<String, CloudUploadStatus>>(emptyMap())
    val cloudUploadStatus: StateFlow<Map<String, CloudUploadStatus>> = _cloudUploadStatus.asStateFlow()

    // Cloudflare tunnel state: quick-tunnel public URL + status.
    private val _tunnelState = MutableStateFlow(com.torrentbox.personal.tunnel.TunnelState())
    val tunnelState: StateFlow<com.torrentbox.personal.tunnel.TunnelState> = _tunnelState.asStateFlow()

    // ----- Shared files ----------

    fun addSharedFiles(context: Context, uris: List<Uri>) {
        val newFiles = uris.mapNotNull { uri -> buildSharedFile(context, uri) }
        if (newFiles.isNotEmpty()) {
            _sharedFiles.update { current ->
                val existingIds = current.map { it.uri.toString() }.toSet()
                current + newFiles.filter { it.uri.toString() !in existingIds }
            }
        }
    }

    fun removeSharedFile(id: String) {
        _sharedFiles.update { list -> list.filterNot { it.id == id } }
    }

    fun clearSharedFiles() {
        _sharedFiles.value = emptyList()
    }

    fun getSharedFile(id: String): SharedFile? = _sharedFiles.value.firstOrNull { it.id == id }

    private fun buildSharedFile(context: Context, uri: Uri): SharedFile? {
        return try {
            var name = "file"
            var size = 0L
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ni >= 0) name = c.getString(ni) ?: name
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (si >= 0) size = c.getLong(si)
                }
            }
            val mime = context.contentResolver.getType(uri)
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', ""))
                ?: "application/octet-stream"
            SharedFile(
                id = UUID.randomUUID().toString(),
                uri = uri,
                name = name,
                size = size,
                mimeType = mime
            )
        } catch (e: Exception) {
            null
        }
    }

    // ----- Received files ----------

    fun addReceivedFile(file: ReceivedFile) {
        _receivedFiles.update { listOf(file) + it }
    }

    fun removeReceivedFile(path: String) {
        _receivedFiles.update { list -> list.filterNot { it.path == path } }
    }

    // ----- Transfers ----------

    fun upsertTransfer(progress: TransferProgress) {
        _transfers.update { list ->
            val idx = list.indexOfFirst { it.id == progress.id }
            if (idx >= 0) list.toMutableList().also { it[idx] = progress }
            else listOf(progress) + list
        }
    }

    // ----- Relay uploads ----------

    fun setRelayState(state: RelayUploadState) {
        _relayUploads.update { it + (state.sharedFileId to state) }
    }

    fun clearRelayState(sharedFileId: String) {
        _relayUploads.update { it - sharedFileId }
    }

    // ----- Folder sources ----------

    fun setFolderSources(list: List<FolderSource>) {
        _folderSources.value = list
    }

    fun updateFolderSource(id: String, transform: (FolderSource) -> FolderSource) {
        _folderSources.update { list ->
            list.map { if (it.id == id) transform(it) else it }
        }
    }

    fun removeFolderSource(id: String) {
        _folderSources.update { list -> list.filterNot { it.id == id } }
    }

    fun addFolderSource(source: FolderSource) {
        _folderSources.update { list -> list + source }
    }

    fun getFolderSource(id: String): FolderSource? = _folderSources.value.firstOrNull { it.id == id }

    // ----- Server state ----------

    fun updateServerState(transform: (ServerState) -> ServerState) {
        _serverState.update(transform)
    }

    // ----- PIN + trusted devices ----------

    fun updatePin(pin: String?) {
        _currentPin.value = pin
    }

    fun setTrustedDevices(list: List<TrustedDevice>) {
        _trustedDevices.value = list
    }

    fun setPendingPeer(peer: PendingPeer?) {
        _pendingPeer.value = peer
    }

    fun setCloudUploadStatus(key: String, status: CloudUploadStatus) {
        _cloudUploadStatus.update { it + (key to status) }
    }

    fun clearCloudUploadStatus(key: String) {
        _cloudUploadStatus.update { it - key }
    }

    fun updateTunnelState(
        transform: (com.torrentbox.personal.tunnel.TunnelState) -> com.torrentbox.personal.tunnel.TunnelState
    ) {
        _tunnelState.update(transform)
    }
}

/**
 * A peer waiting for the sender's manual approval. Both the sender and the
 * receiver see [code] (3 human-friendly chars) so they can verbally confirm
 * the request belongs to the right person.
 */
data class PendingPeer(
    val requestId: String,
    val code: String,
    val label: String,       // browser+OS derived from UA
    val ip: String,
    val remember: Boolean,
    val requestedAt: Long = System.currentTimeMillis(),
    /** "allow" | "deny" — mutated by the sender's UI, polled by the peer. */
    val decision: String? = null
)

data class ServerState(
    val running: Boolean = false,
    val ip: String? = null,
    val port: Int = 8080,
    val connectedPeers: Int = 0
) {
    val url: String? get() = ip?.let { "http://$it:$port" }
}
