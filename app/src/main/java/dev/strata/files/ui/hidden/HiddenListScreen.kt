package dev.strata.files.ui.hidden

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.data.AppSettings
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.launch

/** Items hidden from listings with "Hide"; unhide them or open the folder that holds them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HiddenListScreen(onBack: () -> Unit, onOpenFolder: (VfsPath) -> Unit) {
    val context = LocalContext.current
    val repo = context.app.settings
    val s by repo.settings.collectAsStateWithLifecycle(AppSettings())
    val scope = rememberCoroutineScope()
    fun unhide(keys: Collection<String>) = scope.launch { repo.update { it.copy(hiddenPaths = it.hiddenPaths - keys.toSet()) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Hidden") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (s.hiddenPaths.isNotEmpty()) TextButton(onClick = { unhide(s.hiddenPaths) }) { Text("Unhide all") } },
            )
        },
    ) { padding ->
        if (s.hiddenPaths.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Nothing is hidden. Select files or folders, then More › Hide to keep them out of folder listings.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            items(s.hiddenPaths, key = { it }) { key ->
                val p = runCatching { VfsPath.parse(key) }.getOrNull()
                ListItem(
                    headlineContent = { Text(p?.name ?: key, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
                    supportingContent = {
                        Text(p?.parent?.let { PathNames.lineage(it).joinToString(" › ") { x -> PathNames.name(x) } } ?: "", maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    },
                    leadingContent = {
                        IconButton(onClick = { p?.parent?.let(onOpenFolder) }, enabled = p?.parent != null) { Icon(Icons.Default.Folder, "Open containing folder") }
                    },
                    trailingContent = { IconButton(onClick = { unhide(listOf(key)) }) { Icon(Icons.Default.Visibility, "Unhide") } },
                )
            }
        }
    }
}
