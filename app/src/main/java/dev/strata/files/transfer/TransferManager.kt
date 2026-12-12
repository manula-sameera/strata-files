package dev.strata.files.transfer

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import dev.strata.files.data.PhoneIdentity
import dev.strata.files.net.transfer.Offer
import dev.strata.files.net.transfer.TransferReceiver
import dev.strata.files.net.transfer.TransferSender
import dev.strata.files.server.ShareNetwork
import dev.strata.files.tasks.TaskKind
import dev.strata.files.tasks.TaskManager
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import dev.strata.files.vfs.bestEffort

data class Peer(val name: String, val host: InetAddress, val port: Int)

/** A pairing code waiting for the user. [offer] is null on the sending side. */
class PairingPrompt(val code: String, val peerName: String, val offer: Offer?, internal val answer: CompletableDeferred<Boolean>)

/**
 * Wi-Fi transfer between two phones running Strata Files.
 *
 * Receiving is off until the user opens "Receive"; it advertises over NSD on the Wi-Fi address only, accepts one
 * sender at a time, asks the user to compare the pairing code, and stops after 5 minutes without a sender.
 */
class TransferManager(
    private val context: Context,
    private val vfs: Vfs,
    private val tasks: TaskManager,
    private val scope: CoroutineScope,
    private val identity: PhoneIdentity,
) {
    private val nsd = context.getSystemService(NsdManager::class.java)

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()
    private val _prompt = MutableStateFlow<PairingPrompt?>(null)
    val prompt: StateFlow<PairingPrompt?> = _prompt.asStateFlow()
    private val _receiving = MutableStateFlow(false)
    val receiving: StateFlow<Boolean> = _receiving.asStateFlow()
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var serverSocket: ServerSocket? = null
    private var receiveJob: Job? = null

    val deviceName: String
        get() = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL

    fun answer(accept: Boolean) {
        _prompt.value?.answer?.complete(accept)
        _prompt.value = null
    }

    private suspend fun ask(code: String, peer: String, offer: Offer?): Boolean {
        val p = PairingPrompt(code, peer, offer, CompletableDeferred())
        _prompt.value = p
        // Unanswered prompts expire so a forgotten screen doesn't hold the connection open.
        return withTimeoutOrNull(120_000) { p.answer.await() } ?: false.also { _prompt.value = null }
    }

    // ---- sending ----

    fun startDiscovery() {
        if (discoveryListener != null) return
        _peers.value = emptyList()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { discoveryListener = null }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {
                _peers.value = _peers.value.filterNot { it.name == info.serviceName }
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(i: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(i: NsdServiceInfo) {
                        // Ourselves: told by the install id, since another phone may have the same name.
                        if (PhoneIdentity.idOf(i) == identity.id) return
                        val host = PhoneIdentity.hostOf(i) ?: return
                        val peer = Peer(i.serviceName, host, i.port)
                        _peers.value = (_peers.value.filterNot { it.name == peer.name } + peer).sortedBy { it.name }
                    }
                })
            }
        }
        discoveryListener = listener
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { discoveryListener = null }
    }

    fun stopDiscovery() {
        discoveryListener?.let { bestEffort { nsd.stopServiceDiscovery(it) } }
        discoveryListener = null
    }

    fun send(peer: Peer, items: List<VfsPath>) {
        val n = items.size
        tasks.start(TaskKind.COPY, "Sending $n item${if (n == 1) "" else "s"} to ${peer.name}") { ctx ->
            _status.value = "Connecting to ${peer.name}…"
            val socket = Socket().apply { connect(InetSocketAddress(peer.host, peer.port), 10_000) }
            val lock = wifiLock()
            try {
                val sent = TransferSender(vfs).send(socket, deviceName, items, { code, name -> ask(code, name, null) }) { done, total ->
                    ctx.progress(OperationProgress("", 0, n, done, total))
                }
                _status.value = "Sent $sent file${if (sent == 1) "" else "s"} to ${peer.name}"
                OperationResult(sent, 0, emptyList())
            } catch (e: Exception) {
                _status.value = e.message ?: "Sending failed"
                throw e
            } finally {
                lock?.let { bestEffort { it.release() } }
            }
        }
    }

    // ---- receiving ----

    /** Starts listening and advertising. Files go to [targetDir]. */
    fun startReceiving(targetDir: VfsPath) {
        if (_receiving.value) return
        val address = ShareNetwork.find(context)?.address ?: run { _status.value = "Connect to Wi-Fi to receive"; return }
        val server = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(address, 0), 1) }
        serverSocket = server
        _receiving.value = true
        _status.value = null
        register(server.localPort)
        receiveJob = scope.launch(Dispatchers.IO) {
            val idleLimit = scope.launch { delay(5 * 60_000); stopReceiving("Stopped after 5 minutes without a sender") }
            try {
                while (_receiving.value) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    idleLimit.cancel()
                    receiveOne(socket, targetDir).await() // one sender at a time
                }
            } finally {
                idleLimit.cancel()
            }
        }
    }

    private fun receiveOne(socket: Socket, targetDir: VfsPath): CompletableDeferred<Unit> {
        val done = CompletableDeferred<Unit>()
        tasks.start(TaskKind.COPY, "Receiving files") { ctx ->
            val lock = wifiLock()
            try {
                val saved = TransferReceiver(vfs).receive(socket, deviceName, targetDir, { code, offer -> ask(code, offer.senderName, offer) }) { d, t ->
                    ctx.progress(OperationProgress("", 0, 1, d, t))
                }
                _status.value = if (saved.isEmpty()) "Declined" else "Received ${saved.size} file${if (saved.size == 1) "" else "s"} into ${targetDir.name}"
                OperationResult(saved.size, 0, emptyList())
            } catch (e: Exception) {
                _status.value = e.message ?: "Receiving failed"
                throw e
            } finally {
                lock?.let { bestEffort { it.release() } }
                done.complete(Unit)
            }
        }
        return done
    }

    fun stopReceiving(reason: String? = null) {
        _receiving.value = false
        registration?.let { bestEffort { nsd.unregisterService(it) } }
        registration = null
        bestEffort { serverSocket?.close() }
        serverSocket = null
        receiveJob?.cancel()
        receiveJob = null
        if (reason != null) _status.value = reason
    }

    private fun register(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = deviceName
            serviceType = SERVICE_TYPE
            this.port = port
            setAttribute(PhoneIdentity.ATTRIBUTE, identity.id)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, errorCode: Int) { _status.value = "Could not announce this phone on Wi-Fi" }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, errorCode: Int) {}
        }
        registration = listener
        bestEffort { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    /**
     * Keeps the Wi-Fi radio awake and out of power save while files move, so the link isn't throttled or dropped
     * when the screen goes off. HIGH_PERF on every version: LOW_LATENCY only acts while the app is in the
     * foreground with the screen on, which a long transfer often isn't. HIGH_PERF is deprecated from API 34
     * (where the system manages Wi-Fi power itself) but still honoured.
     */
    private fun wifiLock(): android.net.wifi.WifiManager.WifiLock? = runCatching {
        val wifi = context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
        @Suppress("DEPRECATION")
        wifi.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "strata:transfer").apply { setReferenceCounted(false); acquire() }
    }.getOrNull()

    companion object {
        const val SERVICE_TYPE = "_stratafiles._tcp"
    }
}
