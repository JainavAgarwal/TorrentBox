package com.torrentbox.personal.relay

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.torrentbox.personal.telemetry.Telemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Client for the "share over internet" relay.
 *
 * Two-step upload:
 *   1) POST /api/relay/presign { name, size, mime }  → { uploadUrl, shareUrl, ... }
 *   2) PUT <uploadUrl> (raw bytes, direct to R2)    → 200
 *
 * This bypasses Vercel's 4.5 MB function body limit and lets us push up to
 * 5 GB straight to Cloudflare R2.
 */
object RelayClient {

    private const val TAG = "RelayClient"
    private const val PRESIGN_URL = "https://zipshare-hub.vercel.app/api/relay/presign"
    const val MAX_BYTES = 5L * 1024 * 1024 * 1024 // 5 GB (R2 single-PUT cap)

    private val json = "application/json; charset=utf-8".toMediaType()

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.MINUTES)
            .readTimeout(30, TimeUnit.MINUTES)
            .callTimeout(60, TimeUnit.MINUTES)
            .retryOnConnectionFailure(true)
            .build()
    }

    data class UploadResult(
        val code: String,
        val shareUrl: String,
        val name: String,
        val size: Long,
        val mime: String,
        val expiresAt: Long
    )

    suspend fun upload(
        context: Context,
        uri: Uri,
        onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> }
    ): Result<UploadResult> = withContext(Dispatchers.IO) {
        try {
            val (displayName, size, mime) = queryMetadata(context, uri)
            if (size <= 0L) {
                return@withContext Result.failure(RuntimeException("Empty file"))
            }
            if (size > MAX_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException("File too large: ${size}B (max ${MAX_BYTES}B = 5 GB)")
                )
            }

            Telemetry.log("relay.upload.begin", "size=$size mime=$mime")
            val t0 = System.currentTimeMillis()

            // ---- Step 1: get presigned PUT URL + short-code from our server.
            val presignBody =
                """{"name":"${jsonEscape(displayName)}","size":$size,"mime":"${jsonEscape(mime)}"}"""
            val presignReq = Request.Builder()
                .url(PRESIGN_URL)
                .post(RequestBody.create(json, presignBody))
                .build()
            val presign = http.newCall(presignReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Presign ${resp.code}: $body")
                    Telemetry.warn("relay.presign.http_error", "code=${resp.code}")
                    return@withContext Result.failure(
                        RuntimeException("Presign failed (${resp.code}): $body".take(300))
                    )
                }
                PresignResponse(
                    code = parse(body, "code"),
                    uploadUrl = parse(body, "uploadUrl"),
                    shareUrl = parse(body, "shareUrl"),
                    expiresAt = parseNum(body, "expiresAt")
                        ?: (System.currentTimeMillis() + 24 * 60 * 60 * 1000L)
                )
            }
            if (presign.uploadUrl.isEmpty() || presign.code.isEmpty() || presign.shareUrl.isEmpty()) {
                return@withContext Result.failure(RuntimeException("Presign returned empty fields"))
            }

            // ---- Step 2: PUT the raw bytes directly to R2.
            val streamBody = StreamingRequestBody(
                context = context,
                uri = uri,
                mediaType = mime.toMediaTypeOrNull(),
                totalSize = size,
                onProgress = onProgress
            )
            val putReq = Request.Builder()
                .url(presign.uploadUrl)
                .put(streamBody)
                .header("Content-Type", mime)
                // OkHttp sets Content-Length automatically from contentLength().
                .build()

            http.newCall(putReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty().take(300)
                    Log.w(TAG, "R2 PUT ${resp.code}: $body")
                    Telemetry.warn("relay.put.http_error", "code=${resp.code}")
                    return@withContext Result.failure(
                        RuntimeException("R2 upload failed (${resp.code})")
                    )
                }
            }

            val dur = System.currentTimeMillis() - t0
            Telemetry.log("relay.upload.done", "size=$size durMs=$dur code=${presign.code}")

            Result.success(
                UploadResult(
                    code = presign.code,
                    shareUrl = presign.shareUrl,
                    name = displayName,
                    size = size,
                    mime = mime,
                    expiresAt = presign.expiresAt
                )
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Upload failed", t)
            Telemetry.error("relay.upload.fail", t)
            Result.failure(t)
        }
    }

    // ---- helpers ----

    private data class PresignResponse(
        val code: String,
        val uploadUrl: String,
        val shareUrl: String,
        val expiresAt: Long
    )

    private fun queryMetadata(context: Context, uri: Uri): Triple<String, Long, String> {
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
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        return Triple(name, size, mime)
    }

    private fun parse(body: String, key: String): String {
        val m = Regex("\"$key\"\\s*:\\s*\"((?:\\\\\"|[^\"])*)\"").find(body) ?: return ""
        return m.groupValues[1].replace("\\\"", "\"").replace("\\/", "/")
    }

    private fun parseNum(body: String, key: String): Long? {
        val m = Regex("\"$key\"\\s*:\\s*(\\d+)").find(body) ?: return null
        return m.groupValues[1].toLongOrNull()
    }

    private fun jsonEscape(s: String): String = buildString(s.length + 8) {
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
        }
    }

    /**
     * Streams bytes from a content URI in chunks while reporting progress.
     */
    private class StreamingRequestBody(
        private val context: Context,
        private val uri: Uri,
        private val mediaType: okhttp3.MediaType?,
        private val totalSize: Long,
        private val onProgress: (Long, Long) -> Unit
    ) : RequestBody() {
        override fun contentType(): okhttp3.MediaType? = mediaType
        override fun contentLength(): Long = totalSize

        override fun writeTo(sink: BufferedSink) {
            val input: InputStream = context.contentResolver.openInputStream(uri)
                ?: throw RuntimeException("Cannot open input for $uri")
            input.use { stream ->
                val buf = ByteArray(64 * 1024)
                var sent = 0L
                var lastReport = 0L
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    sink.write(buf, 0, n)
                    sent += n
                    // Throttle progress updates to ~10 per second.
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 100 || sent == totalSize) {
                        onProgress(sent, totalSize)
                        lastReport = now
                    }
                }
                onProgress(sent, totalSize)
            }
        }
    }
}
