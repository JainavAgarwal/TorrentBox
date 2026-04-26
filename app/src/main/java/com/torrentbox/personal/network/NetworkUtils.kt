package com.torrentbox.personal.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import androidx.core.content.getSystemService
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    /**
     * Returns the device's current local IPv4 address suitable for same-network connections.
     * Priority: Wi-Fi → tethering/hotspot → any non-loopback IPv4.
     */
    fun getLocalIpAddress(context: Context): String? {
        // First try Wi-Fi
        wifiIp(context)?.let { return it }
        // Fallback: scan network interfaces
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return null
            // Prefer hotspot / wlan interfaces first
            val preferred = interfaces.filter { !it.isLoopback && it.isUp }
                .sortedByDescending { iface ->
                    val n = iface.name.lowercase()
                    when {
                        n.startsWith("wlan") -> 3
                        n.startsWith("ap") -> 2
                        n.startsWith("rmnet") -> 0
                        else -> 1
                    }
                }
            for (iface in preferred) {
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    private fun wifiIp(context: Context): String? {
        return try {
            val cm = context.getSystemService<ConnectivityManager>() ?: return null
            val nets: Array<Network> = cm.allNetworks
            for (net in nets) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
                val linkProps = cm.getLinkProperties(net) ?: continue
                val addr: LinkAddress? = linkProps.linkAddresses
                    .firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
                if (addr != null) return addr.address.hostAddress
            }
            // Fallback to legacy WifiManager (may return 0.0.0.0 on hotspot)
            val wm = context.applicationContext.getSystemService<WifiManager>() ?: return null
            @Suppress("DEPRECATION")
            val ip = wm.connectionInfo?.ipAddress ?: return null
            if (ip == 0) return null
            String.format(
                "%d.%d.%d.%d",
                ip and 0xff, ip shr 8 and 0xff, ip shr 16 and 0xff, ip shr 24 and 0xff
            )
        } catch (e: Exception) {
            null
        }
    }

    fun isWifiConnected(context: Context): Boolean {
        val cm = context.getSystemService<ConnectivityManager>() ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}
