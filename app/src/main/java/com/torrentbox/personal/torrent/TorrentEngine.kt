package com.torrentbox.personal.torrent

import android.content.Context
import android.os.Environment
import android.util.Log
import com.torrentbox.personal.telemetry.Telemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.TorrentFinishedAlert
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * A per-torrent snapshot suitable for UI consumption. The `hash` is the
 * canonical 40-char hex info-hash and doubles as a stable id.
 */
data class TorrentSummary(
    val hash: String,
    val name: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val uploadedBytes: Long,
    val downloadRate: Long,
    val uploadRate: Long,
    val peers: Int,
    val seeds: Int,
    val progress: Float,
    val state: State,
    val savePath: String,
    val addedAt: Long
) {
    enum class State { QUEUED, CHECKING, DOWNLOADING, SEEDING, PAUSED, ERROR, FINISHED }

    val etaSeconds: Long
        get() {
            if (downloadRate <= 0 || totalBytes <= 0) return -1
            val remaining = totalBytes - downloadedBytes
            if (remaining <= 0) return 0
            return remaining / downloadRate
        }
}

/**
 * Wraps libtorrent4j's SessionManager. Singleton started/stopped alongside
 * the foreground service. Keeps its own map of hash → handle because the
 * SessionManager doesn't expose an iterator in the versions we target.
 *
 * All blocking libtorrent calls happen on Dispatchers.IO. The polling
 * coroutine converts session state → StateFlow every 1 s while any torrent
 * is active, every 5 s otherwise (to keep battery drain minimal).
 */
object TorrentEngine {

    private const val TAG = "TorrentEngine"

    private val _torrents = MutableStateFlow<List<TorrentSummary>>(emptyList())
    val torrents: StateFlow<List<TorrentSummary>> = _torrents.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private var session: SessionManager? = null
    private var scope: CoroutineScope? = null
    private var pollJob: Job? = null
    private var context: Context? = null

    /** Live map of managed torrents: hash (hex, lowercase) → handle. */
    private val handles = ConcurrentHashMap<String, TorrentHandle>()

