package dev.strata.files.ui.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.History
import dev.strata.files.util.PathNames
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.strata.files.app
import dev.strata.files.data.AppSettings
import dev.strata.files.storage.StorageAccess
import dev.strata.files.storage.StorageRoots
import dev.strata.files.data.FolderView
import dev.strata.files.ui.components.EntryGridCell
import dev.strata.files.ui.components.EntryRow
import dev.strata.files.ui.components.ViewDialog
import dev.strata.files.ui.components.ViewModeGlyph
import dev.strata.files.ui.components.gridCellWidth
import dev.strata.files.ui.components.rememberFolderBadge
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.sortedBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface BrowseMode {
    /** Pick files. [mimeFilter] like "image/" limits which files are shown. */
    data class Files(val multiple: Boolean, val mimeFilter: (String) -> Boolean) : BrowseMode
    data object Folder : BrowseMode
}

/** Lightweight browser used by the picker and "Save to" screens. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FolderBrowser(
    title: String,
    mode: BrowseMode,
    confirmLabel: String,
    start: VfsPath = VfsPath.local(StorageAccess.primaryStoragePath()),
    /** Folders offered as chips next to the storage volumes, such as the recent "Save to" folders. */
    quickFolders: List<VfsPath> = emptyList(),
    onCancel: () -> Unit,
    onConfirm: (folder: VfsPath, files: List<VfsEntry>) -> Unit,
) {
    val context = LocalContext.current
    val c = context.app
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(AppSettings()) }
    var dir by remember { mutableStateOf(start) }
    var entries by remember { mutableStateOf<List<VfsEntry>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(setOf<VfsPath>()) }
    var reload by remember { mutableIntStateOf(0) }
    var newFolder by remember { mutableStateOf(false) }
    var viewDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { c.settings.settings.collect { settings = it } }
    LaunchedEffect(dir, reload) {
        entries = null
        val r = withContext(Dispatchers.IO) { runCatching { c.vfs.list(dir) } }
        error = r.exceptionOrNull()?.message
        entries = r.getOrDefault(emptyList())
    }
    // Up to the top of the storage volume (or server), then out of the picker.
    BackHandler { PathNames.parentInVolume(dir)?.let { dir = it } ?: onCancel() }
    // A folder that can't be listed can't be picked either.
    val readable = entries != null && error == null

    val visible = entries.orEmpty()
        .filter { (settings.showHidden || !it.isHidden) && it.path.toString() !in settings.hiddenPaths }
        .filter { e ->
            when (mode) {
                BrowseMode.Folder -> e.isDirectory
                is BrowseMode.Files -> e.isDirectory || mode.mimeFilter(dev.strata.files.util.FileOpener.mimeFor(e.name))
            }
        }
        .sortedBy(settings.sortFor(dir.toString()))

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Default.Close, "Cancel") } },
                actions = {
                    IconButton(onClick = { viewDialog = true }) { ViewModeGlyph(settings.viewModeFor(dir.toString()), Modifier.semantics { contentDescription = "View and sort" }) }
                    if (mode == BrowseMode.Folder) IconButton(onClick = { newFolder = true }, enabled = readable) { Icon(Icons.Default.CreateNewFolder, "New folder") }
                },
            )
        },
        bottomBar = {
            val showBar = mode == BrowseMode.Folder || (mode is BrowseMode.Files && mode.multiple && selected.isNotEmpty())
            if (showBar) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (mode == BrowseMode.Folder) PathNames.name(dir) else "${selected.size} selected",
                            Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Button(enabled = mode != BrowseMode.Folder || readable, onClick = { onConfirm(dir, visible.filter { it.path in selected }) }) { Text(confirmLabel) }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StorageRoots.list(context).forEach { r ->
                    Surface(onClick = { dir = r.path }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.PhoneAndroid, null, Modifier.size(16.dp))
                            Text(r.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                quickFolders.forEach { f ->
                    Surface(onClick = { dir = f; selected = emptySet() }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.History, null, Modifier.size(16.dp))
                            Text(PathNames.name(f), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState(Int.MAX_VALUE)).padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                PathNames.lineage(dir).forEachIndexed { i, p ->
                    if (i > 0) Icon(Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
                    Text(
                        PathNames.name(p), Modifier.clip(RoundedCornerShape(8.dp)).clickable { dir = p }.padding(horizontal = 8.dp, vertical = 6.dp),
                        fontWeight = if (p == dir) FontWeight.SemiBold else null,
                        color = if (p == dir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Box(Modifier.fillMaxSize()) {
                when {
                    entries == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    error != null -> Text(error!!, Modifier.align(Alignment.Center).padding(24.dp), textAlign = TextAlign.Center)
                    visible.isEmpty() -> Text("Nothing here", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> {
                        val viewMode = settings.viewModeFor(dir.toString())
                        val onClick: (VfsEntry) -> Unit = { e ->
                            val isSel = e.path in selected
                            when {
                                e.isDirectory -> { dir = e.path; selected = emptySet() }
                                mode is BrowseMode.Files && mode.multiple && selected.isNotEmpty() ->
                                    selected = if (isSel) selected - e.path else selected + e.path
                                mode is BrowseMode.Files -> onConfirm(dir, listOf(e))
                            }
                        }
                        val onLongClick: (VfsEntry) -> Unit = { e ->
                            if (!e.isDirectory && mode is BrowseMode.Files && mode.multiple) {
                                selected = if (e.path in selected) selected - e.path else selected + e.path
                            }
                        }
                        val background = MaterialTheme.colorScheme.surface
                        if (viewMode.isGrid) {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(gridCellWidth(viewMode.size)),
                                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 24.dp),
                            ) {
                                gridItems(visible, key = { it.path.toString() }) { e ->
                                    EntryGridCell(
                                        e, viewMode.size, e.path in selected, settings.thumbnails, rememberFolderBadge(e, settings.folderApps),
                                        background, { onClick(e) }, { onLongClick(e) },
                                    )
                                }
                            }
                        } else {
                            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                                items(visible, key = { it.path.toString() }) { e ->
                                    EntryRow(
                                        e, viewMode, e.path in selected, settings.thumbnails, rememberFolderBadge(e, settings.folderApps),
                                        background, { onClick(e) }, { onLongClick(e) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (viewDialog) {
        ViewDialog(
            mode = settings.viewModeFor(dir.toString()),
            sort = settings.sortFor(dir.toString()),
            onMode = { m -> scope.launch { c.settings.update { s -> s.withView(dir.toString()) { it.copy(viewMode = m) } } } },
            onSort = { o -> scope.launch { c.settings.update { s -> s.withView(dir.toString()) { it.copy(sort = o) } } } },
            onDismiss = { viewDialog = false },
        )
    }

    if (newFolder) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newFolder = false },
            title = { Text("New folder") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && '/' !in name, onClick = {
                    newFolder = false
                    scope.launch {
                        val target = dir.child(name.trim())
                        val ok = withContext(Dispatchers.IO) { runCatching { c.vfs.provider(dir).createDirectory(target) }.isSuccess }
                        if (ok) dir = target else reload++
                    }
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { newFolder = false }) { Text("Cancel") } },
        )
    }
}

/** Changes [dir]'s own view when it has one, else the app-wide sort and layout. */
private fun AppSettings.withView(dir: String, change: (FolderView) -> FolderView): AppSettings {
    val own = folderViews[dir]
    if (own != null) return copy(folderViews = folderViews - dir + (dir to change(own)))
    val next = change(FolderView(sort, viewMode))
    return copy(sort = next.sort, viewMode = next.viewMode)
}
