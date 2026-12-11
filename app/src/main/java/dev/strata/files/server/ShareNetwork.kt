package dev.strata.files.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

/** Where a server may listen: a private IPv4 address on Wi-Fi or on this phone's hotspot. */
data class ShareAddress(val address: Inet4Address, val interfaceName: String?, val network: Network?, val label: String)

object ShareNetwork {
    private val hotspotPrefixes = listOf("ap", "swlan", "softap", "wlan", "wifi")

    /**
     * The Wi-Fi address, or else the hotspot's. Never a mobile-data interface, never a public address:
     * the servers must only be reachable from the local network (docs/SECURITY.md).
     */
    fun find(context: Context): ShareAddress? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks.toList()
        val cellular = networks.filter { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true }
            .mapNotNull { cm.getLinkProperties(it)?.interfaceName }.toSet()

        for (n in networks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) continue
            val link = cm.getLinkProperties(n) ?: continue
            if (link.interfaceName in cellular) continue
            val v4 = link.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress } ?: continue
            return ShareAddress(v4, link.interfaceName, n, "Wi-Fi")
        }

        // Hotspot (tethering) interfaces have no Network object: look at the interfaces directly.
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        for (nif in interfaces) {
            val name = nif.name ?: continue
            if (!runCatching { nif.isUp && !nif.isLoopback }.getOrDefault(false)) continue
            if (name in cellular || hotspotPrefixes.none { name.startsWith(it) }) continue
            val v4 = nif.inetAddresses.toList().filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress } ?: continue
            return ShareAddress(v4, name, null, "Hotspot")
        }
        return null
    }

    /** True while [address] is still assigned to an interface that is up. */
    fun stillPresent(address: Inet4Address): Boolean = runCatching {
        NetworkInterface.getByInetAddress(address)?.isUp == true
    }.getOrDefault(false)
}
