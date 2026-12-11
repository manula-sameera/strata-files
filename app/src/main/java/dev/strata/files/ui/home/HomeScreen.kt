package dev.strata.files.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.strata.files.storage.RootKind
import dev.strata.files.storage.StorageRoot
import dev.strata.files.storage.StorageRoots
import dev.strata.files.ui.components.size
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shortcuts on the Home tab that open another tab or a full screen. */
enum class HomeTool { ANALYZER, NETWORK, CLOUD, TRASH, APPS, SEND, DOWNLOADS, ALL_TOOLS }

/**
 * The Home tab. For now a plain list of storage volumes and an "All tools" entry; categories, recent files and
 * the tools grid come with the full Home design.
 */
@Composable
fun HomeScreen(
    onOpenFolder: (VfsPath) -> Unit,
    onOpenFile: (VfsEntry) -> Unit,
    onSearchCategory: (FileCategory) -> Unit,
    onTool: (HomeTool) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var roots by remember { mutableStateOf<List<StorageRoot>>(emptyList()) }
    LaunchedEffect(Unit) { roots = withContext(Dispatchers.IO) { StorageRoots.list(context) } }
    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(roots, key = { it.path.toString() }) { root ->
            Surface(
                onClick = { onOpenFolder(root.path) },
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                ListItem(
                    headlineContent = { Text(root.label) },
                    supportingContent = { Text("${context.size(root.freeBytes)} free of ${context.size(root.totalBytes)}") },
                    leadingContent = {
                        Icon(
                            when (root.kind) {
                                RootKind.INTERNAL -> Icons.Default.PhoneAndroid
                                RootKind.SD_CARD -> Icons.Default.SdCard
                                RootKind.USB -> Icons.Default.Usb
                                RootKind.OTHER -> Icons.Default.Storage
                            },
                            null,
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                )
            }
        }
        item(key = "tools") {
            Surface(onClick = { onTool(HomeTool.ALL_TOOLS) }, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                ListItem(
                    headlineContent = { Text("All tools") },
                    leadingContent = { Icon(Icons.Default.Build, null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                )
            }
        }
    }
}
