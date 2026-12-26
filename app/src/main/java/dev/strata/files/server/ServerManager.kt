package dev.strata.files.server

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import dev.strata.files.server.ftp.DeviceFtpServer
import dev.strata.files.server.ftp.FtpServerConfig
import dev.strata.files.server.http.HttpShareServer
import dev.strata.files.vfs.VfsException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import dev.strata.files.vfs.bestEffort

enum class ServerKind(val label: String) { FTP("FTP server"), HTTP("Share link") }

/** User choices for a server; remembered between sessions. No secrets here. */
data class ServerPrefs(val root: String?, val writable: Boolean, val idleMinutes: Int)

/** A server that is running now, as the screens and the notification show it. */
data class RunningServer(
    val kind: ServerKind,
    /** `ftp://192.168.1.24:40917` or the full share link with its token. */
    val address: String,
    val networkLabel: String,
    val user: String?,
    /** FTP password or, for the share link, null (the token is part of [address]). */
    val password: String?,
    val rootName: String,
    val writable: Boolean,
    val startedAt: Long,
    val clients: List<String> = emptyList(),
    val busy: Int = 0,
)

/**
 * Starts and stops the FTP server and the HTTP share, following docs/SECURITY.md: off until the user
 * starts one, a fresh password/token and port each session, bound to the Wi-Fi or hotspot address only,
 * one chosen folder, read-only unless enabled, an ongoing notification ([ServerService]), and automatic
 * stop when that network goes away or nobody has used the server for the idle timeout.
 */
