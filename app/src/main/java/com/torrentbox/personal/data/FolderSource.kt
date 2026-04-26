package com.torrentbox.personal.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.documentfile.provider.DocumentFile
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Abstract "browsable folder" exposed to Nearby peers.
 *
 * Two concrete kinds:
 *  • Media — backed by Android MediaStore, no permission dance needed for
 *    READ_MEDIA_* permissions. Good for Photos / Videos / Audio.
 *  • Saf   — backed by a user-picked content-URI tree (Storage Access
 *    Framework). User chose the folder explicitly, persistent.
 */
sealed class FolderSource {
    /** Stable identifier used in URLs (/api/folders/<id>/...). */
    abstract val id: String
    /** Human-readable name (e.g. "Photos", "Telegram"). */
    abstract val name: String
    /** Emoji shown alongside. */
    abstract val emoji: String
    /** Whether this source is currently enabled (served) by the LAN server. */
    abstract val enabled: Boolean
    abstract fun withEnabled(flag: Boolean): FolderSource

    data class Media(
        override val id: String,
        override val name: String,
        override val emoji: String,
        val kind: MediaKind,
        override val enabled: Boolean = true
    ) : FolderSource() {
        override fun withEnabled(flag: Boolean) = copy(enabled = flag)
    }

    data class Saf(
        override val id: String,
        override val name: String,
        override val emoji: String,
        val treeUri: String,
        override val enabled: Boolean = true
    ) : FolderSource() {
        override fun withEnabled(flag: Boolean) = copy(enabled = flag)
    }

    enum class MediaKind { PHOTOS, VIDEOS, AUDIO, DOWNLOADS }
}

/**
 * Item inside a folder — either a directory you can descend into, or a file.
 */
data class FolderEntry(
    val name: String,
    val isDirectory: Boolean,
    /** For SAF: the Document ID. For MediaStore: MediaStore row id as string. */
    val entryId: String,
    val size: Long,
    val mimeType: String,
    val modifiedAt: Long,
    /** Whether a thumbnail is likely available (image/video). */
    val hasThumb: Boolean
)

/**
 * Adapter that reads a FolderSource's contents and opens streams.
 * Written so the server code doesn't care about Media vs SAF.
 */
object FolderReader {
    private const val TAG = "FolderReader"
    private const val PAGE = 2000

    /** List contents. For MediaStore sources, [subPath] is ignored. For SAF, it's a relative path from the tree root (empty = root). */
    fun list(context: Context, source: FolderSource, subPath: String = ""): List<FolderEntry> {
        return when (source) {
            is FolderSource.Media -> listMedia(context, source.kind)
            is FolderSource.Saf -> listSaf(context, source, subPath)
        }
    }

    /**
     * Open an input stream for a specific entry, optionally seeking to
     * [offset] bytes. Seek happens via FileChannel.position() on a
     * ParcelFileDescriptor-backed FileInputStream — an O(1) lseek64() syscall
     * so we don't read-and-discard gigabytes when a client resumes a download.
     *
     * Returns Pair(stream, totalFileSize). Total size is always the full file
     * length (NOT length-minus-offset); callers use it to build Content-Range
     * and Content-Length headers.
     */
    fun openStream(
        context: Context,
        source: FolderSource,
        entryId: String,
        subPath: String = "",
        offset: Long = 0L
    ): Pair<InputStream, Long>? {
        return when (source) {
            is FolderSource.Media -> openMedia(context, source.kind, entryId, offset)
            is FolderSource.Saf -> openSaf(context, source, entryId, subPath, offset)
        }
    }

    // ------------- MediaStore --------------

