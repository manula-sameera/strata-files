package dev.strata.files.ui.network

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.strata.files.app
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

    override fun onCleared() = stopScan()
}
