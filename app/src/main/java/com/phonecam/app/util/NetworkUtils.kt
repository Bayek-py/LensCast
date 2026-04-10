package com.phonecam.app.util

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    fun getWifiIpAddress(context: Context): String? {
        // ConnectivityManager — works on API 26+ without location permission
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork
            if (network != null) {
                val linkProps = cm.getLinkProperties(network)
                val ipv4 = linkProps?.linkAddresses
                    ?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
                    ?.address?.hostAddress
                if (ipv4 != null) return ipv4
            }
        } catch (_: Exception) {}

        // Fallback: scan network interfaces
        try {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.name.startsWith("wlan") && !iface.name.startsWith("eth")) continue
                for (addr in iface.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {}

        return null
    }
}
