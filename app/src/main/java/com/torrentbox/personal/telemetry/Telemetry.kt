package com.torrentbox.personal.telemetry

import android.content.Context
import android.os.Build
import android.util.Log
import com.torrentbox.personal.BuildConfig
import com.torrentbox.personal.data.AppPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Singleton client-side telemetry.
 *
 * Usage (after a one-time [init] in Application.onCreate):
 *   Telemetry.log("server.start", "port=8080 ip=192.168.1.5")
 *   Telemetry.error("fatal", throwable)
 *
 * Behaviour:
 *   • Fire-and-forget: never blocks the caller.
 *   • Batches up to [MAX_BATCH] events or waits [FLUSH_INTERVAL_MS], whichever first.
 *   • If offline or the endpoint fails, events spill to disk; a later flush retries them.
 *   • Respects the user's opt-out flag (AppPrefs.telemetryEnabled).
 */
object Telemetry {

    private const val TAG = "Telemetry"
    private const val MAX_BATCH = 20
    private const val FLUSH_INTERVAL_MS = 2_000L
    private const val MAX_QUEUE = 500
    private const val SPILL_FILE = "telemetry_queue.jsonl"

    private lateinit var appContext: Context
    private lateinit var scope: CoroutineScope
    private val channel = Channel<QueuedEvent>(capacity = MAX_QUEUE)
    @Volatile private var sid: String = ""
    @Volatile private var startedAtMs: Long = 0L
    @Volatile private var enabled: Boolean = true
    @Volatile private var contextSent: Boolean = false
    @Volatile private var ready: Boolean = false

