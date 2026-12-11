package dev.strata.files.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import dev.strata.files.net.LanScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import dev.strata.files.vfs.bestEffort

/** An SMB server seen on the local network. */
data class LanHost(val address: String, val name: String?, val source: String)

/**
 * Finds SMB servers on the Wi-Fi network: mDNS (`_smb._tcp`, NAS boxes and Macs announce it) plus a
 * scan of the local subnet for port 445. Collect [discover] in a coroutine and cancel it to stop.
 */
class LanDiscovery(private val context: Context) {

    /** The Wi-Fi (or Ethernet) IPv4 address and prefix length, or null when not on a local network. */
    fun localSubnet(): Pair<Inet4Address, Int>? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks
        for (n in networks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
            val link = cm.getLinkProperties(n) ?: continue
            link.linkAddresses.firstOrNull { it.address is Inet4Address }?.let { return it.address as Inet4Address to it.prefixLength }
        }
        return null
    }

    fun discover(): Flow<LanHost> = callbackFlow {
        val seen = mutableSetOf<String>()
        fun emit(host: LanHost) {
            synchronized(seen) { if (!seen.add(host.address)) return }
            trySend(host)
        }

        // mDNS needs a multicast lock on many devices.
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val multicast = wifi?.createMulticastLock("strata-discovery")?.apply { setReferenceCounted(false); acquire() }
        val nsd = context.getSystemService(NsdManager::class.java)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                resolve(nsd, serviceInfo) { address -> emit(LanHost(address, serviceInfo.serviceName, "mDNS")) }
            }
        }
        bestEffort { nsd?.discoverServices("_smb._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }

        val scan = launch(Dispatchers.IO) {
            val (address, prefix) = localSubnet() ?: return@launch
            LanScanner.scan(LanScanner.hosts(address, prefix), 445) { host ->
                val name = withTimeoutOrNull(1500) { reverseName(host) }
                emit(LanHost(host.hostAddress ?: return@scan, name, "Port 445"))
            }
        }
        scan.invokeOnCompletion { if (it == null) trySend(DONE) }

        awaitClose {
            bestEffort { nsd?.stopServiceDiscovery(listener) }
            multicast?.release()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolve(nsd: NsdManager?, info: NsdServiceInfo, onResolved: (String) -> Unit) {
        nsd ?: return
        bestEffort {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val host = if (Build.VERSION.SDK_INT >= 34) serviceInfo.hostAddresses.firstOrNull() else serviceInfo.host
                    host?.hostAddress?.let(onResolved)
                }
            })
        }
    }

    private suspend fun reverseName(host: InetAddress): String? = withContext(Dispatchers.IO) {
        coroutineScope {
            host.canonicalHostName.takeIf { it != host.hostAddress }
        }
    }

    companion object {
        /** Sent once the subnet scan has finished (mDNS keeps listening until cancelled). */
        val DONE = LanHost("", null, "done")
    }
}
