package dev.strata.files.server

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.strata.files.data.PhoneIdentity
import dev.strata.files.net.transfer.FtpPairingServer
import dev.strata.files.net.transfer.SharedLogin
import dev.strata.files.vfs.bestEffort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/** Another phone asking for this phone's FTP login; the user allows it only if both show [code]. */
class FtpPairingRequest(val code: String, val peerName: String, internal val answer: CompletableDeferred<Boolean>)

/**
 * While the FTP server runs, lets phones running Strata on the same Wi-Fi find it ([SERVICE_TYPE] over NSD)
 * and get its login after this phone's user allows them (protocol: [FtpPairingServer]). Bound to the same
 * Wi-Fi address as the FTP server; one request at a time; stops with the server.
 */
class FtpPairingHost(
    private val context: Context,
    private val scope: CoroutineScope,
    private val identity: PhoneIdentity,
    private val deviceName: () -> String,
) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val _request = MutableStateFlow<FtpPairingRequest?>(null)
    val request: StateFlow<FtpPairingRequest?> = _request.asStateFlow()

    private var socket: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var job: Job? = null

    fun start(address: InetAddress, login: () -> SharedLogin?) {
        stop()
        val server = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(address, 0), 1) } }.getOrNull() ?: return
        socket = server
        register(server.localPort)
        job = scope.launch(Dispatchers.IO) {
            while (true) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                val _ = runCatching { FtpPairingServer.serve(client, deviceName(), login, ::ask) }
            }
        }
    }

    fun answer(allow: Boolean) {
        _request.value?.answer?.complete(allow)
        _request.value = null
    }

    fun stop() {
        answer(false)
        registration?.let { bestEffort { nsd.unregisterService(it) } }
        registration = null
        bestEffort { socket?.close() }
        socket = null
        job?.cancel()
        job = null
    }

    private suspend fun ask(code: String, peer: String): Boolean {
        val r = FtpPairingRequest(code, peer, CompletableDeferred())
        _request.value = r
        // An unanswered request expires, as in file transfer.
        return withTimeoutOrNull(120_000) { r.answer.await() } ?: false.also { _request.value = null }
    }

    private fun register(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = deviceName()
            serviceType = SERVICE_TYPE
            this.port = port
            setAttribute(PhoneIdentity.ATTRIBUTE, identity.id)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, errorCode: Int) {}
        }
        registration = listener
        bestEffort { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    companion object {
        const val SERVICE_TYPE = "_strataftp._tcp"
    }
}