    private fun listMedia(context: Context, kind: FolderSource.MediaKind): List<FolderEntry> {
        // "Downloads" needs a richer query — use MediaStore.Files + relative_path filter
        // so we catch everything dropped into /sdcard/Download/ by any app, not just
        // items explicitly registered via MediaStore.Downloads.
        if (kind == FolderSource.MediaKind.DOWNLOADS) {
            return listDownloads(context)
        }
        val resolver = context.contentResolver
        val (uri, projection, nameCol, sizeCol, idCol, modCol, mimeCol) = when (kind) {
            FolderSource.MediaKind.PHOTOS -> Sextet(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.SIZE,
                    MediaStore.Images.Media.DATE_MODIFIED,
                    MediaStore.Images.Media.MIME_TYPE
                ),
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.MIME_TYPE
            )
            FolderSource.MediaKind.VIDEOS -> Sextet(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DATE_MODIFIED,
                    MediaStore.Video.Media.MIME_TYPE
                ),
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.MIME_TYPE
            )
            FolderSource.MediaKind.AUDIO -> Sextet(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.MIME_TYPE
                ),
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.MIME_TYPE
            )
            FolderSource.MediaKind.DOWNLOADS -> error("handled above")
        }

        val out = ArrayList<FolderEntry>(256)
        try {
            resolver.query(
                uri, projection, null, null,
                "$modCol DESC LIMIT $PAGE"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(idCol)
                val iN = c.getColumnIndexOrThrow(nameCol)
                val iS = c.getColumnIndexOrThrow(sizeCol)
                val iM = c.getColumnIndexOrThrow(modCol)
                val iMime = c.getColumnIndex(mimeCol)
                while (c.moveToNext()) {
                    val id = c.getLong(iId).toString()
                    val name = c.getString(iN) ?: "file"
                    val size = c.getLong(iS)
                    val mod = c.getLong(iM) * 1000L
                    val mime = if (iMime >= 0) c.getString(iMime) ?: "" else ""
                    val hasThumb = kind == FolderSource.MediaKind.PHOTOS ||
                            kind == FolderSource.MediaKind.VIDEOS ||
                            mime.startsWith("image/") || mime.startsWith("video/")
                    out += FolderEntry(
                        name = name,
                        isDirectory = false,
                        entryId = id,
                        size = size,
                        mimeType = mime,
                        modifiedAt = mod,
                        hasThumb = hasThumb
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "listMedia($kind) failed", t)
        }
        return out
    }

    private fun openMedia(context: Context, kind: FolderSource.MediaKind, id: String, offset: Long = 0L): Pair<InputStream, Long>? {
        // Handle synthetic direct-file ids (from the /Download/ FS fallback).
        if (id.startsWith("file:")) {
            val path = id.removePrefix("file:")
            val f = java.io.File(path)
            return try {
                if (!f.exists()) return null
                val fis = f.inputStream()
                if (offset > 0) fis.channel.position(offset)
                Pair(fis, f.length())
            } catch (t: Throwable) {
                Log.w(TAG, "open file fallback failed", t); null
            }
        }
        val rowId = id.toLongOrNull() ?: return null
        val base = when (kind) {
            FolderSource.MediaKind.PHOTOS -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            FolderSource.MediaKind.VIDEOS -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            FolderSource.MediaKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            FolderSource.MediaKind.DOWNLOADS ->
                // MediaStore.Files covers everything, including Downloads rows.
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        }
        val uri = Uri.withAppendedPath(base, rowId.toString())
        return openSeekableUri(context, uri, offset)
    }

    /**
     * Lists everything inside the public Download/ folder by querying
     * MediaStore.Files with a relative_path filter. This catches files that
     * any app dropped into /sdcard/Download/ — the MediaStore.Downloads
     * collection alone misses those.
     */
    private fun listDownloads(context: Context): List<FolderEntry> {
        val resolver = context.contentResolver
        val filesUri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.RELATIVE_PATH
        )
        // Works on API 29+ (Q). Matches all files whose relative_path begins with "Download/".
        val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ?"
        val selArgs = arrayOf("Download/%")
        val sort = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC LIMIT $PAGE"

        val out = ArrayList<FolderEntry>(256)
        try {
            resolver.query(filesUri, projection, selection, selArgs, sort)?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val iN = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val iS = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val iM = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                val iMime = c.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
                val iMediaType = c.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
                while (c.moveToNext()) {
                    val id = c.getLong(iId).toString()
                    val name = c.getString(iN) ?: continue
                    val size = c.getLong(iS)
                    val mod = c.getLong(iM) * 1000L
                    val mime = if (iMime >= 0) c.getString(iMime) ?: "" else ""
                    val mt = if (iMediaType >= 0) c.getInt(iMediaType) else 0
                    // Skip MediaStore's own "MEDIA_TYPE_NONE" empty placeholder rows.
                    if (size <= 0 && mime.isBlank()) continue
                    val hasThumb = mime.startsWith("image/") || mime.startsWith("video/") ||
                            mt == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE ||
                            mt == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    out += FolderEntry(
                        name = name,
                        isDirectory = false,
                        entryId = id,
                        size = size,
                        mimeType = mime,
                        modifiedAt = mod,
                        hasThumb = hasThumb
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "listDownloads failed", t)
        }
        // As a belt-and-suspenders fallback (when MediaStore hasn't indexed a file
        // yet, e.g. a freshly copied file), also walk the real directory.
        if (out.isEmpty()) out += listDownloadsViaFile()
        return out
    }

    /** Fallback: walk /storage/emulated/0/Download/ directly (requires MANAGE_EXTERNAL_STORAGE otherwise fails silently). */
    private fun listDownloadsViaFile(): List<FolderEntry> {
        val dir = android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS
        )
        val files = try { dir.listFiles() } catch (_: Throwable) { null } ?: return emptyList()
        return files.filter { it.isFile }.map { f ->
            FolderEntry(
                name = f.name,
                isDirectory = false,
                // Use synthetic id: "file:<absolutePath>" so openMedia can resolve it.
                entryId = "file:" + f.absolutePath,
                size = f.length(),
                mimeType = android.webkit.MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream",
                modifiedAt = f.lastModified(),
                hasThumb = false
            )
        }
    }

    // ------------- SAF --------------

    private fun listSaf(context: Context, source: FolderSource.Saf, subPath: String): List<FolderEntry> {
        val rootUri = Uri.parse(source.treeUri)
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return emptyList()
        val target = if (subPath.isBlank()) root else navigate(root, subPath) ?: return emptyList()
        val kids = target.listFiles()
        return kids.mapNotNull { f ->
            val name = f.name ?: return@mapNotNull null
            FolderEntry(
                name = name,
                isDirectory = f.isDirectory,
                entryId = DocumentsContract.getDocumentId(f.uri) ?: name,
                size = if (f.isDirectory) 0 else f.length(),
                mimeType = f.type ?: "",
                modifiedAt = f.lastModified(),
                hasThumb = (f.type ?: "").let { it.startsWith("image/") || it.startsWith("video/") }
            )
        }.sortedWith(
            compareByDescending<FolderEntry> { it.isDirectory }
                .thenByDescending { it.modifiedAt }
        )
    }

    private fun openSaf(context: Context, source: FolderSource.Saf, entryId: String, subPath: String, offset: Long = 0L): Pair<InputStream, Long>? {
        val rootUri = Uri.parse(source.treeUri)
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return null
        val target = if (subPath.isBlank()) root else navigate(root, subPath) ?: return null
        val file = target.listFiles().firstOrNull {
            (it.name ?: "") == entryId ||
                    DocumentsContract.getDocumentId(it.uri) == entryId
        } ?: return null
        // Fall back to DocumentFile.length() if PFD.statSize isn't available
        // (rare, but some providers don't expose it).
        val fallbackSize = file.length()
        return openSeekableUri(context, file.uri, offset, fallbackSize)
    }

    /**
     * Public seekable-open for arbitrary content URIs (used by the server's
     * pinned-file download path). Returns Pair(stream, totalSize).
     */
    fun openUriSeekable(
        context: Context,
        uri: Uri,
        offset: Long = 0L,
        fallbackSize: Long = -1L
    ): Pair<InputStream, Long>? = openSeekableUri(context, uri, offset, fallbackSize)

    /**
     * Shared helper: opens a seekable FileInputStream backed by a
     * ParcelFileDescriptor and positions it at [offset]. Works for both
     * MediaStore URIs and SAF URIs. If the offset seek fails (provider
     * doesn't support random access), we fall back to read-and-discard by
     * re-opening a non-PFD stream.
     */
    private fun openSeekableUri(
        context: Context,
        uri: Uri,
        offset: Long,
        fallbackSize: Long = -1L
    ): Pair<InputStream, Long>? {
        // Fast path: PFD + FileChannel.position()
        try {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
            val size = pfd.statSize.takeIf { it > 0 } ?: fallbackSize
            val fis = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)
            if (offset > 0L) {
                try {
                    fis.channel.position(offset)
                } catch (t: Throwable) {
                    // Seek not supported; close and fall through.
                    try { fis.close() } catch (_: Throwable) {}
                    return slowSeekUri(context, uri, offset, size)
                }
            }
            return Pair(fis, size)
        } catch (t: Throwable) {
            Log.w(TAG, "openSeekableUri failed for $uri", t)
            return if (offset > 0) slowSeekUri(context, uri, offset, fallbackSize) else null
        }
    }

    /** Fallback for non-seekable content URIs: stream from the start and skip bytes. */
    private fun slowSeekUri(
        context: Context,
        uri: Uri,
        offset: Long,
        size: Long
    ): Pair<InputStream, Long>? {
        return try {
            val inp = context.contentResolver.openInputStream(uri) ?: return null
            if (offset > 0L) {
                var skipped = 0L
                while (skipped < offset) {
                    val s = inp.skip(offset - skipped)
                    if (s <= 0) break
                    skipped += s
                }
            }
            Pair(inp, size)
        } catch (_: Throwable) { null }
    }

    /** Walk a / separated relative path inside a SAF tree. */
    private fun navigate(root: DocumentFile, relPath: String): DocumentFile? {
        var cur: DocumentFile? = root
        relPath.split('/').filter { it.isNotBlank() }.forEach { seg ->
            cur = cur?.findFile(seg)
            if (cur == null || !cur!!.isDirectory) return null
        }
        return cur
    }

    // Helper for destructuring. Data class auto-generates component1..N.
    private data class Sextet<A, B, C, D, E, F, G>(
        val a: A, val b: B, val c: C, val d: D, val e: E, val f: F, val g: G
    )

    // ============== Thumbnails ==============
    private const val THUMB_SIZE = 256
    private const val THUMB_QUALITY = 75

    /**
     * Returns a small JPEG thumbnail for the given entry, or null if none can
     * be generated. Keeps memory usage low by delegating to loadThumbnail where
     * possible and using inSampleSize decoding for raw files.
     */
    fun thumbnail(
        context: Context,
        source: FolderSource,
        entryId: String,
        subPath: String = ""
    ): ByteArray? {
        return try {
            when (source) {
                is FolderSource.Media -> thumbnailForMedia(context, source.kind, entryId)
                is FolderSource.Saf -> thumbnailForSaf(context, source, entryId, subPath)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "thumbnail failed", t)
            null
        }
    }

    private fun thumbnailForMedia(
        context: Context,
        kind: FolderSource.MediaKind,
        entryId: String
    ): ByteArray? {
        // Synthetic file path id from the Downloads fallback.
        if (entryId.startsWith("file:")) {
            return thumbnailForRawFile(entryId.removePrefix("file:"))
        }
        val rowId = entryId.toLongOrNull() ?: return null
        val base = when (kind) {
            FolderSource.MediaKind.PHOTOS -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            FolderSource.MediaKind.VIDEOS -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            FolderSource.MediaKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            FolderSource.MediaKind.DOWNLOADS ->
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        }
        val uri = Uri.withAppendedPath(base, rowId.toString())

        // Fast path: contentResolver.loadThumbnail works for images + videos on API 29+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val bmp = context.contentResolver.loadThumbnail(
                    uri, Size(THUMB_SIZE, THUMB_SIZE), null
                )
                return bitmapToJpeg(bmp)
            } catch (_: Throwable) {
                // fall through to other strategies
            }
        }
        // Audio: try embedded album art.
        if (kind == FolderSource.MediaKind.AUDIO) {
            return thumbnailFromRetriever(context, uri, wantVideo = false)
        }
        // Generic: try retriever (video frame) then BitmapFactory (images).
        val mime = queryMime(context, uri) ?: ""
        return when {
            mime.startsWith("video/") -> thumbnailFromRetriever(context, uri, wantVideo = true)
            mime.startsWith("image/") -> thumbnailFromImageUri(context, uri)
            else -> null
        }
    }

    private fun thumbnailForSaf(
        context: Context,
        source: FolderSource.Saf,
        entryId: String,
        subPath: String
    ): ByteArray? {
        val rootUri = Uri.parse(source.treeUri)
        val root = DocumentFile.fromTreeUri(context, rootUri) ?: return null
        val target = if (subPath.isBlank()) root else navigate(root, subPath) ?: return null
        val file = target.listFiles().firstOrNull {
            (it.name ?: "") == entryId ||
                    DocumentsContract.getDocumentId(it.uri) == entryId
        } ?: return null
        val uri = file.uri
        val mime = file.type ?: ""

        // First try the SAF documents thumbnail API (honoured by MediaDocumentsProvider).
        try {
            val bmp = DocumentsContract.getDocumentThumbnail(
                context.contentResolver, uri, Point(THUMB_SIZE, THUMB_SIZE), null
            )
            if (bmp != null) return bitmapToJpeg(bmp)
        } catch (_: Throwable) { /* ignore */ }

        // Then try the content-resolver fast path (images + videos) on API 29+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            (mime.startsWith("image/") || mime.startsWith("video/"))
        ) {
            try {
                val bmp = context.contentResolver.loadThumbnail(
                    uri, Size(THUMB_SIZE, THUMB_SIZE), null
                )
                return bitmapToJpeg(bmp)
            } catch (_: Throwable) { /* ignore */ }
        }

        // Fallback: retriever for video, sample-decode for images.
        return when {
            mime.startsWith("video/") -> thumbnailFromRetriever(context, uri, wantVideo = true)
            mime.startsWith("image/") -> thumbnailFromImageUri(context, uri)
            mime.startsWith("audio/") -> thumbnailFromRetriever(context, uri, wantVideo = false)
            else -> null
        }
    }

    private fun thumbnailForRawFile(path: String): ByteArray? {
        val f = java.io.File(path)
        if (!f.exists()) return null
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(f.extension.lowercase()) ?: ""
        return when {
            mime.startsWith("image/") -> thumbnailFromImageFile(f)
            mime.startsWith("video/") -> {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(f.absolutePath)
                    val frame = retriever.getFrameAtTime(
                        2_000_000,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    ) ?: retriever.getFrameAtTime()
                    frame?.let { bitmapToJpeg(downscale(it)) }
                } catch (t: Throwable) {
                    Log.w(TAG, "video thumb file failed", t); null
                } finally {
                    try { retriever.release() } catch (_: Throwable) {}
                }
            }
            else -> null
        }
    }

    private fun thumbnailFromRetriever(
        context: Context,
        uri: Uri,
        wantVideo: Boolean
    ): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            if (wantVideo) {
                val frame = retriever.getFrameAtTime(
                    2_000_000,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: retriever.getFrameAtTime()
                frame?.let { bitmapToJpeg(downscale(it)) }
            } else {
                val art = retriever.embeddedPicture ?: return null
                val bmp = BitmapFactory.decodeByteArray(art, 0, art.size) ?: return null
                bitmapToJpeg(downscale(bmp))
            }
        } catch (t: Throwable) {
            Log.w(TAG, "retriever failed for $uri", t); null
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }
    }

    private fun thumbnailFromImageUri(context: Context, uri: Uri): ByteArray? {
        // Two-pass decode: bounds first for inSampleSize, then real decode.
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calcSampleSize(bounds.outWidth, bounds.outHeight, THUMB_SIZE)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null
            bitmapToJpeg(downscale(bmp))
        } catch (t: Throwable) {
            Log.w(TAG, "image thumb uri failed", t); null
        }
    }

    private fun thumbnailFromImageFile(f: java.io.File): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calcSampleSize(bounds.outWidth, bounds.outHeight, THUMB_SIZE)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return null
            bitmapToJpeg(downscale(bmp))
        } catch (t: Throwable) {
            Log.w(TAG, "image thumb file failed", t); null
        }
    }

    private fun calcSampleSize(w: Int, h: Int, target: Int): Int {
        if (w <= 0 || h <= 0) return 1
        var sample = 1
        val longEdge = maxOf(w, h)
        while (longEdge / (sample * 2) >= target) sample *= 2
        return sample
    }

    private fun downscale(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val long = maxOf(w, h)
        if (long <= THUMB_SIZE) return src
        val scale = THUMB_SIZE.toFloat() / long.toFloat()
        val nw = (w * scale).toInt().coerceAtLeast(1)
        val nh = (h * scale).toInt().coerceAtLeast(1)
        return try {
            Bitmap.createScaledBitmap(src, nw, nh, true).also {
                if (it !== src) src.recycle()
            }
        } catch (_: Throwable) { src }
    }

    private fun bitmapToJpeg(bmp: Bitmap): ByteArray {
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, bos)
        try { bmp.recycle() } catch (_: Throwable) {}
        return bos.toByteArray()
    }

    private fun queryMime(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri, arrayOf(MediaStore.MediaColumns.MIME_TYPE), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Throwable) { null }
    }

    // ============== ZIP streaming ==============

    /**
     * Streams a recursive ZIP of the given folder into [out].
     * Uses DEFLATED with compression level 0 (store-only) — avoids CPU cost
     * and keeps throughput close to disk / network speed while still being a
     * standards-compliant ZIP browsers & OS extractors understand.
     */
    fun writeZip(
        context: Context,
        source: FolderSource,
        subPath: String,
        out: OutputStream,
        rootName: String
    ): Long {
        var total = 0L
        // Wrap in a BufferedOutputStream so small ZIP header/footer writes
        // don't round-trip through the underlying coroutine channel.
        val buffered = BufferedOutputStream(out, 512 * 1024)
        ZipOutputStream(buffered).use { zos ->
            zos.setLevel(Deflater.NO_COMPRESSION)
            when (source) {
                is FolderSource.Media -> {
                    // Media sources are flat (no directories); just dump every file.
                    val entries = listMedia(context, source.kind)
                    for (e in entries) {
                        if (e.isDirectory) continue
                        total += streamEntry(context, source, e, "", zos, rootName)
                    }
                }
                is FolderSource.Saf -> {
                    val rootUri = Uri.parse(source.treeUri)
                    val root = DocumentFile.fromTreeUri(context, rootUri) ?: return 0L
                    val target = if (subPath.isBlank()) root else navigate(root, subPath) ?: return 0L
                    total = walkSafAndZip(context, target, "", zos)
                }
            }
            zos.flush()
        }
        return total
    }

    private fun streamEntry(
        context: Context,
        source: FolderSource.Media,
        e: FolderEntry,
        pathInsideZip: String,
        zos: ZipOutputStream,
        rootName: String
    ): Long {
        val stream = openMedia(context, source.kind, e.entryId)?.first ?: return 0L
        val name = if (pathInsideZip.isEmpty()) e.name else "$pathInsideZip/${e.name}"
        return try {
            zos.putNextEntry(ZipEntry(safeZipName(name)))
            val bytes = stream.use { it.copyToOutput(zos) }
            zos.closeEntry()
            bytes
        } catch (t: Throwable) {
            Log.w(TAG, "zip entry failed: $name", t); 0L
        }
    }

    private fun walkSafAndZip(
        context: Context,
        dir: DocumentFile,
        pathInsideZip: String,
        zos: ZipOutputStream
    ): Long {
        var total = 0L
        val kids = try { dir.listFiles() } catch (_: Throwable) { return 0L }
        for (f in kids) {
            val name = f.name ?: continue
            val child = if (pathInsideZip.isEmpty()) name else "$pathInsideZip/$name"
            if (f.isDirectory) {
                total += walkSafAndZip(context, f, child, zos)
            } else {
                try {
                    zos.putNextEntry(ZipEntry(safeZipName(child)))
                    context.contentResolver.openInputStream(f.uri)?.use { inp ->
                        total += inp.copyToOutput(zos)
                    }
                    zos.closeEntry()
                } catch (t: Throwable) {
                    Log.w(TAG, "saf zip entry failed: $child", t)
                }
            }
        }
        return total
    }

    private fun InputStream.copyToOutput(out: OutputStream, bufSize: Int = 512 * 1024): Long {
        val buf = ByteArray(bufSize)
        var total = 0L
        while (true) {
            val r = read(buf)
            if (r <= 0) break
            out.write(buf, 0, r)
            total += r
        }
        return total
    }

    private fun safeZipName(name: String): String {
        // ZIP uses '/' as separator; strip leading slashes; replace back-slashes.
        return name.replace('\\', '/').trimStart('/').replace("\u0000", "")
    }
}
