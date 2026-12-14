package dev.strata.files

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.data.AppSettings
import dev.strata.files.ui.LaunchRequest
import dev.strata.files.ui.StrataRoot
import dev.strata.files.ui.lock.AppLockGate
import dev.strata.files.ui.components.LocalLabels
import androidx.compose.runtime.CompositionLocalProvider
import dev.strata.files.ui.theme.StrataTheme
import dev.strata.files.vfs.VfsPath
import android.os.Environment
import dev.strata.files.storage.StorageAccess
import dev.strata.files.util.Shortcuts
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** Set by notification taps; StrataRoot consumes it. */
    private val request = mutableStateOf<LaunchRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            request.value = intent.toRequest()
            publishSaveTargets()
        }
        setContent {
            val settings by app.settings.settings.collectAsStateWithLifecycle(AppSettings())
            StrataTheme(mode = settings.themeMode, dynamic = settings.dynamicColor, accent = settings.accent) {
                val labels by app.labels.marks.collectAsStateWithLifecycle()
                CompositionLocalProvider(LocalLabels provides labels) {
                    AppLockGate {
                        StrataRoot(request = request.value, onRequestHandled = { request.value = null })
                    }
                }
            }
        }
    }

    /** Keeps "Save to" share targets in the share sheet: the recent save folders, or Download before the first save. */
    private fun publishSaveTargets() {
        val c = app
        c.appScope.launch {
            val saved = c.settings.settings.first().saveFolders.mapNotNull { runCatching { VfsPath.parse(it) }.getOrNull() }
            val folders = saved.ifEmpty {
                listOf(VfsPath.local(StorageAccess.primaryStoragePath()).child(Environment.DIRECTORY_DOWNLOADS))
            }
            Shortcuts.publishSaveTargets(applicationContext, folders)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.toRequest()?.let { request.value = it }
    }

    private fun Intent.toRequest(): LaunchRequest? = when {
        getBooleanExtra(EXTRA_SHOW_TASKS, false) -> LaunchRequest.Tasks
        getBooleanExtra(EXTRA_SHOW_PLAYER, false) -> LaunchRequest.Player
        getStringExtra(EXTRA_SHOW_SERVER) != null ->
            runCatching { LaunchRequest.Server(dev.strata.files.server.ServerKind.valueOf(getStringExtra(EXTRA_SHOW_SERVER)!!)) }.getOrNull()
        action == ACTION_OPEN_FOLDER -> getStringExtra(EXTRA_PATH)?.let { runCatching { LaunchRequest.OpenFolder(VfsPath.parse(it)) }.getOrNull() }
        action == Intent.ACTION_VIEW && data != null -> LaunchRequest.ViewUri(data!!, type)
        else -> null
    }

    companion object {
        const val EXTRA_SHOW_TASKS = "show_tasks"
        const val EXTRA_SHOW_PLAYER = "show_player"
        /** A [dev.strata.files.server.ServerKind] name: opens that server's screen. */
        const val EXTRA_SHOW_SERVER = "show_server"
        const val ACTION_OPEN_FOLDER = "dev.strata.files.OPEN_FOLDER"
        const val EXTRA_PATH = "path"
    }
}
