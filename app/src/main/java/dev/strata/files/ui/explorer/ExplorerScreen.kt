package dev.strata.files.ui.explorer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import dev.strata.files.templates.OfficeTemplate
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import dev.strata.files.root.RootFileSystem
import dev.strata.files.crypto.FileCrypto
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.R
import dev.strata.files.data.ViewMode
import dev.strata.files.ui.clipboard.itemCount
import dev.strata.files.ui.clipboard.pasteTarget
import dev.strata.files.ui.components.FileTile
import dev.strata.files.ui.components.badgeEpoch
import dev.strata.files.ui.components.entryMeta
import dev.strata.files.ui.components.rememberFolderBadge
import dev.strata.files.ui.badges.LinkAppDialog
import dev.strata.files.badges.InstalledApps
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.strata.files.ui.components.size
import dev.strata.files.ui.properties.PropertiesSheet
import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.archive.ArchiveFormat
import dev.strata.files.ui.OpenAs
import dev.strata.files.util.FileOpener
import dev.strata.files.util.PathNames
import dev.strata.files.util.Shortcuts
import dev.strata.files.vfs.FileTypes
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.SortKey
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.Playlists

private val castable = setOf(FileCategory.VIDEO, FileCategory.AUDIO, FileCategory.IMAGE)

private sealed interface NameDialog {
    data object NewFolder : NameDialog
    data object NewFile : NameDialog
    data class NewDocument(val template: OfficeTemplate) : NameDialog
    data class NewPlaylist(val songs: List<VfsEntry>) : NameDialog
    data class Rename(val path: VfsPath) : NameDialog
}

