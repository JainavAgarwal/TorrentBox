package com.torrentbox.personal.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import com.torrentbox.personal.MainActivity
import com.torrentbox.personal.R
import com.torrentbox.personal.TorrentBoxApp
import com.torrentbox.personal.data.TransferRepository
import com.torrentbox.personal.network.NetworkUtils
import com.torrentbox.personal.server.FileTransferServer
import com.torrentbox.personal.torrent.TorrentEngine
import com.torrentbox.personal.tunnel.TunnelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class TransferService : Service() {

    private var server: FileTransferServer? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var observeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServer()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startServer()
        }
        return START_STICKY
    }

    private fun startServer() {
        if (server != null) {
            updateNotification()
            return
        }
        acquireLocks()

        val ip = NetworkUtils.getLocalIpAddress(this)
        val port = 8080

        TransferRepository.updateServerState {
            it.copy(running = false, ip = ip, port = port)
        }

        // Boot the torrent engine before the HTTP server so the /api/torrents
        // endpoints return real data immediately.
        TorrentEngine.start(applicationContext)

        val srv = FileTransferServer(applicationContext, port)
        srv.start { err ->
            TransferRepository.updateServerState { it.copy(running = false) }
        }
        server = srv
        currentServer = srv
        TransferRepository.updateServerState { it.copy(running = true) }

        // Start the Cloudflare quick tunnel so the phone is reachable from
        // anywhere on the public internet. Runs in parallel with LAN server.
        TunnelManager.start(applicationContext, port)

        startForeground(NOTIF_ID, buildNotification())

        // Observe server state to refresh the notification.
        observeJob?.cancel()
        observeJob = scope.launch {
            TransferRepository.serverState.collectLatest {
                updateNotification()
            }
        }
    }

    private fun stopServer() {
        observeJob?.cancel()
        observeJob = null
        TunnelManager.stop()
        server?.stop()
        server = null
        currentServer = null
        TorrentEngine.stop()
        releaseLocks()
        TransferRepository.updateServerState { it.copy(running = false, connectedPeers = 0) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService<android.app.NotificationManager>() ?: return
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val state = TransferRepository.serverState.value
        val title = "TorrentBox running"
        val body = state.url?.let { "Open on other device: $it" } ?: "Connect to Wi-Fi first"

        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, TransferService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, TorrentBoxApp.CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_stat_transfer)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun acquireLocks() {
        val wm = applicationContext.getSystemService<WifiManager>()
        // LOW_LATENCY is the replacement for the (deprecated on API 29+)
        // FULL_HIGH_PERF mode. It keeps the Wi-Fi radio in a high-throughput
        // state during active transfers instead of letting it power-save.
        val wifiMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm?.createWifiLock(wifiMode, "TorrentBox:wifi")
            ?.also { it.setReferenceCounted(false); it.acquire() }

        val pm = getSystemService<PowerManager>()
        wakeLock = pm?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "TorrentBox:wake"
        )?.also { it.setReferenceCounted(false); it.acquire(10 * 60 * 60 * 1000L /* 10h */) }
    }

    private fun releaseLocks() {
        try { wifiLock?.takeIf { it.isHeld }?.release() } catch (_: Throwable) {}
        try { wakeLock?.takeIf { it.isHeld }?.release() } catch (_: Throwable) {}
        wifiLock = null
        wakeLock = null
    }

    override fun onDestroy() {
        stopServer()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.torrentbox.personal.ACTION_STOP"

        /**
         * Exposed for the UI layer: the currently running server, or null if
         * it isn't started. Used so the "New PIN" button on the home screen
         * can rotate the PIN without needing a bound-service dance.
         */
        @Volatile
        var currentServer: FileTransferServer? = null
            internal set

        fun start(context: Context) {
            val intent = Intent(context, TransferService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TransferService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
