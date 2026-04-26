package com.torrentbox.personal.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Re-starts the torrent server every time the phone boots. Android requires
 * the user to unlock the phone once after a cold boot before BOOT_COMPLETED
 * is delivered — that's a kernel-level security guarantee and not something
 * we can (or should) bypass.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.i(TAG, "BootReceiver fired: $action")
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON" -> {
                TransferService.start(context.applicationContext)
            }
        }
    }

    companion object {
        private const val TAG = "TorrentBoxBoot"
    }
}
