package dev.strata.files.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** Finds hosts with an open TCP port (445 for SMB) on the local subnet. Cancel the coroutine to stop. */
object LanScanner {
    /** Usable host addresses of [address]/[prefixLength], nearest first, at most [max] (a /22 at most by default). */
    fun hosts(address: Inet4Address, prefixLength: Int, max: Int = 1024): List<Inet4Address> {
        val prefix = prefixLength.coerceIn(0, 32)
        if (prefix >= 31) return emptyList()
        val ip = address.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        val mask = (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        val network = ip and mask
        val broadcast = network or (mask.inv() and 0xFFFFFFFFL)
        // Scan outwards from our own address so a large subnet still covers the nearby hosts.
        val out = ArrayList<Inet4Address>()
        var d = 1L
        while (out.size < max && (ip - d > network || ip + d < broadcast)) {
            for (candidate in longArrayOf(ip + d, ip - d)) {
                if (candidate in (network + 1) until broadcast && out.size < max) out += toAddress(candidate)
            }
            d++
        }
        return out
    }

    private fun toAddress(v: Long): Inet4Address = InetAddress.getByAddress(
        byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()),
    ) as Inet4Address

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun scan(
        hosts: List<InetAddress>,
        port: Int,
        timeoutMs: Int = 400,
        parallelism: Int = 48,
        onFound: suspend (InetAddress) -> Unit,
    ) = coroutineScope {
        val io = Dispatchers.IO.limitedParallelism(parallelism)
        val gate = Semaphore(parallelism)
        for (host in hosts) {
            ensureActive()
            gate.withPermit { }
            launch(io) {
                gate.withPermit {
                    if (isOpen(host, port, timeoutMs)) onFound(host)
                }
            }
        }
    }

    fun isOpen(host: InetAddress, port: Int, timeoutMs: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
        true
    } catch (_: Exception) {
        false
    }
}
