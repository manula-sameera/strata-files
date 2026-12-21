package dev.strata.files.ui.recent

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.data.AppSettings
import dev.strata.files.recent.RecentFiles
import dev.strata.files.ui.components.SimpleEntryRow
import dev.strata.files.ui.components.entryMeta
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Recently modified files from MediaStore, plus folders the user opened recently. Each file can show its folder. */
@Composable
fun RecentScreen(onOpenFolder: (VfsPath) -> Unit, onOpenFile: (VfsEntry) -> Unit, onRevealFile: (VfsPath) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val settings by context.app.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var files by remember { mutableStateOf<List<VfsEntry>?>(null) }
    LaunchedEffect(Unit) { files = withContext(Dispatchers.IO) { runCatching { RecentFiles.load(context, 150) }.getOrDefault(emptyList()) } }

    Column(modifier.fillMaxSize()) {
        Text("Recent", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 12.dp))
        if (settings.recentFolders.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                settings.recentFolders.mapNotNull { runCatching { VfsPath.parse(it) }.getOrNull() }.forEach { p ->
                    AssistChip(onClick = { onOpenFolder(p) }, label = { Text(p.name) }, leadingIcon = { Icon(Icons.Default.Folder, null) })
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            val list = files
            when {
                list == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                list.isEmpty() -> Text("No recent files", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(list, key = { it.path.toString() }) { e ->
                        SimpleEntryRow(e, "${context.entryMeta(e)} · ${e.path.parent?.name.orEmpty()}", onClick = { onOpenFile(e) }) {
                            IconButton(onClick = { onRevealFile(e.path) }) {
                                Icon(Icons.Default.FolderOpen, stringResource(R.string.open_file_location), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