    val downloadDir: File
        get() = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "TorrentBox"
        )

    private fun resumeDir(ctx: Context): File =
        File(ctx.filesDir, "torrent_resume").apply { mkdirs() }

    fun start(ctx: Context) {
        if (_running.value) return
        context = ctx.applicationContext
        try {
            downloadDir.mkdirs()
            resumeDir(ctx).mkdirs()

            val mgr = SessionManager()
            val settings = SettingsPack()
                .setString(settings_pack.string_types.user_agent.swigValue(), "TorrentBox/0.1.0 libtorrent/2.0")
                .setBoolean(settings_pack.bool_types.enable_dht.swigValue(), true)
                .setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), true)
                .setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), true)
                .setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), true)
                .setInteger(settings_pack.int_types.connections_limit.swigValue(), 200)
                .setInteger(settings_pack.int_types.active_downloads.swigValue(), 8)
                .setInteger(settings_pack.int_types.active_seeds.swigValue(), 16)
                .setInteger(settings_pack.int_types.active_limit.swigValue(), 32)

            val params = SessionParams(settings)
            mgr.start(params)

            mgr.addListener(object : AlertListener {
                override fun types(): IntArray? = null
                override fun alert(a: Alert<*>) {
                    when (a.type()) {
                        AlertType.ADD_TORRENT -> {
                            val h = (a as AddTorrentAlert).handle()
                            val hash = h.infoHash().toHex()
                            handles[hash] = h
                            val n = try { h.status().name().orEmpty() } catch (_: Throwable) { hash.take(8) }
                            Log.i(TAG, "Torrent added: $n")
                            Telemetry.log("torrent.added", "hash=$hash")
                        }
                        AlertType.TORRENT_FINISHED -> {
                            val h = (a as TorrentFinishedAlert).handle()
                            val hash = h.infoHash().toHex()
                            val n = try { h.status().name().orEmpty() } catch (_: Throwable) { hash.take(8) }
                            Log.i(TAG, "Torrent finished: $n")
                            Telemetry.log("torrent.finished", "hash=$hash")
                        }
                        AlertType.TORRENT_REMOVED -> {
                            // We can't reliably get a hash here across versions; clean up via our own remove() path.
                        }
                        else -> { /* ignore */ }
                    }
                }
            })

            session = mgr
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

            // Restore .torrent files from resume dir so downloads survive restart.
            loadResumeFiles(ctx, mgr)

            pollJob = scope!!.launch { pollLoop() }

            _running.value = true
            Log.i(TAG, "TorrentEngine started. Dest=${downloadDir.absolutePath}")
            Telemetry.log("torrent.engine.start", "dest=${downloadDir.absolutePath}")
        } catch (t: Throwable) {
            Log.e(TAG, "start failed", t)
            Telemetry.error("torrent.engine.start.fail", t)
        }
    }

    fun stop() {
        pollJob?.cancel(); pollJob = null
        scope?.cancel(); scope = null
        try {
            session?.stop()
        } catch (t: Throwable) {
            Log.w(TAG, "stop failed", t)
        }
        session = null
        handles.clear()
        _torrents.value = emptyList()
        _running.value = false
    }

    /** Add by magnet URI. Returns hex info-hash parsed from the magnet. */
    fun addMagnet(magnet: String): String? {
        val mgr = session ?: return null
        return try {
            // libtorrent4j 2.1.x: download(String magnet, File saveDir, torrent_flags_t)
            // Pass a default/empty flag set (auto-managed behavior).
            mgr.download(magnet, downloadDir, torrent_flags_t())
            Regex("xt=urn:btih:([A-Fa-f0-9]{40})")
                .find(magnet)?.groupValues?.getOrNull(1)?.lowercase()
        } catch (t: Throwable) {
            Log.w(TAG, "addMagnet failed", t)
            Telemetry.error("torrent.addMagnet.fail", t)
            null
        }
    }

    /** Add by .torrent file bytes. Returns info-hash or null. */
    fun addTorrentBytes(bytes: ByteArray, name: String? = null): String? {
        val mgr = session ?: return null
        return try {
            // Persist the .torrent to a temp file libtorrent can hand back to us.
            val ctx = context ?: return null
            val tmp = File(ctx.cacheDir, "add-${System.currentTimeMillis()}.torrent").apply {
                writeBytes(bytes)
            }
            val ti = TorrentInfo(tmp)
            // libtorrent4j 2.1.x signature: download(TorrentInfo, File)
            mgr.download(ti, downloadDir)
            val hash = ti.infoHash().toHex()
            tmp.copyTo(File(resumeDir(ctx), "$hash.torrent"), overwrite = true)
            tmp.delete()
            hash
        } catch (t: Throwable) {
            Log.w(TAG, "addTorrentBytes failed", t)
            Telemetry.error("torrent.addTorrent.fail", t)
            null
        }
    }

    fun pause(hash: String) { handles[hash.lowercase()]?.pause() }
    fun resume(hash: String) { handles[hash.lowercase()]?.resume() }
    fun remove(hash: String, deleteFiles: Boolean = false) {
        val key = hash.lowercase()
        val mgr = session ?: return
        val handle = handles.remove(key) ?: return
        try {
            val sp = try { statusSavePath(handle) } catch (_: Throwable) { null }
            val n = try { handle.status().name() } catch (_: Throwable) { null }
            mgr.remove(handle)
            if (deleteFiles && !sp.isNullOrBlank() && !n.isNullOrBlank()) {
                val target = File(sp, n)
                if (target.exists()) target.deleteRecursively()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "remove failed", t)
        }
        context?.let { ctx ->
            File(resumeDir(ctx), "$key.torrent").takeIf { it.exists() }?.delete()
        }
    }

    /**
     * `TorrentStatus.savePath` was present on older libtorrent4j but renamed
     * to a method in newer versions. Try both via reflection to stay compatible.
     */
    private fun statusSavePath(h: TorrentHandle): String? {
        return try {
            val s = h.status()
            val method = s.javaClass.getMethod("savePath")
            method.invoke(s) as? String
        } catch (_: Throwable) { null }
    }

    /** Fetches boolean "isPaused" from status across the naming drift. */
    private fun statusIsPaused(s: TorrentStatus): Boolean {
        return try {
            val m = s.javaClass.getMethod("isPaused")
            m.invoke(s) as? Boolean ?: false
        } catch (_: Throwable) {
            try {
                val m = s.javaClass.getMethod("paused")
                m.invoke(s) as? Boolean ?: false
            } catch (_: Throwable) { false }
        }
    }

    // ---------------- Polling + snapshot ----------------

    private suspend fun pollLoop() {
        while (true) {
            try {
                val snap = takeSnapshot()
                _torrents.value = snap
                val hasActive = snap.any {
                    it.state == TorrentSummary.State.DOWNLOADING ||
                        it.state == TorrentSummary.State.CHECKING
                }
                delay(if (hasActive) 1000L else 5000L)
            } catch (t: Throwable) {
                Log.w(TAG, "poll error", t)
                delay(2000L)
            }
        }
    }

    private fun takeSnapshot(): List<TorrentSummary> {
        if (session == null) return emptyList()
        return handles.values.mapNotNull { h ->
            try {
                val s: TorrentStatus = h.status()
                val total = s.totalWanted()
                val done = s.totalWantedDone()
                val stateEnum = s.state()
                val isPaused = statusIsPaused(s)
                val state = when {
                    isPaused && s.progress() >= 1.0f -> TorrentSummary.State.FINISHED
                    isPaused -> TorrentSummary.State.PAUSED
                    stateEnum == TorrentStatus.State.CHECKING_FILES -> TorrentSummary.State.CHECKING
                    stateEnum == TorrentStatus.State.CHECKING_RESUME_DATA -> TorrentSummary.State.CHECKING
                    stateEnum == TorrentStatus.State.SEEDING -> TorrentSummary.State.SEEDING
                    stateEnum == TorrentStatus.State.DOWNLOADING -> TorrentSummary.State.DOWNLOADING
                    stateEnum == TorrentStatus.State.FINISHED -> TorrentSummary.State.FINISHED
                    else -> TorrentSummary.State.QUEUED
                }
                val savePathStr = statusSavePath(h) ?: downloadDir.absolutePath
                TorrentSummary(
                    hash = h.infoHash().toHex(),
                    name = s.name().orEmpty().ifBlank { h.infoHash().toHex().substring(0, 8) },
                    totalBytes = total,
                    downloadedBytes = done,
                    uploadedBytes = s.totalPayloadUpload(),
                    downloadRate = s.downloadRate().toLong(),
                    uploadRate = s.uploadRate().toLong(),
                    peers = s.numPeers(),
                    seeds = s.numSeeds(),
                    progress = s.progress(),
                    state = state,
                    savePath = savePathStr,
                    addedAt = s.addedTime() * 1000L
                )
            } catch (t: Throwable) {
                Log.w(TAG, "snapshot row failed", t); null
            }
        }
    }

    // ---------------- Resume persistence ----------------

    private fun loadResumeFiles(ctx: Context, mgr: SessionManager) {
        val dir = resumeDir(ctx)
        dir.listFiles { _, n -> n.endsWith(".torrent") }?.forEach { f ->
            try {
                val ti = TorrentInfo(f)
                mgr.download(ti, downloadDir)
                Log.i(TAG, "Restored torrent ${f.name}")
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to restore ${f.name}", t)
            }
        }
    }

    private fun org.libtorrent4j.Sha1Hash.toHex(): String =
        this.toString().lowercase()
}
