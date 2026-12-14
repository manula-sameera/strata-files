package dev.strata.files.ui.network

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.strata.files.app
import dev.strata.files.data.PhoneIdentity
import dev.strata.files.net.RemoteLocation
import dev.strata.files.network.LanDiscovery
import dev.strata.files.network.LanHost
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class NetworkViewModel(application: Application) : AndroidViewModel(application) {
    private val c = application.app
    val locations: StateFlow<List<RemoteLocation>> = c.locations.locations

    private val _hosts = MutableStateFlow<List<LanHost>>(emptyList())
    val hosts: StateFlow<List<LanHost>> = _hosts.asStateFlow()
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()
    private val _subnet = MutableStateFlow<String?>(null)
    /** `192.168.1.0/24`-style label of the network being scanned, or null when not on Wi-Fi. */
    val subnet: StateFlow<String?> = _subnet.asStateFlow()
    private val _scanned = MutableStateFlow(false)
    /** True once a scan has run, to tell "not scanned yet" from "found nothing". */
    val scanned: StateFlow<Boolean> = _scanned.asStateFlow()
    private var job: Job? = null

    /** mDNS + port 445 scan of the local subnet. Cancellable with [stopScan]. */
    fun scan() {
        job?.cancel()
        _hosts.value = emptyList()
        _subnet.value = c.lan.localSubnet()?.let { (a, p) -> "${a.hostAddress}/$p" }
        _scanning.value = true
        _scanned.value = true
        job = viewModelScope.launch {
            c.lan.discover().collect { host ->
                if (host === LanDiscovery.DONE) {
                    // Give mDNS answers a moment after the subnet scan, then stop listening.
                    launch { delay(4000); stopScan() }
                } else {
                    _hosts.update { list -> (list + host).sortedBy { it.name ?: it.address } }
                }
            }
        }.also { j -> j.invokeOnCompletion { _scanning.value = false } }
    }

    fun stopScan() {
        job?.cancel()
        job = null
        _scanning.value = false
    }

    fun delete(id: String) = c.locations.delete(id)

    // ---- phones running Strata's FTP server ----

    private val nsd = application.getSystemService(android.net.nsd.NsdManager::class.java)
    private var strataListener: android.net.nsd.NsdManager.DiscoveryListener? = null
    private val _strataPhones = MutableStateFlow<List<StrataPhone>>(emptyList())
    /** Phones on this Wi-Fi whose FTP server is running, found over NSD while the Network tab is open. */
    val strataPhones: StateFlow<List<StrataPhone>> = _strataPhones.asStateFlow()
    private val _pairing = MutableStateFlow<PairingState?>(null)
    val pairing: StateFlow<PairingState?> = _pairing.asStateFlow()
    private var pairJob: Job? = null

    fun startStrataDiscovery() {
        if (strataListener != null) return
        val listener = object : android.net.nsd.NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { strataListener = null }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: android.net.nsd.NsdServiceInfo) {
                _strataPhones.update { list -> list.filterNot { it.name == info.serviceName } }
            }
            override fun onServiceFound(info: android.net.nsd.NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(info, object : android.net.nsd.NsdManager.ResolveListener {
                    override fun onResolveFailed(i: android.net.nsd.NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(i: android.net.nsd.NsdServiceInfo) {
                        // This phone, told by its install id: another phone may have the same name.
                        val id = PhoneIdentity.idOf(i)
                        if (id == c.identity.id) return
                        val host = PhoneIdentity.hostOf(i) ?: return
                        val phone = StrataPhone(i.serviceName, host, i.port, id)
                        _strataPhones.update { list -> (list.filterNot { it.name == phone.name } + phone).sortedBy { it.name } }
                    }
                })
            }
        }
        strataListener = listener
        runCatching { nsd.discoverServices(dev.strata.files.server.FtpPairingHost.SERVICE_TYPE, android.net.nsd.NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { strataListener = null }
    }

    fun stopStrataDiscovery() {
        strataListener?.let { l -> val _ = runCatching { nsd.stopServiceDiscovery(l) } }
        strataListener = null
        _strataPhones.value = emptyList() // found again on the next start; stale entries may have gone
    }

    /**
     * Pairs with [phone]: both screens show the same code, its owner allows this phone, and its FTP login is
     * saved as a server here (replacing an earlier pairing with that phone). [onSaved] gets the new location.
     */
    fun pair(phone: StrataPhone, onSaved: (RemoteLocation) -> Unit) {
        pairJob?.cancel()
        _pairing.value = PairingState.Connecting(phone.name)
        pairJob = viewModelScope.launch {
            try {
                val socket = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    java.net.Socket().apply { connect(java.net.InetSocketAddress(phone.host, phone.port), 10_000) }
                }
                val login = dev.strata.files.net.transfer.FtpPairingClient.request(socket, c.transfer.deviceName) { code, name ->
                    val answer = kotlinx.coroutines.CompletableDeferred<Boolean>()
                    _pairing.value = PairingState.Code(name, code, answer)
                    answer.await().also { ok -> if (ok) _pairing.value = PairingState.Waiting(name) }
                }
                if (login == null) { _pairing.value = null; return@launch }
                // An earlier pairing with this phone (by install id; by name for a phone without one) is replaced.
                val existing = locations.value.firstOrNull { loc ->
                    loc.protocol == dev.strata.files.net.Protocol.FTP &&
                        if (phone.id != null) loc.id == c.identity.pairedLocation(phone.id) else loc.displayName == phone.name
                }
                val location = RemoteLocation(
                    id = existing?.id ?: c.locations.newId(),
                    protocol = dev.strata.files.net.Protocol.FTP,
                    displayName = phone.name,
                    host = phone.host.hostAddress ?: phone.host.hostName,
                    port = login.port,
                    username = login.username,
                )
                c.locations.save(location, dev.strata.files.net.Secret(password = login.password.toCharArray()))
                phone.id?.let { c.identity.setPairedLocation(it, location.id) }
                _pairing.value = null
                onSaved(location)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _pairing.value = PairingState.Failed(e.message ?: "Could not connect to ${phone.name}")
            }
        }
    }

    fun answerPairing(match: Boolean) {
        (_pairing.value as? PairingState.Code)?.answer?.complete(match)
    }

    fun dismissPairing() {
        pairJob?.cancel()
        pairJob = null
        _pairing.value = null
    }

    override fun onCleared() {
        stopScan()
        stopStrataDiscovery()
        dismissPairing()
    }
}

/** A phone on this Wi-Fi running Strata's FTP server; [port] is its pairing port, not the FTP port. */
/** [id] is the phone's install id from its NSD record (null for a build without one). */
data class StrataPhone(val name: String, val host: java.net.InetAddress, val port: Int, val id: String? = null)

sealed interface PairingState {
    val phoneName: String
    data class Connecting(override val phoneName: String) : PairingState
    class Code(override val phoneName: String, val code: String, internal val answer: kotlinx.coroutines.CompletableDeferred<Boolean>) : PairingState
    data class Waiting(override val phoneName: String) : PairingState
    data class Failed(val message: String) : PairingState { override val phoneName: String get() = "" }
}