@Composable
fun ExplorerScreen(
    vm: ExplorerViewModel,
    tasksRunning: Int,
    onOpenDrawer: () -> Unit,
    onOpenSearch: (VfsPath) -> Unit,
    onShowTasks: () -> Unit,
    onOpenFile: (VfsEntry, OpenAs) -> Unit,
    onAnalyze: (VfsPath) -> Unit,
    onGesture: () -> Unit,
    modifier: Modifier = Modifier,
    onCast: (VfsEntry) -> Unit = {},
    onSendToDevice: (List<VfsPath>) -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var nameDialog by remember { mutableStateOf<NameDialog?>(null) }
    var ringtoneFor by remember { mutableStateOf<VfsEntry?>(null) }
    var confirmDelete by remember { mutableStateOf<Boolean?>(null) } // value = permanent
    var propertiesFor by remember { mutableStateOf<List<VfsEntry>?>(null) }
    var linkAppFor by remember { mutableStateOf<VfsEntry?>(null) }
    var compressOpen by remember { mutableStateOf(false) }
    var cryptoDialog by remember { mutableStateOf<Boolean?>(null) } // true = encrypt
    val insideArchive = state.tab.dir.scheme == ArchiveFileSystem.SCHEME
    val remoteDir = PathNames.needsLocalCopy(state.tab.dir)

    /** Runs [action] on local copies: network files are downloaded to the cache first. */
    fun withLocal(entries: List<VfsEntry>, action: (List<VfsPath>) -> Unit) {
        val files = entries.filterNot { it.isDirectory }
        when {
            files.isEmpty() -> vm.toast("Folders can't be shared directly")
            files.any { PathNames.needsLocalCopy(it.path) } -> { vm.clearSelection(); vm.fetchToCache(files, action) }
            else -> action(files.map { it.path })
        }
    }
    val selecting = state.selection.isNotEmpty()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        InstalledApps.invalidate()
        badgeEpoch.intValue++
    }
    linkAppFor?.let { folder ->
        LinkAppDialog(
            folderName = folder.name,
            onPick = { pkg -> vm.linkFolderToApp(folder.path, pkg); linkAppFor = null },
            onDismiss = { linkAppFor = null },
        )
    }

    BackHandler(enabled = selecting || PathNames.logicalParent(state.tab.dir) != null) { vm.back() }

    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); vm.consumeMessage() }
    }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (selecting) {
                SelectionBar(
                    count = state.selection.size,
                    bytes = state.selectedEntries.filterNot { it.isDirectory }.sumOf { it.size },
                    onClose = vm::clearSelection,
                    onSelectAll = vm::selectAll,
                    onInvert = vm::invertSelection,
                )
            } else {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SearchPill(
                        dirName = PathNames.name(state.tab.dir),
                        viewMode = state.viewMode,
                        tasksRunning = tasksRunning,
                        onMenu = onOpenDrawer,
                        onSearch = { onOpenSearch(state.tab.dir) },
                        onToggleView = vm::toggleViewMode,
                        onTasks = onShowTasks,
                        overflow = { dismiss ->
                            OverflowItems(state, vm, onNew = { nameDialog = it }, onAnalyze = { onAnalyze(state.tab.dir) }, onGesture = onGesture, dismiss = dismiss)
                        },
                    )
                    TabChips(state, onSwitch = vm::switchTab, onClose = vm::closeTab, onNew = { vm.openInNewTab(state.tab.dir) })
                }
            }
            PathBar(
                dir = state.tab.dir,
                summary = state.visible.let { v ->
                    val bytes = v.filterNot { it.isDirectory }.sumOf { it.size }
                    "${v.size} items" + if (bytes > 0) " · ${context.size(bytes)}" else ""
                },
                onOpen = vm::open,
            )
            Surface(
                modifier = Modifier.padding(horizontal = 12.dp).fillMaxSize(),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
            ) {
                EntryArea(
                    state = state,
                    onClick = { e ->
                        when {
                            selecting -> vm.toggleSelect(e.path)
                            e.isDirectory -> vm.open(e.path)
                            insideArchive -> vm.previewArchiveEntry(e) { p ->
                                onOpenFile(VfsEntry(p, false, java.io.File(p.path).length(), System.currentTimeMillis()), OpenAs.DEFAULT)
                            }
                            e.path.scheme == VfsPath.SCHEME_FILE && ArchiveFormat.detect(e.name) != null -> vm.openArchive(e.path)
                            // An archive on a server is browsed from a downloaded copy.
                            PathNames.needsLocalCopy(e.path) && ArchiveFormat.detect(e.name) != null -> vm.fetchToCache(listOf(e)) { vm.openArchive(it.single()) }
                            else -> onOpenFile(e, OpenAs.DEFAULT)
                        }
                    },
                    onLongClick = { vm.toggleSelect(it.path) },
                )
            }
        }

        // Floating actions
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp)) {
            when {
                selecting -> SelectionToolbar(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    single = state.selectedEntries.singleOrNull(),
                    onCopy = { vm.copySelection(cut = false) },
                    onMove = { vm.copySelection(cut = true) },
                    onShare = { withLocal(state.selectedEntries) { FileOpener.share(context, it) } },
                    onBluetooth = { withLocal(state.selectedEntries) { FileOpener.sendViaBluetooth(context, it) } },
                    onCast = state.selectedEntries.singleOrNull()
                        ?.takeIf { FileTypes.categoryOf(it.name) in castable }
                        ?.let { e -> { vm.clearSelection(); onCast(e) } },
                    onSetRingtone = state.selectedEntries.singleOrNull()
                        ?.takeIf { it.path.scheme == VfsPath.SCHEME_FILE && FileTypes.category(it) == FileCategory.AUDIO && !Playlists.isPlaylist(it.name) }
                        ?.let { e -> { vm.clearSelection(); ringtoneFor = e } },
                    onMakePlaylist = state.selectedEntries
                        .takeIf { sel -> sel.isNotEmpty() && sel.all { FileTypes.category(it) == FileCategory.AUDIO && !Playlists.isPlaylist(it.name) } }
                        ?.let { songs -> { vm.clearSelection(); nameDialog = NameDialog.NewPlaylist(songs) } },
                    onSendToDevice = if (state.selectedEntries.all { it.path.scheme == VfsPath.SCHEME_FILE }) {
                        { val paths = state.selectedEntries.map { it.path }; vm.clearSelection(); onSendToDevice(paths) }
                    } else null,
                    // No recycle bin on a server: confirm a permanent delete instead.
                    onTrash = { confirmDelete = remoteDir },
                    onDeleteForever = { confirmDelete = true },
                    onRename = { state.selectedEntries.singleOrNull()?.let { nameDialog = NameDialog.Rename(it.path) } },
                    onProperties = { propertiesFor = state.selectedEntries },
                    onOpenWith = { withLocal(state.selectedEntries.take(1)) { FileOpener.open(context, it.single(), chooser = true) } },
                    onBookmark = { state.selectedEntries.singleOrNull()?.let { vm.toggleBookmark(it.path) }; vm.clearSelection() },
                    onNewTab = { state.selectedEntries.singleOrNull()?.let { vm.openInNewTab(it.path) } },
                    canExtract = insideArchive || !remoteDir && state.selectedEntries.singleOrNull()?.let { !it.isDirectory && ArchiveFormat.detect(it.name) != null } == true,
                    onExtractHere = { vm.extract(state.selectedEntries.singleOrNull(), intoNewFolder = false) },
                    onExtractToFolder = { vm.extract(state.selectedEntries.singleOrNull(), intoNewFolder = true) },
                    onCompress = if (insideArchive || remoteDir) null else ({ compressOpen = true }),
                    readOnly = insideArchive,
                    onEncrypt = if (insideArchive || state.selectedEntries.any { it.isDirectory || it.extension == FileCrypto.EXTENSION }) null else ({ cryptoDialog = true }),
                    onDecrypt = if (insideArchive || state.selectedEntries.any { it.isDirectory || it.extension != FileCrypto.EXTENSION }) null else ({ cryptoDialog = false }),
                    onHide = if (insideArchive) null else vm::hideSelection,
                    onLinkApp = state.selectedEntries.singleOrNull()
                        ?.takeIf { it.isDirectory && it.path.scheme == VfsPath.SCHEME_FILE && !insideArchive }
                        ?.let { e -> { vm.clearSelection(); linkAppFor = e } },
                    onPinShortcut = {
                        state.selectedEntries.singleOrNull()?.let {
                            if (!Shortcuts.pinFolder(context, it.path, it.name)) vm.toast("Your launcher doesn't support shortcuts")
                        }
                        vm.clearSelection()
                    },
                    onOpenAs = if (insideArchive) null else ({ how -> state.selectedEntries.singleOrNull()?.let { vm.clearSelection(); onOpenFile(it, how) } }),
                )
                state.clips.isNotEmpty() && pasteTarget(state.tab) != null -> Row(
                    Modifier.align(Alignment.BottomEnd),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(onClick = vm::clearClips, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Icon(Icons.Default.Close, stringResource(R.string.cancel), Modifier.padding(12.dp))
                    }
                                        ExtendedFloatingActionButton(
                        onClick = vm::pasteAll,
                        icon = { Icon(Icons.Default.ContentPaste, null) },
                        text = { Text("Paste ${state.clips.itemCount} here") },
                    )
                }
                else -> NewFab(Modifier.align(Alignment.BottomEnd), onNew = { nameDialog = it })
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 88.dp))
    }

    ringtoneFor?.let { e ->
        RingtoneDialog(e, onDone = { msg -> ringtoneFor = null; vm.toast(msg) }, onDismiss = { ringtoneFor = null })
    }

    nameDialog?.let { dialog ->
        NameInputDialog(
            title = stringResource(
                when (dialog) {
                    NameDialog.NewFolder -> R.string.new_folder
                    NameDialog.NewFile -> R.string.new_file
                    is NameDialog.NewDocument -> R.string.new_file
                    is NameDialog.NewPlaylist -> R.string.new_file
                    is NameDialog.Rename -> R.string.rename
                },
            ),
            initial = when (dialog) {
                is NameDialog.Rename -> dialog.path.name
                is NameDialog.NewDocument -> dialog.template.fileName
                is NameDialog.NewPlaylist -> "Playlist.m3u8"
                else -> ""
            },
            hint = (dialog as? NameDialog.NewDocument)?.let { d ->
                val odf = OfficeTemplate.entries.first { it.defaultName == d.template.defaultName && it != d.template }
                "${d.template.label}. End the name with .${odf.extension} for ${odf.label}."
            },
            onDismiss = { nameDialog = null },
            onConfirm = { name ->
                when (dialog) {
                    NameDialog.NewFolder -> vm.createFolder(name)
                    NameDialog.NewFile -> vm.createFile(name)
                    is NameDialog.NewDocument -> vm.createDocument(name, dialog.template)
                    is NameDialog.NewPlaylist -> vm.createPlaylist(name, dialog.songs)
                    is NameDialog.Rename -> vm.rename(dialog.path, name)
                }
                nameDialog = null
            },
        )
    }

    confirmDelete?.let { permanent ->
        val n = state.selection.size
        val trash = !permanent && state.settings.useTrash
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(if (trash) R.string.move_to_trash else R.string.delete_forever)) },
            text = {
                Text(
                    if (trash) "Move $n item${if (n == 1) "" else "s"} to the recycle bin? You can restore them from Tools."
                    else "Delete $n item${if (n == 1) "" else "s"} permanently? This cannot be undone.",
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.deleteSelection(permanent); confirmDelete = null }) {
                    Text(stringResource(if (trash) R.string.move_to_trash else R.string.delete))
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    propertiesFor?.let { entries ->
        PropertiesSheet(entries = entries, onDismiss = { propertiesFor = null })
    }

    cryptoDialog?.let { encrypt ->
        CryptoPasswordDialog(
            encrypt = encrypt,
            count = state.selection.size,
            onDismiss = { cryptoDialog = null },
            onConfirm = { pw, deleteOriginal ->
                cryptoDialog = null
                if (encrypt) vm.encryptSelection(pw, deleteOriginal) else vm.decryptSelection(pw)
            },
        )
    }

    if (compressOpen) {
        val first = state.selectedEntries.firstOrNull()
        CompressDialog(
            suggestedName = if (state.selection.size == 1 && first != null) first.name.substringBeforeLast('.', first.name) else PathNames.name(state.tab.dir),
            onDismiss = { compressOpen = false },
            onConfirm = { name, format, pw -> vm.compress(name, format, pw); compressOpen = false },
        )
    }

    state.passwordPrompt?.let { prompt ->
        PasswordDialog(archiveName = prompt.archive.name, onDismiss = vm::dismissPassword, onConfirm = vm::submitPassword)
    }
}

