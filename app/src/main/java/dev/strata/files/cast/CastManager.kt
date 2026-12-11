package dev.strata.files.cast

import android.content.Context
import android.net.wifi.WifiManager
import dev.strata.files.net.upnp.PositionInfo
import dev.strata.files.net.upnp.Renderer
import dev.strata.files.net.upnp.TransportState
import dev.strata.files.net.upnp.Upnp
import dev.strata.files.server.ShareNetwork
import dev.strata.files.server.http.StreamServer
import dev.strata.files.util.FileOpener
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import dev.strata.files.vfs.bestEffort

data class CastSession(
    val renderer: Renderer,
    val title: String,
    val state: TransportState = TransportState.TRANSITIONING,
    val position: PositionInfo = PositionInfo(0, 0),
    val error: String? = null,
)

/**
 * Plays files on DLNA renderers. The file is served to the TV by a [StreamServer] that publishes only that one
 * file under a random URL, bound to the Wi-Fi address only, and stopped as soon as casting stops
 * (docs/SECURITY.md). Files on servers and cloud drives are streamed through the phone.
 */
class CastManager(private val context: Context, private val vfs: Vfs, private val scope: CoroutineScope) {
    private val upnp = Upnp()

    private val _renderers = MutableStateFlow<List<Renderer>>(emptyList())
    val renderers: StateFlow<List<Renderer>> = _renderers.asStateFlow()
    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()
    private val _session = MutableStateFlow<CastSession?>(null)
    val session: StateFlow<CastSession?> = _session.asStateFlow()

    private var server: StreamServer? = null
    private var poll: Job? = null
    private var discovery: Job? = null

    /** Looks for renderers for a few seconds; results stream into [renderers]. */
    fun discover() {
        if (discovery?.isActive == true) return
        val address = ShareNetwork.find(context)?.address ?: run { _renderers.value = emptyList(); return }
        discovery = scope.launch(Dispatchers.IO) {
            _searching.value = true
            // Android drops multicast replies unless a lock is held.
            val lock = context.applicationContext.getSystemService(WifiManager::class.java)?.createMulticastLock("strata-cast")
            lock?.setReferenceCounted(false)
            bestEffort { lock?.acquire() }
            try {
                upnp.discover(address, timeoutMs = 5000) { r ->
                    _renderers.value = (_renderers.value.filterNot { it.id == r.id } + r).sortedBy { it.name.lowercase() }
                }
            } catch (_: Exception) {
                // Multicast blocked or Wi-Fi gone: keep whatever was found.
            } finally {
                bestEffort { lock?.release() }
                _searching.value = false
            }
        }
    }

    fun cast(file: VfsEntry, renderer: Renderer) {
        scope.launch(Dispatchers.IO) {
            stopInternal(tellRenderer = _session.value?.renderer?.id != renderer.id)
            val title = file.name.substringBeforeLast('.')
            _session.value = CastSession(renderer, title)
            try {
                val address = ShareNetwork.find(context)?.address ?: throw IllegalStateException("Connect to Wi-Fi to cast")
                val s = StreamServer(address, vfs, maxClients = 4)
                s.start()
                server = s
                val mime = FileOpener.mimeFor(file.name)
                upnp.setUri(renderer, s.publish(file, mime), title, mime)
                upnp.play(renderer)
                startPolling()
            } catch (e: Exception) {
                _session.value = _session.value?.copy(error = e.message ?: "Casting failed", state = TransportState.STOPPED)
                server?.stop()
                server = null
            }
        }
    }

    fun togglePause() = act { s ->
        if (s.state == TransportState.PLAYING) upnp.pause(s.renderer) else upnp.play(s.renderer)
    }

    fun seekBy(deltaMs: Long) = act { s -> upnp.seek(s.renderer, (s.position.positionMs + deltaMs).coerceAtLeast(0)) }

    fun seekTo(ms: Long) = act { s -> upnp.seek(s.renderer, ms) }

    fun stop() = scope.launch(Dispatchers.IO) { stopInternal(tellRenderer = true) }

    private fun act(block: suspend (CastSession) -> Unit) {
        val s = _session.value ?: return
        scope.launch(Dispatchers.IO) {
            runCatching { block(s) }.onFailure { e -> _session.value = _session.value?.copy(error = e.message) }
        }
    }

    private fun startPolling() {
        poll?.cancel()
        poll = scope.launch(Dispatchers.IO) {
            var idleStops = 0
            while (isActive) {
                val s = _session.value ?: break
                val state = runCatching { upnp.state(s.renderer) }.getOrDefault(TransportState.UNKNOWN)
                val pos = runCatching { upnp.position(s.renderer) }.getOrDefault(s.position)
                _session.value = _session.value?.copy(state = state, position = pos, error = null)
                // The TV finished or was switched to another source: close the file server.
                idleStops = if (state == TransportState.STOPPED || state == TransportState.NO_MEDIA) idleStops + 1 else 0
                if (idleStops >= 5) { stopInternal(tellRenderer = false); break }
                delay(1000)
            }
        }
    }

    private suspend fun stopInternal(tellRenderer: Boolean) {
        poll?.cancel()
        poll = null
        val s = _session.value
        if (tellRenderer && s != null) bestEffort { upnp.stop(s.renderer) }
        server?.stop()
        server = null
        _session.value = null
    }
}
