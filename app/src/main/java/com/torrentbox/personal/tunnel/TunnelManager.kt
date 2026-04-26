package com.torrentbox.personal.tunnel

import android.content.Context
import android.util.Log
import com.torrentbox.personal.data.TransferRepository
import com.torrentbox.personal.telemetry.Telemetry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * Manages the bundled `cloudflared` binary to give the phone a public
 * `https://...trycloudflare.com` URL without the user needing a Cloudflare
 * account. Uses "Quick Tunnel" mode:
 *
 *   cloudflared tunnel --url http://127.0.0.1:8080 --no-autoupdate
 *
 * cloudflared prints the public URL to its stdout/stderr early in startup;
 * we regex-match and expose it via TransferRepository.tunnelUrl.
 *
 * Quick Tunnels are ephemeral — each restart gives a new URL, but there's
 * no login, no account, no config. Perfect for MVP remote access.
 */
object TunnelManager {

    private const val TAG = "TunnelManager"

    private var scope: CoroutineScope? = null
    private var process: Process? = null
    private var stdoutJob: Job? = null
    private var stderrJob: Job? = null

    /**
     * Start cloudflared pointing at the local HTTP server on [localPort].
     * Non-blocking; the public URL appears asynchronously in the repository.
     */
    fun start(ctx: Context, localPort: Int = 8080) {
        if (process != null) return
        val binary = extractBinary(ctx)
        if (binary == null || !binary.exists()) {
            Log.e(TAG, "cloudflared binary missing")
            TransferRepository.updateTunnelState { it.copy(status = TunnelStatus.ERROR, error = "cloudflared binary missing") }
            return
        }
        TransferRepository.updateTunnelState { it.copy(status = TunnelStatus.STARTING, error = null, url = null) }
        Telemetry.log("tunnel.start", "port=$localPort")

        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val pb = ProcessBuilder(
                binary.absolutePath,
                "tunnel",
                "--url", "http://127.0.0.1:$localPort",
                "--no-autoupdate",
                "--metrics", "127.0.0.1:0"
            )
            // Put logs in app-internal dir, avoid stdout buffering blocking Java.
            pb.redirectErrorStream(false)
            pb.environment()["HOME"] = ctx.filesDir.absolutePath
            val p = pb.start()
            process = p

            stdoutJob = scope!!.launch { drainStream(p.inputStream, "stdout") }
            stderrJob = scope!!.launch { drainStream(p.errorStream, "stderr") }

            // Watchdog: when process dies, update state.
            scope!!.launch {
                try {
                    val code = p.waitFor()
                    Log.w(TAG, "cloudflared exited with code $code")
                    Telemetry.log("tunnel.exit", "code=$code")
                    TransferRepository.updateTunnelState {
                        it.copy(
                            status = if (it.status == TunnelStatus.RUNNING && code == 143) TunnelStatus.STOPPED
                                    else TunnelStatus.ERROR,
                            error = if (code != 0 && code != 143) "Exited with code $code" else null
                        )
                    }
                } catch (_: InterruptedException) { /* stop() races us */ }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start cloudflared", t)
            Telemetry.error("tunnel.start.fail", t)
            TransferRepository.updateTunnelState { it.copy(status = TunnelStatus.ERROR, error = t.message) }
        }
    }

    fun stop() {
        try {
            process?.destroy()
            // Give it 2 s then force-kill if still alive.
            Thread.sleep(500)
            process?.destroyForcibly()
        } catch (_: Throwable) {}
        stdoutJob?.cancel(); stdoutJob = null
        stderrJob?.cancel(); stderrJob = null
        scope?.cancel(); scope = null
        process = null
        TransferRepository.updateTunnelState { it.copy(status = TunnelStatus.STOPPED, url = null) }
        Telemetry.log("tunnel.stop")
    }

    /**
     * Resolves the extracted native library path. When installed via an APK,
     * Android places files from jniLibs/<abi>/ at applicationInfo.nativeLibraryDir.
     */
    private fun extractBinary(ctx: Context): File? {
        val nativeDir = ctx.applicationInfo.nativeLibraryDir ?: return null
        val f = File(nativeDir, "libcloudflared.so")
        if (!f.exists()) return null
        // Ensure executable. ApplicationInfo lib dir is already in a state
        // that can exec on most devices, but setExecutable is idempotent.
        try { f.setExecutable(true, false) } catch (_: Throwable) {}
        return f
    }

    private fun drainStream(s: java.io.InputStream, label: String) {
        try {
            BufferedReader(InputStreamReader(s)).use { br ->
                var line = br.readLine()
                while (line != null) {
                    Log.i(TAG, "[$label] $line")
                    // Quick Tunnel URLs look like: https://foo-bar-baz.trycloudflare.com
                    val match = URL_REGEX.find(line)
                    if (match != null) {
                        val url = match.value
                        Log.i(TAG, "Tunnel URL: $url")
                        Telemetry.log("tunnel.url", "host=${url.substringAfter("//").substringBefore("/")}")
                        TransferRepository.updateTunnelState {
                            it.copy(status = TunnelStatus.RUNNING, url = url, error = null)
                        }
                    }
                    line = br.readLine()
                }
            }
        } catch (_: Throwable) { /* process died */ }
    }

    private val URL_REGEX = Regex("""https://[a-z0-9-]+\.trycloudflare\.com""")
}

enum class TunnelStatus { STOPPED, STARTING, RUNNING, ERROR }

data class TunnelState(
    val status: TunnelStatus = TunnelStatus.STOPPED,
    val url: String? = null,
    val error: String? = null
)