@Composable
private fun SearchPill(
    dirName: String,
    viewMode: ViewMode,
    tasksRunning: Int,
    onMenu: () -> Unit,
    onSearch: () -> Unit,
    onToggleView: () -> Unit,
    onTasks: () -> Unit,
    overflow: @Composable (dismiss: () -> Unit) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().height(56.dp)) {
        Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onMenu) { Icon(Icons.Default.Menu, "Open drawer") }
            Text(
                stringResource(R.string.search_in, dirName),
                modifier = Modifier.weight(1f).clickable(onClick = onSearch).padding(vertical = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (tasksRunning > 0) {
                IconButton(onClick = onTasks) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                        Text("$tasksRunning", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            IconButton(onClick = onToggleView) {
                Icon(if (viewMode == ViewMode.LIST) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList, "Switch view")
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) { overflow { menu = false } }
            }
        }
    }
}

@Composable
private fun OverflowItems(state: ExplorerState, vm: ExplorerViewModel, onNew: (NameDialog) -> Unit, onAnalyze: () -> Unit, onGesture: () -> Unit, dismiss: () -> Unit) {
    var sortOpen by remember { mutableStateOf(false) }
    if (!sortOpen) {
        DropdownMenuItem(text = { Text(stringResource(R.string.sort)) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, null) }, onClick = { sortOpen = true })
        DropdownMenuItem(
            text = { Text(stringResource(R.string.show_hidden)) },
            leadingIcon = { Icon(Icons.Default.Visibility, null) },
            trailingIcon = { if (state.settings.showHidden) Icon(Icons.Default.Check, null) },
            onClick = { vm.toggleHidden(); dismiss() },
        )
        DropdownMenuItem(
            text = { Text(if (state.isBookmarked) "Remove bookmark" else stringResource(R.string.bookmark)) },
            leadingIcon = { Icon(if (state.isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder, null) },
            onClick = { vm.toggleBookmark(); dismiss() },
        )
        DropdownMenuItem(text = { Text(stringResource(R.string.new_file)) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.NoteAdd, null) }, onClick = { onNew(NameDialog.NewFile); dismiss() })
        if (state.tab.dir.scheme == RootFileSystem.SCHEME) {
            DropdownMenuItem(text = { Text("Mount read-write") }, leadingIcon = { Icon(Icons.Default.LockOpen, null) }, onClick = { vm.remount(true); dismiss() })
            DropdownMenuItem(text = { Text("Mount read-only") }, leadingIcon = { Icon(Icons.Default.Lock, null) }, onClick = { vm.remount(false); dismiss() })
        }
        if (!insideArchive(state)) DropdownMenuItem(text = { Text("Analyse this folder") }, leadingIcon = { Icon(Icons.Default.PieChart, null) }, onClick = { onAnalyze(); dismiss() })
        DropdownMenuItem(text = { Text("Draw a gesture") }, leadingIcon = { Icon(Icons.Default.Gesture, null) }, onClick = { onGesture(); dismiss() })
        DropdownMenuItem(text = { Text("Refresh") }, leadingIcon = { Icon(Icons.Default.Refresh, null) }, onClick = { vm.refresh(); dismiss() })
    } else {
        SortKey.entries.forEach { key ->
            val active = state.sort.key == key
            DropdownMenuItem(
                text = { Text(key.name.lowercase().replaceFirstChar { it.uppercase() }, fontWeight = if (active) FontWeight.Bold else null) },
                trailingIcon = { if (active) Icon(Icons.Default.SwapVert, if (state.sort.descending) "Descending" else "Ascending") },
                onClick = { vm.setSort(state.sort.copy(key = key, descending = active && !state.sort.descending)); dismiss() },
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("Folders first") },
            trailingIcon = { if (state.sort.foldersFirst) Icon(Icons.Default.Check, null) },
            onClick = { vm.setSort(state.sort.copy(foldersFirst = !state.sort.foldersFirst)); dismiss() },
        )
        DropdownMenuItem(
            text = { Text("Only for this folder") },
            trailingIcon = { if (state.hasOwnView) Icon(Icons.Default.Check, null) },
            onClick = { vm.toggleOwnView(); dismiss() },
        )
    }
}

