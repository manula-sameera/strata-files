package dev.strata.files.ui.drawer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Security
import dev.strata.files.root.RootFileSystem
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.ui.network.icon
import dev.strata.files.ui.network.typeLabel
import dev.strata.files.util.PathNames
import androidx.compose.material.icons.filled.Add
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.storage.RootKind
import dev.strata.files.storage.StorageRoots
import dev.strata.files.ui.components.size
import dev.strata.files.vfs.VfsPath

@Composable
fun StrataDrawer(
    current: VfsPath,
    bookmarks: List<String>,
    rootEnabled: Boolean,
    onOpen: (VfsPath) -> Unit,
    onTrash: () -> Unit,
    onSettings: () -> Unit,
    onNetwork: () -> Unit,
) {
    val context = LocalContext.current
    val roots = remember { StorageRoots.list(context) }
    val locations by context.app.locations.locations.collectAsStateWithLifecycle()
    ModalDrawerSheet {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp))
            Section("Storage")
            roots.forEach { r ->
                NavigationDrawerItem(
                    icon = {
                        Icon(
                            when (r.kind) {
                                RootKind.SD_CARD -> Icons.Default.SdCard
                                RootKind.USB -> Icons.Default.Usb
                                else -> Icons.Default.PhoneAndroid
                            },
                            null,
                        )
                    },
                    label = {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(r.label)
                            if (r.totalBytes > 0) {
                                LinearProgressIndicator(
                                    progress = { 1f - r.freeBytes.toFloat() / r.totalBytes },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    "${context.size(r.freeBytes)} free of ${context.size(r.totalBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    selected = current == r.path,
                    onClick = { onOpen(r.path) },
                )
            }
            if (rootEnabled) {
                NavigationDrawerItem(
                    icon = { Icon(Icons.Default.Security, null) },
                    label = { Text("Root  /") },
                    selected = current == RootFileSystem.ROOT,
                    onClick = { onOpen(RootFileSystem.ROOT) },
                )
            }
            Section("Folders")
            StorageRoots.standardFolders().forEach { (label, path) ->
                NavigationDrawerItem(icon = { Icon(Icons.Default.Folder, null) }, label = { Text(label) }, selected = current == path, onClick = { onOpen(path) })
            }
            Section("Network")
            locations.forEach { loc ->
                NavigationDrawerItem(
                    icon = { Icon(loc.protocol.icon(), null) },
                    label = { Text(loc.displayName.ifBlank { loc.host }) },
                    badge = { Text(loc.typeLabel(), style = MaterialTheme.typography.labelSmall) },
                    selected = current.scheme == loc.protocol.scheme && current.authority == loc.id,
                    onClick = { onOpen(loc.root) },
                )
            }
            NavigationDrawerItem(
                icon = { Icon(Icons.Default.Add, null) },
                label = { Text(if (locations.isEmpty()) "Add a network location" else "Manage servers") },
                selected = false,
                onClick = onNetwork,
            )
            if (bookmarks.isNotEmpty()) {
                Section("Bookmarks")
                bookmarks.forEach { uri ->
                    val p = runCatching { VfsPath.parse(uri) }.getOrNull() ?: return@forEach
                    NavigationDrawerItem(icon = { Icon(Icons.Default.Bookmark, null) }, label = { Text(PathNames.name(p)) }, selected = current == p, onClick = { onOpen(p) })
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            NavigationDrawerItem(icon = { Icon(Icons.Default.DeleteOutline, null) }, label = { Text(stringResource(R.string.recycle_bin)) }, selected = false, onClick = onTrash)
            NavigationDrawerItem(icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") }, selected = false, onClick = onSettings)
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}
