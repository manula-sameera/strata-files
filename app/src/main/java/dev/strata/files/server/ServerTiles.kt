package dev.strata.files.server

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import dev.strata.files.MainActivity
import dev.strata.files.app
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/**
 * Quick Settings tiles that start and stop the FTP server and the share link. Same rules as starting them on their
 * screens (docs/SECURITY.md): the phone must be unlocked first, each start gets a fresh password or token, and the
 * ongoing notification shows while it runs. When a server can't start (no folder chosen yet, no Wi-Fi), the tile
 * opens its screen instead, which says why.
 */
abstract class ServerTileService(private val kind: ServerKind) : TileService() {
    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        app.servers.running.onEach { render() }.launchIn(s)
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        // Never start a server from the lock screen.
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        val servers = app.servers
        if (kind in servers.running.value) {
            servers.stop(kind)
            render()
            return
        }
        try {
            servers.start(kind)
        } catch (e: Exception) {
            // VfsException explains what is missing; Android may also refuse the foreground service from here.
            Toast.makeText(this, e.message ?: "${kind.label} could not start", Toast.LENGTH_LONG).show()
            openScreen()
        }
        render()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openScreen() {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_SHOW_SERVER, kind.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(this, kind.ordinal, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun render() {
        val tile = qsTile ?: return
        val running = app.servers.running.value[kind]
        tile.state = if (running != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = kind.label
        if (Build.VERSION.SDK_INT >= 29) {
            // The address only; the FTP password stays in the app and the notification.
            tile.subtitle = running?.let { if (kind == ServerKind.FTP) it.address.removePrefix("ftp://") else "On" } ?: "Off"
        }
        tile.updateTile()
    }

    companion object {
        /** Asks the system to refresh both tiles, e.g. after a server stopped on its own. */
        fun refreshAll(context: Context) {
            for (cls in listOf(FtpTileService::class.java, ShareLinkTileService::class.java)) {
                val _ = runCatching { requestListeningState(context, ComponentName(context, cls)) }
            }
        }
    }
}

class FtpTileService : ServerTileService(ServerKind.FTP)
class ShareLinkTileService : ServerTileService(ServerKind.HTTP)

/** Keeps the tiles in step with servers started or stopped elsewhere. Returns the collecting job. */
fun ServerManager.keepTilesInStep(context: Context, scope: CoroutineScope): Job =
    running.onEach { ServerTileService.refreshAll(context) }.launchIn(scope)