@Composable
private fun TabChips(state: ExplorerState, onSwitch: (Long) -> Unit, onClose: (Long) -> Unit, onNew: () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        state.tabs.forEach { tab ->
            val active = tab.id == state.activeId
            if (active) {
                InputChip(
                    selected = true,
                    onClick = {},
                    label = { Text(PathNames.name(tab.dir), fontWeight = FontWeight.SemiBold, maxLines = 1) },
                    leadingIcon = { Icon(Icons.Default.Folder, null, Modifier.size(InputChipDefaults.IconSize)) },
                    trailingIcon = if (state.tabs.size > 1) ({
                        Icon(Icons.Default.Close, stringResource(R.string.close_tab), Modifier.size(InputChipDefaults.IconSize).clickable { onClose(tab.id) })
                    }) else null,
                    shape = RoundedCornerShape(18.dp),
                )
            } else {
                FilterChip(
                    selected = false,
                    onClick = { onSwitch(tab.id) },
                    label = { Text(PathNames.name(tab.dir), maxLines = 1) },
                    shape = RoundedCornerShape(18.dp),
                    colors = FilterChipDefaults.filterChipColors(),
                )
            }
        }
        OutlinedIconButton(onClick = onNew, modifier = Modifier.size(36.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Icon(Icons.Default.Add, stringResource(R.string.new_tab), Modifier.size(18.dp))
        }
    }
}

