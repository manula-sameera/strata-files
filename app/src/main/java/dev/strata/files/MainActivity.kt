package dev.strata.files

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.data.AppSettings
import dev.strata.files.ui.StrataRoot
import dev.strata.files.ui.theme.StrataTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val showTasks = intent.getBooleanExtra(EXTRA_SHOW_TASKS, false)
        setContent {
            val settings by app.settings.settings.collectAsStateWithLifecycle(AppSettings())
            StrataTheme(mode = settings.themeMode, dynamic = settings.dynamicColor, accent = settings.accent) {
                StrataRoot(showTasksOnStart = showTasks)
            }
        }
    }

    companion object {
        const val EXTRA_SHOW_TASKS = "show_tasks"
    }
}
