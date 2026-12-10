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
import dev.strata.files.ui.theme.StrataTheme

class MainActivity : ComponentActivity() {
    /** Set by notification taps; StrataRoot consumes it. */
    private val request = mutableStateOf<LaunchRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) request.value = intent.toRequest()
        setContent {
            val settings by app.settings.settings.collectAsStateWithLifecycle(AppSettings())
            StrataTheme(mode = settings.themeMode, dynamic = settings.dynamicColor, accent = settings.accent) {
                StrataRoot(request = request.value, onRequestHandled = { request.value = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.toRequest()?.let { request.value = it }
    }

    private fun Intent.toRequest(): LaunchRequest? = when {
        getBooleanExtra(EXTRA_SHOW_TASKS, false) -> LaunchRequest.TASKS
        getBooleanExtra(EXTRA_SHOW_PLAYER, false) -> LaunchRequest.PLAYER
        else -> null
    }

    companion object {
        const val EXTRA_SHOW_TASKS = "show_tasks"
        const val EXTRA_SHOW_PLAYER = "show_player"
    }
}
