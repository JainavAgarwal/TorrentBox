package com.torrentbox.personal.server

import android.content.Context
import android.os.Environment
import android.util.Log
import com.torrentbox.personal.auth.TotpAuthenticator
import com.torrentbox.personal.auth.TotpStore
import com.torrentbox.personal.data.FolderReader
import com.torrentbox.personal.data.FolderSource
import com.torrentbox.personal.data.ReceivedFile
import com.torrentbox.personal.data.TransferProgress
import com.torrentbox.personal.BuildConfig
import com.torrentbox.personal.data.AppPrefs
import com.torrentbox.personal.data.TransferRepository
import com.torrentbox.personal.data.TrustedDeviceStore
import com.torrentbox.personal.telemetry.Telemetry
import com.torrentbox.personal.torrent.TorrentEngine
import com.torrentbox.personal.torrent.TorrentSummary
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.MultiPartData
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.content.streamProvider
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.applicationEngineEnvironment
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.path
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.server.response.respondRedirect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import io.ktor.utils.io.jvm.javaio.copyTo
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Embedded HTTP server.  Receivers point a browser at http://<phone-ip>:8080/
 * to list/download shared files or upload new ones back to the phone.
 */
class FileTransferServer(private val context: Context, private val port: Int = 8080) {

    private val tag = "FileTransferServer"
    private var engine: ApplicationEngine? = null
    private val connectedPeers = AtomicInteger(0)

    /**
     * TOTP-based authenticator. Named `pinAuth` for historical codebase
     * compatibility, but as of v0.3.0 it verifies Google Authenticator codes
     * (see `auth/TotpAuthenticator`) and issues a 24-hour session cookie.
     */
    val pinAuth = PinAuth(context)

    /** Revoke all in-memory sessions; trusted-device list is untouched. */
    fun disconnectAllPeers() {
        pinAuth.revokeAllSessions()
        Telemetry.log("auth.sessions.revoked_all")
    }

    companion object {
        /**
         * I/O buffer size for streamed transfers. 512 KB gives a good balance
         * between memory use and amortising the per-write coroutine/syscall
         * overhead vs our previous 64 KB (which caused ~16k round-trips/sec).
         */
        private const val IO_BUFFER = 512 * 1024
    }

    fun start(onError: ((Throwable) -> Unit)? = null) {
        if (engine != null) return
        val t0 = System.currentTimeMillis()
        try {
            // Read the HTTPS flag synchronously at start-up. (Changing it
            // requires a server restart — surfaced in Settings.)
            val httpsEnabled = try {
                kotlinx.coroutines.runBlocking {
                    AppPrefs.httpsEnabled(context).first()
                }
            } catch (_: Throwable) { false }

            val env = applicationEngineEnvironment {
                module { configure() }
                connector {
                    this.port = this@FileTransferServer.port
                    host = "0.0.0.0"
                }
                if (httpsEnabled) {
                    val ks = SelfSignedCert.load(context)
                    sslConnector(
                        keyStore = ks,
                        keyAlias = SelfSignedCert.alias,
                        keyStorePassword = { SelfSignedCert.storePassword },
                        privateKeyPassword = { SelfSignedCert.keyPassword }
                    ) {
                        this.port = this@FileTransferServer.port + 1 // e.g. 8081
                        host = "0.0.0.0"
                    }
                }
            }
            // Netty delivers better throughput than CIO for large streamed bodies
            // thanks to its zero-copy chunked encoding and NIO event loop.
            engine = embeddedServer(Netty, environment = env).start(wait = false)
            val took = System.currentTimeMillis() - t0
            Log.i(tag, "Server started on port $port (HTTPS=$httpsEnabled)")
            Telemetry.log("server.started", "port=$port https=$httpsEnabled took=${took}ms")
        } catch (t: Throwable) {
            Log.e(tag, "Failed to start server", t)
            Telemetry.error("server.start.failed", t)
            onError?.invoke(t)
        }
    }

    fun stop() {
        try {
            engine?.stop(500, 1500)
        } catch (_: Throwable) {
        }
        engine = null
        Log.i(tag, "Server stopped")
        Telemetry.log("server.stopped")
    }