    private val json = "application/json".toMediaType()
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(15, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun init(ctx: Context) {
        if (::appContext.isInitialized) return
        appContext = ctx.applicationContext
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

        scope.launch {
            // Load or create a persistent 8-hex session id.
            val existing = AppPrefs.sessionId(appContext).first()
            if (existing != null && existing.matches(Regex("^[a-f0-9]{8}\$"))) {
                sid = existing
                startedAtMs = AppPrefs.sessionStartedAt(appContext).first() ?: System.currentTimeMillis()
            } else {
                sid = randomHexSid()
                startedAtMs = System.currentTimeMillis()
                AppPrefs.setSessionId(appContext, sid, startedAtMs)
            }
            enabled = AppPrefs.telemetryEnabled(appContext).first()
            ready = true

            // Start flush loop.
            launch { runFlushLoop() }
            // Mirror user toggle changes.
            launch {
                AppPrefs.telemetryEnabled(appContext).collect { newVal ->
                    enabled = newVal
                    if (!newVal) runCatching { spillFile().delete() }
                }
            }
        }

        installCrashHandler()
    }

    fun log(tag: String, message: String = "") = enqueue(tag, message, "info")
    fun debug(tag: String, message: String = "") = enqueue(tag, message, "debug")
    fun warn(tag: String, message: String = "") = enqueue(tag, message, "warn")
    fun error(tag: String, message: String = "") = enqueue(tag, message, "error")

    fun error(tag: String, t: Throwable) {
        val msg = t.javaClass.simpleName + ": " + (t.message ?: "").take(400)
        enqueue(tag, msg, "error")
    }

    /** Current 8-hex session id (empty until init completes). */
    fun currentSid(): String = sid

    /** Reset (regenerate) the session id. */
    suspend fun resetSession() {
        sid = randomHexSid()
        startedAtMs = System.currentTimeMillis()
        AppPrefs.setSessionId(appContext, sid, startedAtMs)
        runCatching { spillFile().delete() }
        contextSent = false
    }

    // ---------- internals ----------

    private fun enqueue(tag: String, message: String, level: String) {
        if (!::appContext.isInitialized || !enabled) return
        val now = System.currentTimeMillis()
        val base = if (startedAtMs > 0) startedAtMs else now
        val ev = QueuedEvent(
            t = (now - base).coerceAtLeast(0),
            level = level,
            msg = buildMsg(tag, message)
        )
        if (!channel.trySend(ev).isSuccess) {
            Log.w(TAG, "dropped (queue full): ${ev.msg}")
        }
    }

    private fun buildMsg(tag: String, message: String): String {
        val capped = if (message.isBlank()) tag else "$tag $message"
        return if (capped.length > 1800) capped.substring(0, 1800) + "…" else capped
    }

    private suspend fun runFlushLoop() {
        // Retry previously-spilled events first.
        flushSpill()

        val buffer = mutableListOf<QueuedEvent>()
        while (scope.isActive) {
            val deadline = System.currentTimeMillis() + FLUSH_INTERVAL_MS
            while (System.currentTimeMillis() < deadline && buffer.size < MAX_BATCH) {
                val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(0)
                if (remaining == 0L) break
                val ev = withTimeoutOrNull(remaining) { channel.receive() } ?: break
                buffer += ev
            }
            if (buffer.isEmpty()) continue
            if (!enabled) { buffer.clear(); continue }

            val toSend = if (!contextSent) {
                contextSent = true
                listOf(buildContextEvent()) + buffer
            } else buffer.toList()

            val ok = postBatch(toSend)
            if (!ok) spill(buffer) // don't re-spill the context event
            buffer.clear()
        }
    }

    private fun buildContextEvent(): QueuedEvent {
        val ctx = listOf(
            "context",
            "app=torrentbox",
            "v=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})",
            "android=${Build.VERSION.RELEASE}(api${Build.VERSION.SDK_INT})",
            "device=${Build.MANUFACTURER}-${Build.MODEL}".replace(' ', '_'),
            "abi=${Build.SUPPORTED_ABIS.firstOrNull() ?: "?"}"
        ).joinToString(" ")
        return QueuedEvent(t = 0, level = "info", msg = ctx)
    }

    private fun postBatch(events: List<QueuedEvent>): Boolean {
        if (events.isEmpty()) return true
        if (sid.isEmpty() || startedAtMs <= 0) return false
        val body = buildJsonBody(events)
        val req = Request.Builder()
            .url(BuildConfig.TELEMETRY_URL)
            .post(body.toRequestBody(json))
            .header("X-App", "torrentbox-android")
            .header("User-Agent", userAgent())
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                val ok = resp.isSuccessful
                if (!ok) Log.w(TAG, "POST ${resp.code}: ${resp.message}")
                ok
            }
        } catch (t: Throwable) {
            Log.w(TAG, "POST failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    private fun buildJsonBody(events: List<QueuedEvent>): String {
        val sb = StringBuilder(256 + events.size * 96)
        sb.append('{')
        sb.append("\"sid\":\"").append(sid).append("\",")
        sb.append("\"startedAt\":").append(startedAtMs).append(',')
        sb.append("\"page\":\"android/").append(escape(BuildConfig.VERSION_NAME)).append("\",")
        sb.append("\"ua\":\"").append(escape(userAgent())).append("\",")
        sb.append("\"events\":[")
        events.forEachIndexed { i, e ->
            if (i > 0) sb.append(',')
            sb.append('{')
            sb.append("\"t\":").append(e.t).append(',')
            sb.append("\"level\":\"").append(e.level).append("\",")
            sb.append("\"msg\":\"").append(escape(e.msg)).append('"')
            sb.append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun userAgent(): String =
        "TorrentBox/${BuildConfig.VERSION_NAME} Android/${Build.VERSION.RELEASE} ${Build.MANUFACTURER} ${Build.MODEL}"

    private fun escape(s: String): String = buildString(s.length + 8) {
        for (c in s) when (c) {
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

    // ---------- offline spill ----------

    private fun spillFile(): File = File(appContext.cacheDir, SPILL_FILE)

    private fun spill(events: List<QueuedEvent>) {
        try {
            val f = spillFile()
            f.parentFile?.mkdirs()
            f.appendText(events.joinToString(separator = "\n", postfix = "\n") { ev ->
                val sb = StringBuilder(128)
                sb.append('{')
                sb.append("\"t\":").append(ev.t).append(',')
                sb.append("\"level\":\"").append(ev.level).append("\",")
                sb.append("\"msg\":\"").append(escape(ev.msg)).append('"')
                sb.append('}')
                sb.toString()
            })
            if (f.length() > 200_000) {
                val lines = f.readLines().takeLast(500)
                f.writeText(lines.joinToString("\n", postfix = "\n"))
            }
        } catch (_: Throwable) {}
    }

    private fun flushSpill() {
        val f = spillFile()
        if (!f.exists() || f.length() == 0L) return
        try {
            val pending = f.readLines()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    val t = Regex("\"t\":(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                    val lv = Regex("\"level\":\"(\\w+)\"").find(line)?.groupValues?.get(1) ?: "info"
                    val m = Regex("\"msg\":\"(.*)\"").find(line)?.groupValues?.get(1) ?: return@mapNotNull null
                    QueuedEvent(t = t, level = lv, msg = m.replace("\\\"", "\""))
                }
            if (pending.isEmpty()) { f.delete(); return }
            var allOk = true
            pending.chunked(MAX_BATCH).forEach { chunk ->
                if (!postBatch(chunk)) allOk = false
            }
            if (allOk) f.delete()
        } catch (_: Throwable) {}
    }

    // ---------- crash handler ----------

    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val stack = e.stackTraceToString().take(1500)
                val crash = listOf(
                    QueuedEvent(
                        t = (System.currentTimeMillis() - (if (startedAtMs > 0) startedAtMs else System.currentTimeMillis())).coerceAtLeast(0),
                        level = "error",
                        msg = "fatal thread=${t.name} ${e.javaClass.simpleName}: " +
                                (e.message?.take(200) ?: "") + "\n" + stack
                    )
                )
                if (enabled && sid.isNotEmpty()) postBatch(crash)
            } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }

    // ---------- util ----------

    private fun randomHexSid(): String {
        val bytes = ByteArray(4)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private data class QueuedEvent(val t: Long, val level: String, val msg: String)
}
