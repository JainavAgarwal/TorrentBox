package com.torrentbox.personal.data

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.torrentbox.personal.telemetry.Telemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Per-file cloud-upload state broadcast to the UI via TransferRepository.
 * Keyed by the received file's path (stable id).
 */
sealed class CloudUploadStatus {
    object Pending : CloudUploadStatus()
    data class Uploading(val bytes: Long, val total: Long) : CloudUploadStatus()
    data class Saved(val docUri: String, val label: String) : CloudUploadStatus()
    data class Failed(val reason: String) : CloudUploadStatus()
}

/**
 * Streams a local received-file into a SAF DocumentFile inside the user-picked
 * tree. Works for any provider that exposes itself as a DocumentsProvider:
 * Google Drive, Dropbox, OneDrive, Files, Nextcloud, etc.
 *
 * Writes happen on Dispatchers.IO and report progress through
 * TransferRepository.cloudUploadStatus so the UI can show badges.
 */
object CloudUploader {
    private const val TAG = "CloudUploader"

    /**
     * Upload [file] into the SAF tree URI from AppPrefs.cloudDestUri.
     * Returns true on success, false if destination isn't configured, the
     * tree is inaccessible, or an I/O error occurred.
     */
    suspend fun upload(context: Context, file: ReceivedFile): Boolean {
        val destUriStr = AppPrefs.cloudDestUri(context).first()
        if (destUriStr.isNullOrBlank()) return false
        val label = AppPrefs.cloudDestLabel(context).first() ?: "Cloud"

        TransferRepository.setCloudUploadStatus(file.path, CloudUploadStatus.Pending)
        Telemetry.log("cloud.upload.begin", "bytes=${file.size}")

        return withContext(Dispatchers.IO) {
            val src = File(file.path)
            if (!src.exists()) {
                TransferRepository.setCloudUploadStatus(
                    file.path,
                    CloudUploadStatus.Failed("Source missing")
                )
                return@withContext false
            }
            val treeUri = try { Uri.parse(destUriStr) } catch (_: Throwable) { null }
            if (treeUri == null) {
                TransferRepository.setCloudUploadStatus(
                    file.path,
                    CloudUploadStatus.Failed("Invalid destination")
                )
                return@withContext false
            }
            val tree = DocumentFile.fromTreeUri(context, treeUri)
            if (tree == null || !tree.canWrite()) {
                TransferRepository.setCloudUploadStatus(
                    file.path,
                    CloudUploadStatus.Failed("Destination not writable")
                )
                Telemetry.error(
                    "cloud.upload.fail",
                    IllegalStateException("tree null or not writable")
                )
                return@withContext false
            }
            val doc = try {
                tree.createFile(file.mimeType.ifBlank { "application/octet-stream" }, file.name)
            } catch (t: Throwable) {
                Log.w(TAG, "createFile failed", t); null
            }
            if (doc == null) {
                TransferRepository.setCloudUploadStatus(
                    file.path,
                    CloudUploadStatus.Failed("Could not create file")
                )
                Telemetry.error(
                    "cloud.upload.fail",
                    IllegalStateException("createFile null")
                )
                return@withContext false
            }

            val t0 = System.currentTimeMillis()
            val ok = try {
                context.contentResolver.openOutputStream(doc.uri)?.use { out ->
                    src.inputStream().use { inp ->
                        val buf = ByteArray(512 * 1024)
                        var written = 0L
                        var lastTick = 0L
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            written += r
                            val now = System.currentTimeMillis()
                            if (now - lastTick >= 100 || written == src.length()) {
                                lastTick = now
                                TransferRepository.setCloudUploadStatus(
                                    file.path,
                                    CloudUploadStatus.Uploading(written, src.length())
                                )
                            }
                        }
                        out.flush()
                    }
                    true
                } ?: false
            } catch (t: Throwable) {
                Log.w(TAG, "cloud upload failed", t)
                Telemetry.error("cloud.upload.fail", t)
                false
            }

            if (ok) {
                TransferRepository.setCloudUploadStatus(
                    file.path,
                    CloudUploadStatus.Saved(doc.uri.toString(), label)
                )
                val dur = System.currentTimeMillis() - t0
                Telemetry.log("cloud.upload.done", "bytes=${file.size} durMs=$dur label=$label")
            } else {
                TransferRepository.setCloudUploadStatus(
                    file.path,
                    CloudUploadStatus.Failed("Upload failed")
                )
            }
            ok
        }
    }

    /**
     * Derives a human-friendly label from a picked SAF tree URI. The last
     * path segment of a content://com.android.externalstorage.documents/tree/
     * URI usually contains something like "primary:TorrentBox" — we strip the
     * scheme prefix and present it as "TorrentBox".
     *
     * For Drive the segment looks like "drive:folderId" which isn't very
     * readable — in that case we fall back to "Drive folder".
     */
    fun deriveLabel(treeUri: Uri): String {
        val raw = treeUri.lastPathSegment.orEmpty()
        // Format is typically "<authority>:<relative>" e.g. "primary:TorrentBox/Backups"
        val afterColon = raw.substringAfter(':', raw)
        val leaf = afterColon.substringAfterLast('/', afterColon)
        if (leaf.isBlank()) return "Cloud folder"
        val provider = when {
            treeUri.authority?.contains("google.android.apps.docs") == true -> "Drive"
            treeUri.authority?.contains("dropbox") == true -> "Dropbox"
            treeUri.authority?.contains("onedrive") == true ||
                treeUri.authority?.contains("microsoft") == true -> "OneDrive"
            treeUri.authority?.contains("externalstorage") == true -> "Files"
            else -> null
        }
        return if (provider != null) "$provider · $leaf" else leaf
    }
}