    private fun Application.configure() {
        install(DefaultHeaders) {
            header("Server", "TorrentBox/1.0")
        }
        install(AutoHeadResponse)
        install(PartialContent)
        install(StatusPages) {
            exception<Throwable> { call, cause ->
                Log.e(tag, "Unhandled error", cause)
                call.respondText(
                    "Internal error: ${cause.message}",
                    status = HttpStatusCode.InternalServerError
                )
            }
        }

        // Authentication middleware: every request except /unlock, /api/unlock,
        // /favicon.ico, /app.css, /app.js needs a valid session or trusted cookie.
        // If the user disabled "Require PIN" in settings we skip entirely.
        val appContext = this@FileTransferServer.context
        intercept(ApplicationCallPipeline.Plugins) {
            val path = call.request.path()
            if (isPublicPath(path)) return@intercept

            val requirePin = try {
                AppPrefs.requirePin(appContext).first()
            } catch (_: Throwable) { true }
            if (!requirePin) return@intercept

            val sid = call.request.cookies[PinAuth.COOKIE_SID]
            val tdid = call.request.cookies[PinAuth.COOKIE_TDID]
            val result = pinAuth.validate(sid, tdid)
            when (result) {
                is ValidateResult.Authorized -> {
                    result.newSidCookie?.let { setCookie(call, PinAuth.COOKIE_SID, it, shortLived = true) }
                    result.newTdidCookie?.let { setCookie(call, PinAuth.COOKIE_TDID, it, shortLived = false) }
                    // fall through to route handlers
                }
                ValidateResult.Unauthorized -> {
                    if (path.startsWith("/api/")) {
                        call.respondText(
                            """{"error":"unauthorized"}""",
                            ContentType.Application.Json,
                            HttpStatusCode.Unauthorized
                        )
                    } else {
                        call.respondRedirect("/unlock")
                    }
                    finish()
                    return@intercept
                }
            }
        }

        routing {
            // ----- Auth ---------
            get("/unlock") {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                // If no TOTP secret has been set up yet, redirect to an
                // informational page — the user must complete enrollment on
                // the phone before anyone can unlock remotely.
                if (!TotpStore.isEnrolled(appContext)) {
                    call.respondText(
                        WebUI.notEnrolledHtml(BuildConfig.VERSION_NAME),
                        ContentType.Text.Html
                    )
                    return@get
                }
                call.respondText(
                    WebUI.unlockHtml(version = BuildConfig.VERSION_NAME),
                    ContentType.Text.Html
                )
            }
            post("/api/unlock") { handleUnlock(call) }
            post("/api/logout") { handleLogout(call) }

            // ----- Web UI ----------
            // All three dynamic assets get `no-store` so browsers never serve
            // a stale version after the app updates. (v1.6.1 users reported
            // their browsers kept the old JS with no ZIP button.)
            get("/") {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(WebUI.indexHtml(BuildConfig.VERSION_NAME), ContentType.Text.Html)
            }
            get("/app.css") {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(WebUI.cssContent(), ContentType.Text.CSS)
            }
            get("/app.js") {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respondText(WebUI.jsContent(), ContentType.Text.JavaScript)
            }
            get("/favicon.ico") {
                call.respondBytes(ByteArray(0), ContentType.parse("image/x-icon"))
            }

            // ----- API ----------
            get("/api/files") { handleListFiles(call) }
            get("/api/files/{id}") { handleDownloadFile(call) }
            post("/api/upload") { handleUpload(call) }

            // Folder-browser APIs
            get("/api/folders") { handleListFolders(call) }
            get("/api/folders/{id}/list") { handleListFolderEntries(call) }
            get("/api/folders/{id}/file") { handleDownloadFolderEntry(call) }
            get("/api/folders/{id}/thumb") { handleFolderThumbnail(call) }
            get("/api/folders/{id}/zip") { handleFolderZip(call) }

            // Throughput diagnostic: streams N megabytes of zeros. Useful for
            // benchmarking LAN performance independent of MediaStore/disk I/O.
            get("/api/benchmark") { handleBenchmark(call) }

            // ----- TorrentBox: torrent management ----------
            get("/api/torrents") { handleListTorrents(call) }
            post("/api/torrents/add") { handleAddTorrent(call) }
            post("/api/torrents/{hash}/pause") {
                val h = call.parameters["hash"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                TorrentEngine.pause(h)
                call.respondText("""{"ok":true}""", ContentType.Application.Json)
            }
            post("/api/torrents/{hash}/resume") {
                val h = call.parameters["hash"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                TorrentEngine.resume(h)
                call.respondText("""{"ok":true}""", ContentType.Application.Json)
            }
            post("/api/torrents/{hash}/delete") {
                val h = call.parameters["hash"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                val deleteFiles = call.request.queryParameters["files"] == "1"
                TorrentEngine.remove(h, deleteFiles)
                call.respondText("""{"ok":true}""", ContentType.Application.Json)
            }
        }
    }

    private suspend fun handleListTorrents(call: ApplicationCall) {
        val list = TorrentEngine.torrents.value
        val json = buildString {
            append("{\"torrents\":[")
            list.forEachIndexed { i, t ->
                if (i > 0) append(',')
                append('{')
                append("\"hash\":\"").append(t.hash).append("\",")
                append("\"name\":\"").append(jsonEscape(t.name)).append("\",")
                append("\"total\":").append(t.totalBytes).append(',')
                append("\"done\":").append(t.downloadedBytes).append(',')
                append("\"up\":").append(t.uploadedBytes).append(',')
                append("\"dlRate\":").append(t.downloadRate).append(',')
                append("\"upRate\":").append(t.uploadRate).append(',')
                append("\"peers\":").append(t.peers).append(',')
                append("\"seeds\":").append(t.seeds).append(',')
                append("\"progress\":").append(t.progress).append(',')
                append("\"state\":\"").append(t.state.name).append("\",")
                append("\"eta\":").append(t.etaSeconds).append(',')
                append("\"savePath\":\"").append(jsonEscape(t.savePath)).append("\",")
                append("\"addedAt\":").append(t.addedAt)
                append('}')
            }
            append("],\"running\":").append(TorrentEngine.running.value)
            append(",\"downloadDir\":\"").append(jsonEscape(TorrentEngine.downloadDir.absolutePath)).append('"')
            append('}')
        }
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondText(json, ContentType.Application.Json)
    }

    private suspend fun handleAddTorrent(call: ApplicationCall) {
        val contentType = call.request.headers[HttpHeaders.ContentType].orEmpty()
        val result: String? = if (contentType.startsWith("multipart/")) {
            // .torrent file upload
            var hash: String? = null
            call.receiveMultipart().forEachPart { part ->
                if (part is PartData.FileItem && hash == null) {
                    val bytes = part.streamProvider().use { it.readBytes() }
                    hash = TorrentEngine.addTorrentBytes(bytes, part.originalFileName)
                }
                part.dispose()
            }
            hash
        } else {
            val params = try { call.receiveParameters() } catch (_: Throwable) { null }
            val magnet = params?.get("magnet")?.trim().orEmpty()
            if (magnet.startsWith("magnet:")) TorrentEngine.addMagnet(magnet) else null
        }
        if (result == null) {
            call.respondText(
                """{"ok":false,"error":"invalid_magnet_or_file"}""",
                ContentType.Application.Json,
                HttpStatusCode.BadRequest
            )
            return
        }
        call.respondText(
            """{"ok":true,"hash":"$result"}""",
            ContentType.Application.Json
        )
    }

    /** Whether this path bypasses the auth middleware. */
    private fun isPublicPath(path: String): Boolean {
        return when {
            path == "/unlock" -> true
            path == "/api/unlock" -> true
            path == "/favicon.ico" -> true
            path.startsWith("/app.css") -> true
            path.startsWith("/app.js") -> true
            else -> false
        }
    }

    private fun setCookie(call: ApplicationCall, name: String, value: String, shortLived: Boolean) {
        call.response.cookies.append(
            Cookie(
                name = name,
                value = value,
                encoding = CookieEncoding.RAW,
                path = "/",
                httpOnly = true,
                maxAge = if (shortLived) 0 /* session */ else 60 * 60 * 24 * 30 /* 30d */,
                extensions = mapOf("SameSite" to "Lax")
            )
        )
    }

    private fun clearCookie(call: ApplicationCall, name: String) {
        call.response.cookies.append(
            Cookie(
                name = name,
                value = "",
                encoding = CookieEncoding.RAW,
                path = "/",
                httpOnly = true,
                maxAge = 0,
                extensions = mapOf("SameSite" to "Lax")
            )
        )
    }

    /**
     * Verify a TOTP code (or a one-time recovery code) submitted by the
     * browser. On success, issues a 24-hour session cookie. The form param
     * is still named `pin` for backwards compatibility with the /unlock
     * form; it now carries the 6-digit Authenticator code.
     */
    private suspend fun handleUnlock(call: ApplicationCall) {
        val params = try { call.receiveParameters() } catch (_: Throwable) { null }
        val code = params?.get("pin")?.trim().orEmpty()
        val remember = params?.get("remember") == "1"
        val ip = call.request.local.remoteHost
        val ua = call.request.headers[HttpHeaders.UserAgent].orEmpty()

        val result = pinAuth.unlock(code, remember, ip, ua)
        when (result) {
            is AuthResult.Success -> {
                setCookie(call, PinAuth.COOKIE_SID, result.sidCookie, shortLived = true)
                if (result.tdidCookie != null) {
                    setCookie(call, PinAuth.COOKIE_TDID, result.tdidCookie, shortLived = false)
                }
                Telemetry.log("auth.unlock.ok", "remember=$remember")
                call.respondText("""{"ok":true}""", ContentType.Application.Json)
            }
            AuthResult.NotEnrolled -> {
                Telemetry.log("auth.unlock.not_enrolled")
                call.respondText(
                    """{"ok":false,"error":"not_enrolled"}""",
                    ContentType.Application.Json,
                    HttpStatusCode.ServiceUnavailable
                )
            }
            is AuthResult.BadCode -> {
                Telemetry.log("auth.unlock.bad", "remaining=${result.remainingAttempts}")
                call.respondText(
                    """{"ok":false,"error":"bad_code","remaining":${result.remainingAttempts}}""",
                    ContentType.Application.Json,
                    HttpStatusCode.Unauthorized
                )
            }
            AuthResult.RateLimited -> {
                Telemetry.log("auth.unlock.rate_limited")
                call.respondText(
                    """{"ok":false,"error":"rate_limited"}""",
                    ContentType.Application.Json,
                    HttpStatusCode.TooManyRequests
                )
            }
        }
    }

    private suspend fun handleLogout(call: ApplicationCall) {
        clearCookie(call, PinAuth.COOKIE_SID)
        clearCookie(call, PinAuth.COOKIE_TDID)
        call.respondText("""{"ok":true}""", ContentType.Application.Json)
    }

    private suspend fun handleBenchmark(call: ApplicationCall) {
        val mb = (call.request.queryParameters["mb"]?.toIntOrNull() ?: 100)
            .coerceIn(1, 2048)
        val total = mb.toLong() * 1024L * 1024L
        call.response.header(HttpHeaders.ContentLength, total.toString())
        call.response.header(HttpHeaders.CacheControl, "no-store")
        val t0 = System.currentTimeMillis()
        val buf = ByteArray(IO_BUFFER) // zeros
        call.respondOutputStream(ContentType.Application.OctetStream, HttpStatusCode.OK) {
            BufferedOutputStream(this, IO_BUFFER).use { bo ->
                var remaining = total
                while (remaining > 0) {
                    val chunk = minOf(remaining, buf.size.toLong()).toInt()
                    bo.write(buf, 0, chunk)
                    remaining -= chunk
                }
                bo.flush()
            }
        }
        val dur = System.currentTimeMillis() - t0
        val mbps = if (dur > 0) (total / 1024.0 / 1024.0) / (dur / 1000.0) else 0.0
        Telemetry.log("benchmark.done", "mb=$mb durMs=$dur MBps=${"%.1f".format(mbps)}")
    }

    /**
     * Parses an HTTP Range header like "bytes=500-" or "bytes=500-999".
     * Only supports a single byte-range (not multi-part). Returns Pair(start, endInclusive)
     * where end is clamped to totalSize-1. Returns null if the header is absent or
     * malformed (in which case caller should respond 200 with the whole body).
     * Returns RANGE_INVALID sentinel if the header exists but is unsatisfiable.
     */
    private fun parseRange(header: String?, totalSize: Long): LongRange? {
        if (header == null || totalSize <= 0) return null
        val prefix = "bytes="
        if (!header.startsWith(prefix)) return null
        val spec = header.removePrefix(prefix).substringBefore(',').trim()
        if (spec.isEmpty()) return null
        return try {
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val startStr = spec.substring(0, dash).trim()
            val endStr = spec.substring(dash + 1).trim()
            if (startStr.isEmpty()) {
                // Suffix form: "bytes=-500" → last 500 bytes
                val len = endStr.toLong()
                if (len <= 0) return null
                val start = (totalSize - len).coerceAtLeast(0)
                start..(totalSize - 1)
            } else {
                val start = startStr.toLong()
                if (start < 0 || start >= totalSize) return null
                val end = if (endStr.isEmpty()) totalSize - 1
                          else endStr.toLong().coerceAtMost(totalSize - 1)
                if (end < start) return null
                start..end
            }
        } catch (_: Throwable) { null }
    }

    private suspend fun handleFolderThumbnail(call: ApplicationCall) {
        val id = call.parameters["id"] ?: return call.respond(HttpStatusCode.BadRequest, "Missing id")
        val src = TransferRepository.getFolderSource(id)
            ?.takeIf { it.enabled }
            ?: return call.respond(HttpStatusCode.NotFound, "Folder not found")
        val entryId = call.request.queryParameters["entry"]
            ?: return call.respond(HttpStatusCode.BadRequest, "Missing entry")
        val subPath = call.request.queryParameters["path"].orEmpty()

        val bytes = try {
            FolderReader.thumbnail(context, src, entryId, subPath)
        } catch (t: Throwable) {
            Log.w(tag, "thumbnail failed", t); null
        }
        if (bytes == null) {
            call.respond(HttpStatusCode.NotFound, "No thumbnail")
            return
        }
        // Aggressive client-side caching: thumbnails are effectively immutable per
        // entry id since MediaStore/SAF URIs for a given file don't change.
        call.response.header(HttpHeaders.CacheControl, "public, max-age=604800, immutable")
        call.respondBytes(bytes, ContentType.Image.JPEG)
    }

    private suspend fun handleFolderZip(call: ApplicationCall) {
        val id = call.parameters["id"] ?: return call.respond(HttpStatusCode.BadRequest, "Missing id")
        val src = TransferRepository.getFolderSource(id)
            ?.takeIf { it.enabled }
            ?: return call.respond(HttpStatusCode.NotFound, "Folder not found")
        val subPath = call.request.queryParameters["path"].orEmpty()

        // Filename: either the leaf of subPath or the folder source name.
        val leaf = subPath.trim('/').substringAfterLast('/', missingDelimiterValue = "")
        val zipName = (if (leaf.isNotEmpty()) leaf else src.name).ifBlank { "folder" } + ".zip"

        call.response.header(
            HttpHeaders.ContentDisposition,
            ContentDisposition.Attachment.withParameter(
                ContentDisposition.Parameters.FileName, zipName
            ).toString()
        )
        val transferId = UUID.randomUUID().toString()
        TransferRepository.upsertTransfer(
            TransferProgress(
                id = transferId,
                name = zipName,
                direction = TransferProgress.Direction.UPLOAD,
                bytesTransferred = 0,
                totalBytes = -1L
            )
        )
        val t0 = System.currentTimeMillis()
        Telemetry.log("folder.zip.begin", "folder=${src.id} path=$subPath")
        try {
            call.respondOutputStream(ContentType.Application.Zip, HttpStatusCode.OK) {
                FolderReader.writeZip(context, src, subPath, this, src.name)
                flush()
            }
            val dur = System.currentTimeMillis() - t0
            Telemetry.log("folder.zip.done", "folder=${src.id} durMs=$dur")
            TransferRepository.upsertTransfer(
                TransferProgress(
                    id = transferId,
                    name = zipName,
                    direction = TransferProgress.Direction.UPLOAD,
                    bytesTransferred = 0,
                    totalBytes = -1L,
                    completed = true
                )
            )
        } catch (t: Throwable) {
            Log.w(tag, "folder zip aborted", t)
            Telemetry.error("folder.zip.fail", t)
            TransferRepository.upsertTransfer(
                TransferProgress(
                    id = transferId,
                    name = zipName,
                    direction = TransferProgress.Direction.UPLOAD,
                    bytesTransferred = 0,
                    totalBytes = -1L,
                    failed = true
                )
            )
        }
    }

    // ---------------- Folder handlers ----------------

    private suspend fun handleListFolders(call: ApplicationCall) {
        val folders = TransferRepository.folderSources.value.filter { it.enabled }
        val json = buildString {
            append("{\"folders\":[")
            folders.forEachIndexed { i, f ->
                if (i > 0) append(',')
                append('{')
                append("\"id\":\"").append(jsonEscape(f.id)).append("\",")
                append("\"name\":\"").append(jsonEscape(f.name)).append("\",")
                append("\"emoji\":\"").append(jsonEscape(f.emoji)).append("\",")
                val type = when (f) {
                    is FolderSource.Media -> "media"
                    is FolderSource.Saf -> "saf"
                }
                append("\"type\":\"").append(type).append('"')
                append('}')
            }
            append("]}")
        }
        call.respondText(json, ContentType.Application.Json)
    }

    private suspend fun handleListFolderEntries(call: ApplicationCall) {
        val id = call.parameters["id"] ?: return call.respond(HttpStatusCode.BadRequest, "Missing id")
        val src = TransferRepository.getFolderSource(id)
            ?.takeIf { it.enabled }
            ?: return call.respond(HttpStatusCode.NotFound, "Folder not found")
        val subPath = call.request.queryParameters["path"].orEmpty()
        val entries = try {
            FolderReader.list(context, src, subPath)
        } catch (t: Throwable) {
            Log.w(tag, "list folder failed", t)
            emptyList()
        }
        val json = buildString {
            append("{\"folderId\":\"").append(jsonEscape(src.id)).append("\",")
            append("\"folderName\":\"").append(jsonEscape(src.name)).append("\",")
            append("\"path\":\"").append(jsonEscape(subPath)).append("\",")
            append("\"entries\":[")
            entries.forEachIndexed { i, e ->
                if (i > 0) append(',')
                append('{')
                append("\"name\":\"").append(jsonEscape(e.name)).append("\",")
                append("\"isDir\":").append(e.isDirectory).append(',')
                append("\"id\":\"").append(jsonEscape(e.entryId)).append("\",")
                append("\"size\":").append(e.size).append(',')
                append("\"mime\":\"").append(jsonEscape(e.mimeType)).append("\",")
                append("\"mod\":").append(e.modifiedAt).append(',')
                append("\"thumb\":").append(e.hasThumb)
                append('}')
            }
            append("]}")
        }
        call.respondText(json, ContentType.Application.Json)
    }

    private suspend fun handleDownloadFolderEntry(call: ApplicationCall) {
        val id = call.parameters["id"] ?: return call.respond(HttpStatusCode.BadRequest, "Missing id")
        val src = TransferRepository.getFolderSource(id)
            ?.takeIf { it.enabled }
            ?: return call.respond(HttpStatusCode.NotFound, "Folder not found")
        val entryId = call.request.queryParameters["entry"]
            ?: return call.respond(HttpStatusCode.BadRequest, "Missing entry")
        val subPath = call.request.queryParameters["path"].orEmpty()
        val displayName = call.request.queryParameters["name"] ?: "file"
        val mime = call.request.queryParameters["mime"].orEmpty()

        // First determine the total size without seeking, so we can validate
        // any Range header the client sent.
        val sizeProbe = try {
            FolderReader.openStream(context, src, entryId, subPath)
        } catch (t: Throwable) {
            Log.w(tag, "openStream(size probe) failed", t); null
        } ?: return call.respond(HttpStatusCode.NotFound, "Entry not found")
        val totalSize = sizeProbe.second
        // Close the probe stream — we'll reopen with the correct offset.
        try { sizeProbe.first.close() } catch (_: Throwable) {}

        val rangeHeader = call.request.headers[HttpHeaders.Range]
        val range = parseRange(rangeHeader, totalSize)

        val start: Long = range?.first ?: 0L
        val end: Long = range?.last ?: (totalSize - 1).coerceAtLeast(0L)
        val length = if (totalSize > 0) end - start + 1 else -1L

        // Reopen the stream at the desired offset.
        val input = try {
            FolderReader.openStream(context, src, entryId, subPath, offset = start)?.first
        } catch (t: Throwable) {
            Log.w(tag, "openStream(with offset) failed", t); null
        } ?: return call.respond(HttpStatusCode.InternalServerError, "Cannot open")

        val contentType = try {
            ContentType.parse(mime.ifBlank { "application/octet-stream" })
        } catch (_: Throwable) {
            ContentType.Application.OctetStream
        }
        call.response.header(
            HttpHeaders.ContentDisposition,
            ContentDisposition.Attachment.withParameter(
                ContentDisposition.Parameters.FileName, displayName
            ).toString()
        )
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        if (length > 0) call.response.header(HttpHeaders.ContentLength, length.toString())
        val status = if (range != null) {
            call.response.header(HttpHeaders.ContentRange, "bytes $start-$end/$totalSize")
            HttpStatusCode.PartialContent
        } else HttpStatusCode.OK

        val transferId = UUID.randomUUID().toString()
        TransferRepository.upsertTransfer(
            TransferProgress(
                id = transferId,
                name = displayName,
                direction = TransferProgress.Direction.UPLOAD,
                bytesTransferred = start,
                totalBytes = totalSize
            )
        )
        var bytesSent = start
        val t0 = System.currentTimeMillis()
        Telemetry.log(
            if (range != null) "folder.download.resume" else "folder.download.begin",
            "folder=${src.id} size=$totalSize mime=$mime start=$start end=$end"
        )
        try {
            call.respondOutputStream(contentType, status) {
                val bufferedOut = BufferedOutputStream(this, IO_BUFFER)
                val progress = ProgressThrottle {
                    TransferRepository.upsertTransfer(
                        TransferProgress(
                            id = transferId,
                            name = displayName,
                            direction = TransferProgress.Direction.UPLOAD,
                            bytesTransferred = it,
                            totalBytes = totalSize
                        )
                    )
                }
                input.use { stream ->
                    val buf = ByteArray(IO_BUFFER)
                    var remaining = length
                    while (true) {
                        val want = if (remaining < 0) buf.size
                                   else minOf(buf.size.toLong(), remaining).toInt()
                        if (want <= 0) break
                        val read = stream.read(buf, 0, want)
                        if (read <= 0) break
                        bufferedOut.write(buf, 0, read)
                        bytesSent += read
                        if (remaining > 0) remaining -= read
                        progress.update(bytesSent)
                    }
                    bufferedOut.flush()
                }
            }
            TransferRepository.upsertTransfer(
                TransferProgress(
                    id = transferId,
                    name = displayName,
                    direction = TransferProgress.Direction.UPLOAD,
                    bytesTransferred = bytesSent,
                    totalBytes = totalSize,
                    completed = true
                )
            )
            val dur = System.currentTimeMillis() - t0
            Telemetry.log(
                "folder.download.done",
                "folder=${src.id} bytes=${bytesSent - start} durMs=$dur"
            )
        } catch (t: Throwable) {
            Log.w(tag, "folder download aborted", t)
            Telemetry.error("folder.download.fail", t)
            TransferRepository.upsertTransfer(
                TransferProgress(
                    id = transferId,
                    name = displayName,
                    direction = TransferProgress.Direction.UPLOAD,
                    bytesTransferred = bytesSent,
                    totalBytes = totalSize,
                    failed = true
                )
            )
        }
    }

    // ---------------- Handlers ----------------

    private suspend fun handleListFiles(call: ApplicationCall) {
        val files = TransferRepository.sharedFiles.value
        val json = buildString {
            append("{\"files\":[")
            files.forEachIndexed { i, f ->
                if (i > 0) append(',')
                append('{')
                append("\"id\":\"").append(jsonEscape(f.id)).append("\",")
                append("\"name\":\"").append(jsonEscape(f.name)).append("\",")
                append("\"size\":").append(f.size).append(',')
                append("\"mime\":\"").append(jsonEscape(f.mimeType)).append('"')
                append('}')
            }
            append("]}")
        }
        call.respondText(json, ContentType.Application.Json)
    }

    private suspend fun handleDownloadFile(call: ApplicationCall) {
        val id = call.parameters["id"] ?: run {
            call.respond(HttpStatusCode.BadRequest, "Missing id")
            return
        }
        val file = TransferRepository.getSharedFile(id) ?: run {
            call.respond(HttpStatusCode.NotFound, "File not found")
            return
        }

        val totalSize = file.size
        val rangeHeader = call.request.headers[HttpHeaders.Range]
        val range = parseRange(rangeHeader, totalSize)
        val start: Long = range?.first ?: 0L
        val end: Long = range?.last ?: (totalSize - 1).coerceAtLeast(0L)
        val length = if (totalSize > 0) end - start + 1 else -1L

        // Detect unsatisfiable range (header present but invalid).
        if (rangeHeader != null && range == null && totalSize > 0) {
            call.response.header(HttpHeaders.ContentRange, "bytes */$totalSize")
            call.respond(HttpStatusCode.RequestedRangeNotSatisfiable, "Invalid range")
            return
        }

        val pair = try {
            FolderReader.openUriSeekable(context, file.uri, offset = start, fallbackSize = totalSize)
        } catch (t: Throwable) {
            Log.w(tag, "openUriSeekable failed", t); null
        } ?: run {
            call.respond(HttpStatusCode.InternalServerError, "Cannot open file")
            return
        }
        val input = pair.first

        val transferId = UUID.randomUUID().toString()
        TransferRepository.upsertTransfer(
            TransferProgress(
                id = transferId,
                name = file.name,
                direction = TransferProgress.Direction.UPLOAD, // phone uploads to browser
                bytesTransferred = start,
                totalBytes = totalSize
            )
        )
        connectedPeers.incrementAndGet()
        TransferRepository.updateServerState { it.copy(connectedPeers = connectedPeers.get()) }
        val startedAt = System.currentTimeMillis()
        val peerUa = call.request.headers[HttpHeaders.UserAgent]?.take(120)
        Telemetry.log(
            if (range != null) "download.resume" else "download.begin",
            "mime=${file.mimeType} size=$totalSize start=$start end=$end ua=${peerUa ?: "?"}"
        )

        val contentType = try {
            ContentType.parse(file.mimeType)
        } catch (_: Throwable) {
            ContentType.Application.OctetStream
        }

        call.response.header(
            HttpHeaders.ContentDisposition,
            ContentDisposition.Attachment.withParameter(
                ContentDisposition.Parameters.FileName,
                file.name
            ).toString()
        )
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        if (length > 0) call.response.header(HttpHeaders.ContentLength, length.toString())
        val status = if (range != null) {
            call.response.header(HttpHeaders.ContentRange, "bytes $start-$end/$totalSize")
            HttpStatusCode.PartialContent
        } else HttpStatusCode.OK

        var bytesSent = start
        try {
            call.respondOutputStream(contentType, status) {
                val bufferedOut = BufferedOutputStream(this, IO_BUFFER)
                val progress = ProgressThrottle {
                    TransferRepository.upsertTransfer(
                        TransferProgress(
                            id = transferId,
                            name = file.name,
                            direction = TransferProgress.Direction.UPLOAD,
                            bytesTransferred = it,
                            totalBytes = totalSize
                        )
                    )
                }
                input.use { stream ->
                    val buf = ByteArray(IO_BUFFER)
                    var remaining = length
                    while (true) {
                        val want = if (remaining < 0) buf.size
                                   else minOf(buf.size.toLong(), remaining).toInt()
                        if (want <= 0) break
                        val read = stream.read(buf, 0, want)
                        if (read <= 0) break
                        bufferedOut.write(buf, 0, read)
                        bytesSent += read
                        if (remaining > 0) remaining -= read
                        progress.update(bytesSent)
                    }
                    bufferedOut.flush()
                }
            }
            TransferRepository.upsertTransfer(
                TransferProgress(
                    id = transferId,
                    name = file.name,
                    direction = TransferProgress.Direction.UPLOAD,
                    bytesTransferred = bytesSent,
                    totalBytes = totalSize,
                    completed = true
                )
            )
            val dur = System.currentTimeMillis() - startedAt
            val deliveredBytes = bytesSent - start
            val bps = if (dur > 0) deliveredBytes * 1000 / dur else 0
            Telemetry.log("download.done", "bytes=$deliveredBytes durMs=$dur Bps=$bps")
        } catch (t: Throwable) {
            Log.w(tag, "Download aborted", t)
            Telemetry.error("download.fail", t)
            TransferRepository.upsertTransfer(
                TransferProgress(
                    id = transferId,
                    name = file.name,
                    direction = TransferProgress.Direction.UPLOAD,
                    bytesTransferred = bytesSent,
                    totalBytes = totalSize,
                    failed = true
                )
            )
        } finally {
            connectedPeers.decrementAndGet()
            TransferRepository.updateServerState { it.copy(connectedPeers = connectedPeers.get()) }
        }
    }

    private suspend fun handleUpload(call: ApplicationCall) {
        val multipart: MultiPartData = call.receiveMultipart()
        val saved = mutableListOf<String>()
        val downloadDir = ensureDownloadDir()
        connectedPeers.incrementAndGet()
        TransferRepository.updateServerState { it.copy(connectedPeers = connectedPeers.get()) }
        val peerUa = call.request.headers[HttpHeaders.UserAgent]?.take(120)
        Telemetry.log("upload.begin", "ua=${peerUa ?: "?"}")

        try {
            multipart.forEachPart { part ->
                if (part is PartData.FileItem) {
                    val origName = part.originalFileName ?: "upload_${System.currentTimeMillis()}"
                    val target = uniqueFile(downloadDir, origName)
                    val transferId = UUID.randomUUID().toString()

                    val total = (part.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: -1L)
                    TransferRepository.upsertTransfer(
                        TransferProgress(
                            id = transferId,
                            name = origName,
                            direction = TransferProgress.Direction.DOWNLOAD,
                            bytesTransferred = 0,
                            totalBytes = total
                        )
                    )

                    var bytes = 0L
                    try {
                        val progress = ProgressThrottle {
                            TransferRepository.upsertTransfer(
                                TransferProgress(
                                    id = transferId,
                                    name = origName,
                                    direction = TransferProgress.Direction.DOWNLOAD,
                                    bytesTransferred = it,
                                    totalBytes = total
                                )
                            )
                        }
                        part.streamProvider().use { input ->
                            BufferedOutputStream(target.outputStream(), IO_BUFFER).use { out ->
                                val buf = ByteArray(IO_BUFFER)
                                while (true) {
                                    val read = input.read(buf)
                                    if (read <= 0) break
                                    out.write(buf, 0, read)
                                    bytes += read
                                    progress.update(bytes)
                                }
                            }
                        }
                        val received = ReceivedFile(
                            name = target.name,
                            size = target.length(),
                            path = target.absolutePath,
                            receivedAt = System.currentTimeMillis(),
                            mimeType = part.contentType?.toString() ?: "application/octet-stream"
                        )
                        TransferRepository.addReceivedFile(received)

                        // Auto-upload to the user's picked cloud folder, if configured.
                        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                            try {
                                val auto = AppPrefs.cloudAutoUpload(context).first()
                                val dest = AppPrefs.cloudDestUri(context).first()
                                if (auto && !dest.isNullOrBlank()) {
                                    com.torrentbox.personal.data.CloudUploader.upload(
                                        context, received
                                    )
                                }
                            } catch (_: Throwable) {
                                // best effort, CloudUploader publishes its own failure state
                            }
                        }
                        TransferRepository.upsertTransfer(
                            TransferProgress(
                                id = transferId,
                                name = origName,
                                direction = TransferProgress.Direction.DOWNLOAD,
                                bytesTransferred = bytes,
                                totalBytes = bytes,
                                completed = true
                            )
                        )
                        saved += target.name
                        Telemetry.log("upload.done", "bytes=$bytes mime=${part.contentType ?: "?"}")
                    } catch (t: Throwable) {
                        Log.w(tag, "Upload aborted: $origName", t)
                        Telemetry.error("upload.fail", t)
                        TransferRepository.upsertTransfer(
                            TransferProgress(
                                id = transferId,
                                name = origName,
                                direction = TransferProgress.Direction.DOWNLOAD,
                                bytesTransferred = bytes,
                                totalBytes = total,
                                failed = true
                            )
                        )
                    }
                }
                part.dispose()
            }
        } finally {
            connectedPeers.decrementAndGet()
            TransferRepository.updateServerState { it.copy(connectedPeers = connectedPeers.get()) }
        }

        val savedJson = saved.joinToString(",", "[", "]") { "\"${jsonEscape(it)}\"" }
        call.respondText(
            """{"ok":true,"saved":$savedJson}""",
            ContentType.Application.Json
        )
    }

    // ---------------- Helpers ----------------

    private fun ensureDownloadDir(): File {
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "TorrentBox"
        )
        val target = if (publicDir.canWrite() || publicDir.mkdirs()) publicDir
        else File(context.getExternalFilesDir(null), "TorrentBox").apply { mkdirs() }
        return target
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($i)$ext")
            i++
        }
        return candidate
    }

    /**
     * Throttles progress updates so the UI + StateFlow aren't hammered once
     * per 64 KB chunk during multi-GB transfers. Emits at most every ~100 ms
     * or every 1 MB of delta, whichever happens first. Always force-emits the
     * very first and (on caller's responsibility) the final byte count.
     */
    private class ProgressThrottle(
        private val intervalMs: Long = 100L,
        private val byteThreshold: Long = 1_048_576L,
        private val sink: (Long) -> Unit
    ) {
        private var lastEmitAt = 0L
        private var lastEmitBytes = 0L
        fun update(bytes: Long) {
            val now = System.currentTimeMillis()
            if (lastEmitAt == 0L ||
                now - lastEmitAt >= intervalMs ||
                bytes - lastEmitBytes >= byteThreshold
            ) {
                lastEmitAt = now
                lastEmitBytes = bytes
                sink(bytes)
            }
        }
    }

    private fun jsonEscape(s: String): String = buildString(s.length + 8) {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
            }
        }
    }
}
