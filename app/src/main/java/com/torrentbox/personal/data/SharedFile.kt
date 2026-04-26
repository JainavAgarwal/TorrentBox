package com.torrentbox.personal.data

import android.net.Uri

/**
 * Represents a file chosen by the user to be made available for download by remote peers.
 */
data class SharedFile(
    val id: String,
    val uri: Uri,
    val name: String,
    val size: Long,
    val mimeType: String
)

/**
 * Represents a file received from a remote peer via HTTP upload.
 */
data class ReceivedFile(
    val name: String,
    val size: Long,
    val path: String,
    val receivedAt: Long,
    val mimeType: String
)

/**
 * Represents an active internet-share upload on a SharedFile.
 *  bytes/total = progress
 *  shareUrl   = non-null when completed
 *  error      = non-null when failed
 */
data class RelayUploadState(
    val sharedFileId: String,
    val bytes: Long,
    val total: Long,
    val shareUrl: String? = null,
    val error: String? = null,
    val startedAt: Long = System.currentTimeMillis()
) {
    val inProgress: Boolean get() = shareUrl == null && error == null
    val percent: Int get() = if (total <= 0) 0 else ((bytes * 100f) / total).toInt().coerceIn(0, 100)
}

/**
 * Live transfer progress information.
 */
data class TransferProgress(
    val id: String,
    val name: String,
    val direction: Direction,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val startedAt: Long = System.currentTimeMillis(),
    val completed: Boolean = false,
    val failed: Boolean = false
) {
    enum class Direction { UPLOAD, DOWNLOAD }

    val percent: Int
        get() = if (totalBytes <= 0) 0 else ((bytesTransferred * 100f) / totalBytes).toInt().coerceIn(0, 100)
}