class ServerManager(private val context: Context, private val scope: CoroutineScope, identity: dev.strata.files.data.PhoneIdentity) {
    /** Lets phones running Strata on this Wi-Fi get the FTP login after the user allows them. */
    val pairing = FtpPairingHost(context, scope, identity) {
        runCatching { android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL
    }
    private val prefs = context.getSharedPreferences("servers", Context.MODE_PRIVATE)

    private val _running = MutableStateFlow<Map<ServerKind, RunningServer>>(emptyMap())
    val running: StateFlow<Map<ServerKind, RunningServer>> = _running.asStateFlow()
    private val _stopReason = MutableStateFlow<Map<ServerKind, String>>(emptyMap())
    /** Why a server last stopped on its own (network change, idle), shown on its screen. */
    val stopReason: StateFlow<Map<ServerKind, String>> = _stopReason.asStateFlow()

    private var ftp: DeviceFtpServer? = null
    private var http: HttpShareServer? = null
    private var bound: ShareAddress? = null
    private var idleMillis = mutableMapOf<ServerKind, Long>()
    private var monitor: Job? = null
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun prefs(kind: ServerKind) = ServerPrefs(
        root = prefs.getString("${kind.name}_root", null),
        writable = kind == ServerKind.FTP && prefs.getBoolean("${kind.name}_writable", false),
        idleMinutes = prefs.getInt("${kind.name}_idle", 10),
    )

    fun savePrefs(kind: ServerKind, p: ServerPrefs) = prefs.edit {
        putString("${kind.name}_root", p.root)
        putBoolean("${kind.name}_writable", p.writable)
        putInt("${kind.name}_idle", p.idleMinutes)
    }

    /** Starts [kind] with its saved prefs. Throws [VfsException] with a message for the user. */
    @Synchronized
    fun start(kind: ServerKind) {
        if (kind in _running.value) return
        val p = prefs(kind)
        val root = p.root?.let(::File)?.takeIf { it.isDirectory } ?: throw VfsException("Choose a folder to share first")
        // Older versions let the picker choose folders the app can't read, such as /.
        if (root.list() == null) throw VfsException("No permission to read the shared folder. Choose another one.")
        val net = bound?.takeIf { ShareNetwork.stillPresent(it.address) } ?: ShareNetwork.find(context)
            ?: throw VfsException("Connect to Wi-Fi or turn on the hotspot first. The server never runs on mobile data.")
        val info = when (kind) {
            ServerKind.FTP -> {
                val password = DeviceFtpServer.newPassword()
                val server = DeviceFtpServer(FtpServerConfig(net.address, root, password, writable = p.writable))
                try {
                    server.start()
                } catch (e: Exception) {
                    throw VfsException("The FTP server could not start: ${e.message}", e)
                }
                ftp = server
                pairing.start(net.address) {
                    _running.value[ServerKind.FTP]?.let { r ->
                        dev.strata.files.net.transfer.SharedLogin(server.port, r.user.orEmpty(), r.password.orEmpty(), r.rootName, r.writable)
                    }
                }
                RunningServer(kind, "ftp://${net.address.hostAddress}:${server.port}", net.label, "strata", password, root.name, p.writable, System.currentTimeMillis())
            }
            ServerKind.HTTP -> {
                val server = HttpShareServer(net.address, root)
                try {
                    server.start()
                } catch (e: Exception) {
                    throw VfsException("The share link could not start: ${e.message}", e)
                }
                http = server
                RunningServer(kind, server.url, net.label, null, null, root.name, false, System.currentTimeMillis())
            }
        }
        bound = net
        idleMillis[kind] = p.idleMinutes * 60_000L
        _stopReason.update { it - kind }
        _running.update { it + (kind to info) }
        ContextCompat.startForegroundService(context, Intent(context, ServerService::class.java))
        watch()
    }

    /** Stops and starts again: a new password or token and a new port. */
    fun restart(kind: ServerKind) {
        stop(kind)
        start(kind)
    }

    @Synchronized
    fun stop(kind: ServerKind, reason: String? = null) {
        when (kind) {
            ServerKind.FTP -> { pairing.stop(); ftp?.stop(); ftp = null }
            ServerKind.HTTP -> { http?.stop(); http = null }
        }
        _running.update { it - kind }
        if (reason != null) _stopReason.update { it + (kind to reason) }
        if (_running.value.isEmpty()) unwatch()
    }

    fun stopAll(reason: String? = null) = ServerKind.entries.forEach { if (it in _running.value) stop(it, reason) }

    /** Polls activity and the network while anything runs; also listens for Wi-Fi changes. */
    private fun watch() {
        if (monitor?.isActive == true) return
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (network == bound?.network) stopAll("Stopped because the Wi-Fi network changed")
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val b = bound ?: return
                if (network == b.network && linkProperties.linkAddresses.none { it.address == b.address }) {
                    stopAll("Stopped because the Wi-Fi address changed")
                }
            }
        }
        bestEffort {
            cm?.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
            callback = cb
        }
        monitor = scope.launch(Dispatchers.IO) {
            while (isActive && _running.value.isNotEmpty()) {
                delay(5_000)
                tick()
            }
        }
    }

    private fun unwatch() {
        callback?.let { cb -> bestEffort { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        callback = null
        monitor?.cancel()
        monitor = null
        bound = null
    }

    private fun tick() {
        val b = bound
        if (b != null && !ShareNetwork.stillPresent(b.address)) {
            stopAll(if (b.network == null) "Stopped because the hotspot was turned off" else "Stopped because the Wi-Fi network changed")
            return
        }
        val now = System.currentTimeMillis()
        ftp?.let { s ->
            _running.update { m -> m[ServerKind.FTP]?.let { m + (ServerKind.FTP to it.copy(clients = s.clients)) } ?: m }
            val limit = idleMillis[ServerKind.FTP] ?: 0
            if (limit > 0 && s.connectedClients == 0 && now - s.lastActivityMillis > limit) stop(ServerKind.FTP, "Stopped after ${limit / 60_000} minutes without use")
        }
        http?.let { s ->
            _running.update { m -> m[ServerKind.HTTP]?.let { m + (ServerKind.HTTP to it.copy(busy = s.activeRequests)) } ?: m }
            val limit = idleMillis[ServerKind.HTTP] ?: 0
            if (limit > 0 && s.activeRequests == 0 && now - s.lastActivityMillis > limit) stop(ServerKind.HTTP, "Stopped after ${limit / 60_000} minutes without use")
        }
    }
}
