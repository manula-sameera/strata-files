package dev.strata.files.ui.explorer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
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
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.strata.files.ui.browser.FolderBrowser
import dev.strata.files.app
import dev.strata.files.ui.browser.BrowseMode
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.R
import dev.strata.files.data.ViewMode
import dev.strata.files.ui.components.ViewDialog
import dev.strata.files.ui.components.ViewModeGlyph
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.strata.files.ui.clipboard.ClipboardHandle
import dev.strata.files.ui.clipboard.ClipboardSheet
import dev.strata.files.ui.clipboard.itemCount
import dev.strata.files.ui.clipboard.pasteTarget
import dev.strata.files.ui.main.Tab
import dev.strata.files.ui.main.TabKind
import dev.strata.files.ui.main.TabStrip
import dev.strata.files.ui.main.swipeAllowed
import dev.strata.files.storage.StorageAccess
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.snapshotFlow
import dev.strata.files.ui.components.badgeEpoch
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
    /** "Open as…" for one file: the host asks for a type, then shows the Open with sheet. */
    onOpenAs: (VfsEntry) -> Unit = {},
    onAnalyze: (VfsPath) -> Unit,
    onGesture: () -> Unit,
    /** Draws a non-folder tab; the callback says whether the page has rows selected (swiping stops meanwhile). */
    pageContent: @Composable (Tab, Modifier, onSelectionActive: (Boolean) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    onCast: (VfsEntry) -> Unit = {},
    onSendToDevice: (List<VfsPath>) -> Unit = {},
    onCompare: (left: VfsPath, right: VfsPath) -> Unit = { _, _ -> },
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
    var viewDialog by remember { mutableStateOf(false) }
    /** The left folder of a compare, waiting for the user to pick the right one. */
    var compareFrom by remember { mutableStateOf<VfsPath?>(null) }
    var labelsFor by remember { mutableStateOf<List<VfsPath>?>(null) }
    var batchRename by remember { mutableStateOf<List<VfsEntry>?>(null) }
    var cryptoDialog by remember { mutableStateOf<Boolean?>(null) } // true = encrypt
    val folderTab = state.tab.kind == TabKind.FOLDER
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
    // Pages other than folders (the Analyser) keep their own selection and report it here.
    val pageSelecting = remember { mutableStateMapOf<Long, Boolean>() }
    var clipboardOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.clips.isEmpty()) { if (state.clips.isEmpty()) clipboardOpen = false }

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

    // Selection, then up one folder (not above a storage volume), then the Home tab; Back on Home leaves the app.
    val canGoUp = folderTab && PathNames.volumeKind(state.tab.dir) == null && PathNames.logicalParent(state.tab.dir) != null
    val canGoHome = state.tab.kind != TabKind.HOME && state.tabs.any { it.kind == TabKind.HOME }
    BackHandler(enabled = selecting || canGoUp || canGoHome) { if (!vm.back()) vm.backToHome() }

    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); vm.consumeMessage() }
    }

    // Tablets and unfolded phones get a second folder pane, unless the user closed it.
    val wide = isWideLayout()
    val side = state.side?.takeIf { wide }
    LaunchedEffect(wide, folderTab) {
        if (wide && folderTab && state.side == null && !vm.sidePaneDismissed) vm.showSidePane()
    }

    val tabs = state.tabs
    val pager = rememberPagerState(initialPage = tabs.indexOfFirst { it.id == state.activeId }.coerceAtLeast(0)) { tabs.size }
    // Pager -> active tab: a swipe that settles on another page makes that tab active. The scroll flag is part
    // of the key so a page that settles while a fling is still starting is not missed.
    LaunchedEffect(pager) {
        snapshotFlow { pager.isScrollInProgress to pager.settledPage }.collect { (scrolling, page) ->
            if (scrolling) return@collect
            val s = vm.state.value
            val id = s.tabs.getOrNull(page)?.id ?: return@collect
            if (id != s.activeId) vm.switchTab(id)
        }
    }
    // Active tab -> pager: chips, new tabs and closed tabs move the pager. Keyed on ids, not on the tabs
    // themselves, so a folder finishing loading does not cancel a running scroll.
    val tabIds = tabs.map { it.id }
    var lastIds by remember { mutableStateOf(tabIds) }
    LaunchedEffect(state.activeId, tabIds) {
        val target = tabIds.indexOf(state.activeId)
        val closed = tabIds.size < lastIds.size
        lastIds = tabIds
        if (target < 0) return@LaunchedEffect
        if (target == pager.currentPage && pager.currentPageOffsetFraction == 0f) return@LaunchedEffect
        // After a close the page under the finger is already some other tab: jump, don't slide past it.
        if (closed) pager.scrollToPage(target) else pager.animateScrollToPage(target)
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
                Column(Modifier.padding(top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchPill(
                        placeholder = if (folderTab) stringResource(R.string.search_in, PathNames.name(state.tab.dir)) else stringResource(R.string.search_all_storage),
                        viewMode = if (folderTab) state.viewMode else null,
                        tasksRunning = tasksRunning,
                        onMenu = onOpenDrawer,
                        onSearch = { onOpenSearch(if (folderTab) state.tab.dir else VfsPath.local(StorageAccess.primaryStoragePath())) },
                        onView = { viewDialog = true },
                        onTasks = onShowTasks,
                        overflow = { dismiss ->
                            if (folderTab) {
                                OverflowItems(state, vm, onView = { viewDialog = true }, onNew = { nameDialog = it }, onAnalyze = { onAnalyze(state.tab.dir) }, onGesture = onGesture, dismiss = dismiss)
                                if (wide) {
                                    DropdownMenuItem(
                                        text = { Text("Two panes") },
                                        leadingIcon = { Icon(Icons.Default.VerticalSplit, null) },
                                        trailingIcon = { if (side != null) Icon(Icons.Default.Check, null) },
                                        onClick = { if (side != null) vm.hideSidePane() else vm.showSidePane(); dismiss() },
                                    )
                                }
                            } else {
                                DropdownMenuItem(text = { Text("Draw a gesture") }, leadingIcon = { Icon(Icons.Default.Gesture, null) }, onClick = { onGesture(); dismiss() })
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    TabStrip(
                        tabs = tabs,
                        activeId = state.activeId,
                        onSwitch = vm::switchTab,
                        onClose = vm::closeTab,
                        onNew = { if (folderTab) vm.openInNewTab(state.tab.dir) else vm.openTab(TabKind.FOLDER) },
                    )
                }
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
            HorizontalPager(
                state = pager,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                beyondViewportPageCount = 0,
                userScrollEnabled = swipeAllowed(state.selection.isEmpty() && pageSelecting[state.activeId] != true, false) && !clipboardOpen,
                key = { tabs[it].id },
                verticalAlignment = Alignment.Top,
            ) { page ->
                val tab = tabs.getOrNull(page) ?: return@HorizontalPager
                if (tab.kind == TabKind.FOLDER) {
                    FolderPage(
                        tab = tab,
                        state = state,
                        scrollMemory = vm.scrollMemory,
                        onOpen = vm::open,
                        onClick = { e ->
                            val inArchive = tab.dir.scheme == ArchiveFileSystem.SCHEME
                            when {
                                selecting -> vm.toggleSelect(e.path)
                                e.isDirectory -> vm.open(e.path)
                                // Songs and videos stream straight from the archive, so the player gets the archive's
                                // other songs or videos for next / previous instead of a one-file copy.
                                inArchive && FileTypes.categoryOf(e.name).let { it == FileCategory.VIDEO || it == FileCategory.AUDIO } ->
                                    onOpenFile(e, OpenAs.DEFAULT)
                                inArchive -> vm.previewArchiveEntry(e) { p ->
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
                } else {
                    pageContent(tab, Modifier.fillMaxSize()) { pageSelecting[tab.id] = it }
                }
            }
            if (side != null) SidePane(side, state, vm, onOpenFile, Modifier.weight(1f).fillMaxHeight())
            }
        }

        // Floating actions (folder tabs only)
        if (folderTab) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp)) {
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
                    onBatchRename = { batchRename = state.selectedEntries },
                    onLabels = if (insideArchive) null else ({ labelsFor = state.selectedEntries.map { it.path }; vm.clearSelection() }),
                    onCopyToPane = if (side != null && !insideArchive) ({ vm.copySelectionToSide(cut = false) }) else null,
                    onMoveToPane = if (side != null && !insideArchive) ({ vm.copySelectionToSide(cut = true) }) else null,
                    onCompare = state.selectedEntries.takeIf { sel -> !insideArchive && sel.size in 1..2 && sel.all { it.isDirectory } }?.let { sel ->
                        {
                            vm.clearSelection()
                            if (sel.size == 2) onCompare(sel[0].path, sel[1].path) else compareFrom = sel[0].path
                        }
                    },
                    onProperties = { propertiesFor = state.selectedEntries },
                    onBookmark = { state.selectedEntries.singleOrNull()?.let { vm.toggleBookmark(it.path) }; vm.clearSelection() },
                    onNewTab = { state.selectedEntries.singleOrNull()?.let { vm.openInNewTab(it.path) } },
                    canExtract = insideArchive || !remoteDir && state.selectedEntries.singleOrNull()?.let { !it.isDirectory && (ArchiveFormat.detect(it.name) != null || FileTypes.category(it) == FileCategory.APK) } == true,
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
                    onOpenAs = if (insideArchive) null else ({ state.selectedEntries.singleOrNull()?.let { vm.clearSelection(); onOpenAs(it) } }),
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
        if (state.clips.isNotEmpty() && !clipboardOpen) {
            ClipboardHandle(state.clips.itemCount, onOpen = { clipboardOpen = true }, modifier = Modifier.align(Alignment.CenterEnd))
        }
        if (clipboardOpen && state.clips.isNotEmpty()) {
            // Sizes only from listings already loaded in tabs; never stat on the main thread.
            val known = remember(state.tabs) { state.tabs.flatMap { it.entries }.associateBy { it.path } }
            ClipboardSheet(
                clips = state.clips,
                target = pasteTarget(state.tab),
                onPaste = { vm.paste(it) },
                onRemove = vm::removeClip,
                onPasteAll = { vm.pasteAll(); clipboardOpen = false },
                onClearAll = { vm.clearClips(); clipboardOpen = false },
                onDismiss = { clipboardOpen = false },
                sizeOf = { p -> known[p]?.let { e -> if (e.isDirectory) null else e.size } },
                isFolder = { p -> known[p]?.isDirectory },
            )
        }
    }

    val savedServers by context.app.locations.locations.collectAsStateWithLifecycle()
    compareFrom?.let { from ->
        Dialog(onDismissRequest = { compareFrom = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                FolderBrowser(
                    title = "Compare “${from.name}” with",
                    mode = BrowseMode.Folder,
                    confirmLabel = "Compare",
                    start = from.parent ?: from,
                    // Saved servers, so a phone folder can be compared with one on a NAS.
                    quickFolders = savedServers.map { it.root },
                    onCancel = { compareFrom = null },
                    onConfirm = { folder, _ -> compareFrom = null; onCompare(from, folder) },
                )
            }
        }
    }

    labelsFor?.let { paths -> dev.strata.files.ui.labels.LabelSheet(paths, onDismiss = { labelsFor = null }) }

    batchRename?.let { entries ->
        BatchRenameDialog(
            entries = entries,
            vfs = vm.vfs,
            onDismiss = { batchRename = null },
            onRename = { plans -> batchRename = null; vm.batchRename(plans) },
        )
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
        DeleteDialog(
            count = state.selection.size,
            trash = !permanent && state.settings.useTrash,
            onDismiss = { confirmDelete = null },
            onConfirm = { vm.deleteSelection(permanent); confirmDelete = null },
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

    if (viewDialog && folderTab) {
        ViewDialog(
            mode = state.viewMode,
            sort = state.sort,
            onMode = vm::setViewMode,
            onSort = { vm.setSort(it) },
            onDismiss = { viewDialog = false },
            ownView = state.hasOwnView,
            onToggleOwnView = { vm.toggleOwnView() },
        )
    }

    state.passwordPrompt?.let { prompt ->
        PasswordDialog(archiveName = prompt.archive.name, onDismiss = vm::dismissPassword, onConfirm = vm::submitPassword)
    }
}

@Composable
private fun SearchPill(
    placeholder: String,
    viewMode: ViewMode?,
    tasksRunning: Int,
    onMenu: () -> Unit,
    onSearch: () -> Unit,
    onView: () -> Unit,
    onTasks: () -> Unit,
    overflow: @Composable (dismiss: () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.fillMaxWidth().height(52.dp)) {
        Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onMenu) { Icon(Icons.Default.Menu, "Open drawer") }
            Text(
                placeholder,
                modifier = Modifier.weight(1f).clickable(onClick = onSearch).padding(vertical = 14.dp),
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
            // Layout and sort only make sense on folder tabs.
            if (viewMode != null) {
                IconButton(onClick = onView) { ViewModeGlyph(viewMode, Modifier.semantics { contentDescription = "View and sort" }) }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) { overflow { menu = false } }
            }
        }
    }
}

@Composable
private fun OverflowItems(state: ExplorerState, vm: ExplorerViewModel, onView: () -> Unit, onNew: (NameDialog) -> Unit, onAnalyze: () -> Unit, onGesture: () -> Unit, dismiss: () -> Unit) {
    DropdownMenuItem(text = { Text("View and sort") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, null) }, onClick = { onView(); dismiss() })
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
internal fun SelectionBar(count: Int, bytes: Long, onClose: () -> Unit, onSelectAll: () -> Unit, onInvert: () -> Unit) {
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

/** Asks before [count] items go to the recycle bin ([trash]) or are deleted for good. */
@Composable
internal fun DeleteDialog(count: Int, trash: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val items = "$count item${if (count == 1) "" else "s"}"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (trash) R.string.move_to_trash else R.string.delete_forever)) },
        text = {
            Text(
                if (trash) "Move $items to the recycle bin? You can restore them from Tools."
                else "Delete $items permanently? This cannot be undone.",
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(if (trash) R.string.move_to_trash else R.string.delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun NameInputDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit, hint: String? = null) {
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