@Composable
private fun PathBar(dir: VfsPath, summary: String, onOpen: (VfsPath) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val crumbScroll = rememberScrollState()
        // Keep the current folder (last crumb) in view.
        LaunchedEffect(dir, crumbScroll.maxValue) { crumbScroll.scrollTo(crumbScroll.maxValue) }
        Row(Modifier.weight(1f).horizontalScroll(crumbScroll), verticalAlignment = Alignment.CenterVertically) {
            val lineage = PathNames.lineage(dir)
            lineage.forEachIndexed { i, p ->
                if (i > 0) Icon(Icons.Default.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
                val last = i == lineage.lastIndex
                Text(
                    PathNames.name(p),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (last) FontWeight.SemiBold else null,
                    color = if (last) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (last) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface)
                        .clickable { onOpen(p) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryArea(state: ExplorerState, onClick: (VfsEntry) -> Unit, onLongClick: (VfsEntry) -> Unit) {
    val tab = state.tab
    Box(Modifier.fillMaxSize()) {
        when {
            tab.loading && tab.entries.isEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            tab.error != null -> Text(tab.error, Modifier.align(Alignment.Center).padding(24.dp), textAlign = TextAlign.Center)
            state.visible.isEmpty() -> Text(stringResource(R.string.empty_folder), Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.viewMode == ViewMode.GRID -> LazyVerticalGrid(
                columns = GridCells.Adaptive(104.dp),
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 112.dp),
            ) {
                items(state.visible, key = { it.path.toString() }) { e ->
                    GridCell(e, e.path in state.selection, state.settings.thumbnails, state.settings.folderApps, { onClick(e) }, { onLongClick(e) })
                }
            }
            else -> LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp)) {
                items(state.visible, key = { it.path.toString() }) { e ->
                    ListRow(e, e.path in state.selection, state.settings.thumbnails, state.settings.folderApps, { onClick(e) }, { onLongClick(e) })
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListRow(e: VfsEntry, selected: Boolean, thumbs: Boolean, folderApps: Map<String, String>, onClick: () -> Unit, onLongClick: () -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FileTile(e, selected, thumbs, badge = rememberFolderBadge(e, folderApps))
        Column(Modifier.weight(1f)) {
            Text(e.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(context.entryMeta(e), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridCell(e: VfsEntry, selected: Boolean, thumbs: Boolean, folderApps: Map<String, String>, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(
        Modifier
            .padding(4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FileTile(e, selected, thumbs, size = 72.dp, badge = rememberFolderBadge(e, folderApps))
        Text(e.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun NewFab(modifier: Modifier, onNew: (NameDialog) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        ExtendedFloatingActionButton(
            onClick = { open = true },
            icon = { Icon(Icons.Default.Add, null) },
            text = { Text(stringResource(R.string.new_label)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.new_folder)) }, leadingIcon = { Icon(Icons.Default.CreateNewFolder, null) }, onClick = { onNew(NameDialog.NewFolder); open = false })
            DropdownMenuItem(text = { Text(stringResource(R.string.new_file)) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.NoteAdd, null) }, onClick = { onNew(NameDialog.NewFile); open = false })
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Document") }, leadingIcon = { Icon(Icons.Default.Description, null) }, onClick = { onNew(NameDialog.NewDocument(OfficeTemplate.DOCX)); open = false })
            DropdownMenuItem(text = { Text("Spreadsheet") }, leadingIcon = { Icon(Icons.Default.TableChart, null) }, onClick = { onNew(NameDialog.NewDocument(OfficeTemplate.XLSX)); open = false })
            DropdownMenuItem(text = { Text("Presentation") }, leadingIcon = { Icon(Icons.Default.Slideshow, null) }, onClick = { onNew(NameDialog.NewDocument(OfficeTemplate.PPTX)); open = false })
        }
    }
}

@Composable
private fun SelectionBar(count: Int, bytes: Long, onClose: () -> Unit, onSelectAll: () -> Unit, onInvert: () -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Exit selection") }
        Column(Modifier.weight(1f)) {
            Text("$count selected", style = MaterialTheme.typography.titleLarge)
            if (bytes > 0) Text(context.size(bytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onSelectAll) { Icon(Icons.Default.SelectAll, stringResource(R.string.select_all)) }
        IconButton(onClick = onInvert) { Icon(Icons.Default.SyncAlt, stringResource(R.string.invert_selection)) }
    }
}

@Composable
private fun NameInputDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit, hint: String? = null) {
    // Name selected without its extension, ready to type over.
    var text by remember {
        val dot = initial.lastIndexOf('.').takeIf { it > 0 } ?: initial.length
        mutableStateOf(TextFieldValue(initial, TextRange(0, dot)))
    }
    val name = text.text
    val valid = name.isNotBlank() && '/' !in name && name.trim() != "." && name.trim() != ".."
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                supportingText = hint?.let { { Text(it) } },
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onConfirm(name.trim()) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun insideArchive(state: ExplorerState) = state.tab.dir.scheme == ArchiveFileSystem.SCHEME
