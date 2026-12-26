package dev.strata.files.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.storage.StorageAccess
import dev.strata.files.ui.analyzer.AnalyzerScreen
import dev.strata.files.ui.apps.AppManagerScreen
import dev.strata.files.ui.backup.AutoBackupScreen
import dev.strata.files.ui.hidden.HiddenListScreen
import dev.strata.files.ui.gestures.DrawGestureScreen
import dev.strata.files.ui.gestures.GesturesScreen
import dev.strata.files.gestures.GestureAction
import dev.strata.files.gestures.GestureTool
import dev.strata.files.ui.tools.EncryptTool
import dev.strata.files.root.RootFileSystem
import dev.strata.files.ui.analyzer.AnalyzerView
import dev.strata.files.ui.analyzer.AnalyzerViewModel
import dev.strata.files.ui.drawer.StrataDrawer
import dev.strata.files.ui.explorer.ExplorerScreen
import dev.strata.files.ui.explorer.ExplorerViewModel
import dev.strata.files.ui.home.HomeScreen
import dev.strata.files.ui.home.HomeTool
import dev.strata.files.ui.main.TabKind
import dev.strata.files.ui.network.NetworkScreen
import dev.strata.files.ui.network.TrustDialog
import dev.strata.files.ui.server.FtpPairingDialog
import dev.strata.files.ui.server.FtpServerScreen
import dev.strata.files.ui.server.HttpShareScreen
import dev.strata.files.ui.recent.RecentScreen
import dev.strata.files.ui.search.SearchScreen
import dev.strata.files.ui.search.SearchSession
import dev.strata.files.ui.settings.SettingsScreen
import dev.strata.files.ui.tasks.TasksSheet
import dev.strata.files.ui.tools.ToolsScreen
import dev.strata.files.ui.trash.TrashScreen
import dev.strata.files.ui.cast.CastSheet
import dev.strata.files.ui.cloud.CloudScreen
import dev.strata.files.ui.downloads.DownloadsScreen
import dev.strata.files.ui.transfer.TransferScreen
import dev.strata.files.ui.viewer.AudioPlayerScreen
import dev.strata.files.ui.viewer.HexViewer
import dev.strata.files.ui.viewer.ImageViewer
import dev.strata.files.ui.viewer.TextEditor
import dev.strata.files.ui.viewer.VideoPlayer
import dev.strata.files.ui.viewer.VideoEditScreen
import dev.strata.files.ui.viewer.ImageEditScreen
import dev.strata.files.media.MediaStreams
import dev.strata.files.media.AudioTrack
import dev.strata.files.vfs.Playlists
import dev.strata.files.util.FileOpener
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.FileTypes
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.archive.ArchiveFormat
import dev.strata.files.util.IncomingFiles
import dev.strata.files.ui.open.AppTarget
import dev.strata.files.ui.open.OpenAsDialog
import dev.strata.files.ui.open.OpenKind
import dev.strata.files.ui.open.OpenWithSheet
import dev.strata.files.ui.viewer.OfficeViewer
import dev.strata.files.ui.viewer.PdfViewer

sealed interface LaunchRequest {
    data object Tasks : LaunchRequest
    data object Player : LaunchRequest
    data class OpenFolder(val path: VfsPath) : LaunchRequest
    /** From a Quick Settings tile whose server could not start. */
    data class Server(val kind: dev.strata.files.server.ServerKind) : LaunchRequest
    /** A file handed to us by another app (VIEW intent). */
    data class ViewUri(val uri: android.net.Uri, val mime: String?) : LaunchRequest
}

/** How to open a file: DEFAULT asks (or uses the remembered choice); the others pick a built-in viewer. */
enum class OpenAs { DEFAULT, TEXT, HEX, IMAGE, VIDEO, AUDIO, PDF, DOCUMENT, ARCHIVE }

/** A file waiting for the user to pick a viewer or app in the Open with sheet. */
private data class OpenRequest(
    val entry: VfsEntry,
    val kind: OpenKind,
    val mime: String,
    /** Plain tap: the file's type, whose "always use" choice is remembered. Null for "Open as…" (no remembering). */
    val category: FileCategory?,
)

/** Full-screen pages stacked over the tabs. */
private sealed interface Overlay {
    data class Search(val session: SearchSession) : Overlay
    data object Trash : Overlay
    data object Settings : Overlay
    data object AppLock : Overlay
    data object Vaults : Overlay
    data class Apk(val entry: VfsEntry) : Overlay
    data class Label(val color: dev.strata.files.data.LabelColor?) : Overlay
    data class Compare(val left: VfsPath, val right: VfsPath) : Overlay
    data class Images(val items: List<VfsEntry>, val index: Int) : Overlay
    data class Video(val items: List<VfsEntry>, val index: Int) : Overlay
    data class Audio(val queue: List<AudioTrack>?, val index: Int) : Overlay
    data class Editor(val path: VfsPath, val readOnly: Boolean = false) : Overlay
    data class Hex(val path: VfsPath) : Overlay
    data class Pdf(val path: VfsPath, val title: String) : Overlay
    data class Document(val path: VfsPath, val title: String) : Overlay
    data object FtpServer : Overlay
    data object HttpShare : Overlay
    data object Apps : Overlay
    data object Backup : Overlay
    data object Encrypt : Overlay
    data object Hidden : Overlay
    data object DrawGesture : Overlay
    data object Gestures : Overlay
    data object Downloads : Overlay
    data object Cloud : Overlay
    data class VideoEdit(val video: VfsEntry) : Overlay
    data class ImageEdit(val image: VfsEntry, val back: Overlay?) : Overlay
    data class Transfer(val items: List<VfsPath>) : Overlay
}

/** The cast sheet: [entry] is the file to play, or null to show only the running session's controls. */
private data class CastRequest(val entry: VfsEntry?)

@Composable
fun StrataRoot(request: LaunchRequest?, onRequestHandled: () -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(StorageAccess.hasFullAccess(context)) }
    LifecycleResumeEffect(Unit) {
        granted = StorageAccess.hasFullAccess(context)
        PathNames.refresh(context) // volumes may have been mounted or removed
        onPauseOrDispose { }
    }
    val legacyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = StorageAccess.hasFullAccess(context)
    }
    if (!granted) {
        PermissionGate(onGrant = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.startActivity(StorageAccess.manageAllFilesIntent(context))
            } else {
                legacyLauncher.launch(StorageAccess.legacyPermissions)
            }
        })
        return
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    val explorer: ExplorerViewModel = viewModel()
    val explorerState by explorer.state.collectAsStateWithLifecycle()
    val tasks by context.app.tasks.tasks.collectAsStateWithLifecycle()
    val conflict by context.app.tasks.conflict.collectAsStateWithLifecycle()
    // What each Analyser tab shows, kept while its page is swiped away or covered by an overlay.
    val analyzer: AnalyzerViewModel = viewModel()
    val tabIds = explorerState.tabs.map { it.id }
    LaunchedEffect(tabIds) { analyzer.retain(tabIds) }
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var showTasks by rememberSaveable { mutableStateOf(false) }
    var castRequest by remember { mutableStateOf<CastRequest?>(null) }
    var openRequest by remember { mutableStateOf<OpenRequest?>(null) }
    var openAsFor by remember { mutableStateOf<VfsEntry?>(null) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val primary = VfsPath.local(StorageAccess.primaryStoragePath())

    /** The search a viewer was opened from: it stays open underneath, and Back returns to it. */
    var searchBelow by remember { mutableStateOf<Overlay.Search?>(null) }
    LaunchedEffect(overlay) {
        val now = overlay
        if (now == null || now is Overlay.Search) {
            searchBelow?.takeIf { it != now }?.session?.close()
            searchBelow = now as? Overlay.Search
        }
    }

    /** Leaves the current overlay: to the search below it, else to the tabs. */
    fun back() { overlay = if (overlay is Overlay.Search) null else searchBelow }

    fun openSearch(root: VfsPath, categories: Set<FileCategory> = emptySet()) {
        overlay = Overlay.Search(SearchSession(root, categories, context.app, scope))
    }

    // A conflict needs an answer: bring the Tasks sheet up.
    LaunchedEffect(conflict) { if (conflict != null) showTasks = true }

    /** Opens the Analyser tab on [root] at [view] (Tools' Cleaner and Duplicates open a detail view). */
    fun analyze(root: VfsPath, view: AnalyzerView = AnalyzerView.SUMMARY) {
        explorer.openTab(TabKind.ANALYZER, root)
        explorer.state.value.tabs.firstOrNull { it.kind == TabKind.ANALYZER }?.let { analyzer.show(it.id, root, view) }
    }

    fun browse(path: VfsPath) {
        overlay = null
        explorer.open(path)
        scope.launch { drawer.close() }
    }

    /**
     * Routes a file to the built-in viewer for its type; others go to an external app.
     * Network files are downloaded to the cache first and opened as read-only copies.
     */
    /** Opens [e] in another app; network files are downloaded to the cache first. */
    fun openExternally(e: VfsEntry, component: android.content.ComponentName, mime: String) {
        when {
            PathNames.needsLocalCopy(e.path) -> explorer.fetchToCache(listOf(e)) { local -> FileOpener.openWith(context, local.single(), component, mime) }
            // A song or video inside an archive: other apps get an extracted copy.
            e.path.scheme == ArchiveFileSystem.SCHEME -> explorer.previewArchiveEntry(e) { local -> FileOpener.openWith(context, local, component, mime) }
            e.path.scheme != VfsPath.SCHEME_FILE -> explorer.toast("Open this from local storage")
            else -> FileOpener.openWith(context, e.path, component, mime)
        }
    }

    fun openFile(e: VfsEntry, how: OpenAs = OpenAs.DEFAULT, snapshot: Boolean = false) {
        // A plain tap: use the remembered choice for this kind of file, else ask in the Open with sheet.
        if (how == OpenAs.DEFAULT && !Playlists.isPlaylist(e.name) && FileTypes.categoryOf(e.name) != FileCategory.APK) {
            val category = FileTypes.categoryOf(e.name)
            val kind = OpenKind.of(category)
            val mime = FileOpener.mimeFor(e.name)
            val remembered = explorerState.settings.openDefaults[category.name]
            val builtIn = kind.tapBuiltInsFor(e.name).firstOrNull()
            when {
                remembered == AppTarget.BUILT_IN && builtIn != null -> { openFile(e, builtIn.openAs, snapshot); return }
                remembered != null && remembered != AppTarget.BUILT_IN -> {
                    val app = AppTarget.fromId(remembered)
                    if (app != null && FileOpener.resolves(context, app)) { openExternally(e, app, mime); return }
                    // The remembered app was uninstalled (or the value is unusable): forget it and ask again.
                    scope.launch { context.app.settings.setOpenDefault(category.name, null) }
                    openRequest = OpenRequest(e, kind, mime, category); return
                }
                else -> { openRequest = OpenRequest(e, kind, mime, category); return }
            }
        }
        if (how == OpenAs.DEFAULT && Playlists.isPlaylist(e.name)) {
            scope.launch {
                val tracks = withContext(Dispatchers.IO) {
                    runCatching {
                        val text = context.app.vfs.provider(e.path).openInput(e.path).use { it.readBytes() }.toString(Charsets.UTF_8)
                        Playlists.parse(text, e.path).map(AudioTrack::of)
                    }
                }
                tracks.onSuccess { if (it.isEmpty()) explorer.toast("This playlist has nothing to play") else overlay = Overlay.Audio(it, 0) }
                    .onFailure { explorer.toast(it.message ?: "Can't read the playlist") }
            }
            return
        }
        /** Songs or videos of the folder, without playlists, so the player can go on to the next one. */
        fun playable(cat: FileCategory): List<VfsEntry> =
            explorerState.visible.filter { FileTypes.category(it) == cat && !Playlists.isPlaylist(it.name) }
        val media = when (how) {
            OpenAs.VIDEO -> FileCategory.VIDEO
            OpenAs.AUDIO -> FileCategory.AUDIO
            else -> null
        }
        if (media != null && MediaStreams.canStream(e.path)) {
            // Streamed from where it is (network, cloud, root, archive): no download first.
            val inFolder = if (e.path.parent == explorerState.tab.dir) playable(media) else emptyList()
            val list = inFolder.ifEmpty { listOf(e) }
            val index = list.indexOfFirst { it.path == e.path }.coerceAtLeast(0)
            overlay = if (media == FileCategory.VIDEO) Overlay.Video(list, index) else Overlay.Audio(list.map(AudioTrack::of), index)
            return
        }
        if (PathNames.needsLocalCopy(e.path)) {
            explorer.fetchToCache(listOf(e)) { local ->
                openFile(VfsEntry(local.single(), false, e.size, e.lastModified), how, snapshot = true)
            }
            return
        }
        if (e.path.scheme != VfsPath.SCHEME_FILE) { explorer.toast("Open this from local storage"); return }
        // Siblings of the same type in the current folder, for swiping / playlists.
        fun siblings(cat: FileCategory): Pair<List<VfsEntry>, Int> {
            val inFolder = if (!snapshot && e.path.parent == explorerState.tab.dir) playable(cat) else emptyList()
            val list = inFolder.ifEmpty { listOf(e) }
            return list to list.indexOfFirst { it.path == e.path }.coerceAtLeast(0)
        }
        overlay = when (how) {
            OpenAs.TEXT -> Overlay.Editor(e.path, readOnly = snapshot)
            OpenAs.HEX -> Overlay.Hex(e.path)
            OpenAs.PDF -> Overlay.Pdf(e.path, e.name)
            OpenAs.DOCUMENT -> Overlay.Document(e.path, e.name)
            // Browsed like a folder, in a folder tab.
            OpenAs.ARCHIVE -> { explorer.openArchive(e.path); null }
            OpenAs.IMAGE -> siblings(FileCategory.IMAGE).let { (l, i) -> Overlay.Images(l, i) }
            OpenAs.VIDEO -> siblings(FileCategory.VIDEO).let { (l, i) -> Overlay.Video(l, i) }
            OpenAs.AUDIO -> siblings(FileCategory.AUDIO).let { (l, i) -> Overlay.Audio(l.map(AudioTrack::of), i) }
            OpenAs.DEFAULT -> when (FileTypes.categoryOf(e.name)) {
                FileCategory.IMAGE -> siblings(FileCategory.IMAGE).let { (l, i) -> Overlay.Images(l, i) }
                FileCategory.VIDEO -> siblings(FileCategory.VIDEO).let { (l, i) -> Overlay.Video(l, i) }
                FileCategory.AUDIO -> siblings(FileCategory.AUDIO).let { (l, i) -> Overlay.Audio(l.map(AudioTrack::of), i) }
                FileCategory.TEXT, FileCategory.CODE -> Overlay.Editor(e.path, readOnly = snapshot)
                FileCategory.PDF -> Overlay.Pdf(e.path, e.name)
                // A single APK shows its details first; Install there hands it to the system installer.
                FileCategory.APK -> if (e.name.endsWith(".apk", ignoreCase = true)) Overlay.Apk(e) else { FileOpener.open(context, e.path, chooser = true); overlay }
                // The system chooser, not the resolver: its "Always" would change the phone's own default app.
                else -> { FileOpener.open(context, e.path, chooser = true); overlay }
            }
        }
    }

    fun runGesture(action: GestureAction) {
        when (action) {
            is GestureAction.OpenFolder -> browse(action.path)
            is GestureAction.OpenTool -> {
                overlay = null
                when (action.tool) {
                    GestureTool.RECENT -> explorer.openTab(TabKind.RECENT)
                    GestureTool.NETWORK -> explorer.openTab(TabKind.NETWORK)
                    GestureTool.TOOLS -> explorer.openTab(TabKind.TOOLS)
                    GestureTool.SEARCH -> openSearch(explorerState.tab.dir)
                    GestureTool.RECYCLE_BIN -> overlay = Overlay.Trash
                    GestureTool.APPS -> overlay = Overlay.Apps
                    GestureTool.ANALYZER -> analyze(primary)
                    GestureTool.BACKUP -> overlay = Overlay.Backup
                    GestureTool.HIDDEN -> overlay = Overlay.Hidden
                    GestureTool.SETTINGS -> overlay = Overlay.Settings
                }
            }
        }
    }

    LaunchedEffect(request) {
        when (val r = request) {
            LaunchRequest.Tasks -> showTasks = true
            LaunchRequest.Player -> overlay = Overlay.Audio(null, 0)
            is LaunchRequest.OpenFolder -> browse(r.path)
            is LaunchRequest.Server -> overlay = if (r.kind == dev.strata.files.server.ServerKind.FTP) Overlay.FtpServer else Overlay.HttpShare
            is LaunchRequest.ViewUri -> {
                val local = withContext(Dispatchers.IO) { runCatching { IncomingFiles.toLocal(context, r.uri) }.getOrNull() }
                if (local == null) {
                    explorer.toast("Can't open that file")
                } else {
                    val entry = VfsEntry(local.path, false, java.io.File(local.path.path).length(), System.currentTimeMillis())
                    when {
                        ArchiveFormat.detect(entry.name) != null -> { overlay = null; explorer.openArchive(entry.path) }
                        // A cache copy of someone else's file: editing it would not change the original.
                        FileTypes.isTextLike(entry.name) || r.mime?.startsWith("text/") == true ->
                            overlay = Overlay.Editor(entry.path, readOnly = local.isCopy)
                        // Another app chose Strata for this file: open our own viewer without asking again.
                        else -> {
                            val kind = OpenKind.of(FileTypes.categoryOf(entry.name))
                            openFile(entry, kind.tapBuiltInsFor(entry.name).firstOrNull()?.openAs ?: OpenAs.DEFAULT)
                        }
                    }
                }
            }
            null -> return@LaunchedEffect
        }
        onRequestHandled()
    }

    BackHandler(enabled = overlay != null) { back() }

    ModalNavigationDrawer(
        drawerState = drawer,
        // Horizontal drags belong to the tab pager: the drawer opens from the menu button and only closes by gesture.
        gesturesEnabled = overlay == null && drawer.isOpen,
        drawerContent = {
            StrataDrawer(
                current = explorerState.tab.dir,
                bookmarks = explorerState.settings.bookmarks,
                rootEnabled = explorerState.settings.rootEnabled,
                onOpen = ::browse,
                onTrash = { overlay = Overlay.Trash; scope.launch { drawer.close() } },
                onSettings = { overlay = Overlay.Settings; scope.launch { drawer.close() } },
                onNetwork = { explorer.openTab(TabKind.NETWORK); overlay = null; scope.launch { drawer.close() } },
            )
        },
    ) {
        when (val o = overlay) {
            is Overlay.Search -> SearchScreen(
                session = o.session,
                vm = explorer,
                onBack = ::back,
                onOpenFolder = ::browse,
                onOpenFile = { openFile(it) },
                onReveal = { overlay = null; explorer.reveal(it) },
                onOpenInNewTab = { overlay = null; explorer.openInNewTab(it) },
                onOpenAs = { openAsFor = it },
                onSendToDevice = { overlay = Overlay.Transfer(it) },
            )
            is Overlay.Images -> ImageViewer(o.items, o.index, onBack = ::back, onEdit = { img ->
                // A downloaded copy of a network image lives in the cache: an edit saved next to it would be lost.
                if (img.path.scheme != VfsPath.SCHEME_FILE || img.path.path.startsWith(context.cacheDir.path)) {
                    explorer.toast("Copy the image to this phone to edit it")
                } else {
                    overlay = Overlay.ImageEdit(img, o)
                }
            })
            is Overlay.ImageEdit -> ImageEditScreen(o.image, onBack = { overlay = o.back })
            is Overlay.Video -> VideoPlayer(o.items, o.index, onBack = ::back, onCast = { castRequest = CastRequest(it) }, onEdit = { if (it.path.scheme == VfsPath.SCHEME_FILE) overlay = Overlay.VideoEdit(it) else explorer.toast("Copy the video to this phone to edit it") })
            is Overlay.VideoEdit -> VideoEditScreen(o.video, onBack = ::back)
            is Overlay.Audio -> AudioPlayerScreen(o.queue, o.index, onBack = ::back)
            is Overlay.Editor -> TextEditor(o.path, o.readOnly, onBack = ::back, onOpenHex = { overlay = Overlay.Hex(o.path) })
            is Overlay.Hex -> HexViewer(o.path, onBack = ::back)
            is Overlay.Pdf -> PdfViewer(o.path, o.title, onBack = ::back)
            is Overlay.Document -> OfficeViewer(o.path, o.title, onBack = ::back)
            Overlay.Trash -> TrashScreen(onBack = ::back)
            Overlay.Settings -> SettingsScreen(onBack = ::back, onAppLock = { overlay = Overlay.AppLock })
            is Overlay.Compare -> dev.strata.files.ui.compare.CompareScreen(o.left, o.right, onBack = ::back)
            is Overlay.Label -> dev.strata.files.ui.labels.LabelScreen(o.color, onBack = ::back, onOpenFolder = { overlay = null; browse(it) }, onOpenFile = { openFile(it) })
            is Overlay.Apk -> dev.strata.files.ui.apps.ApkInspectorScreen(o.entry, onBack = ::back, onOpenAsArchive = { overlay = null; explorer.openArchive(o.entry.path) })
            Overlay.Vaults -> dev.strata.files.ui.vault.VaultsScreen(onBack = ::back, onOpen = { overlay = null; browse(it) })
            Overlay.AppLock -> dev.strata.files.ui.lock.AppLockScreen(onBack = { overlay = Overlay.Settings })
            Overlay.FtpServer -> FtpServerScreen(onBack = ::back)
            Overlay.HttpShare -> HttpShareScreen(onBack = ::back)
            Overlay.Apps -> AppManagerScreen(onBack = ::back)
            Overlay.Backup -> AutoBackupScreen(onBack = ::back)
            Overlay.Encrypt -> EncryptTool(onDone = { overlay = null })
            Overlay.DrawGesture -> DrawGestureScreen(onBack = ::back, onAction = ::runGesture, onManage = { overlay = Overlay.Gestures })
            Overlay.Gestures -> GesturesScreen(onBack = ::back, onTry = { overlay = Overlay.DrawGesture })
            Overlay.Hidden -> HiddenListScreen(onBack = ::back, onOpenFolder = ::browse)
            Overlay.Cloud -> CloudScreen(onBack = ::back, onOpen = ::browse)
            Overlay.Downloads -> DownloadsScreen(onBack = ::back, onOpen = { p -> openFile(VfsEntry(p, false, java.io.File(p.path).length(), System.currentTimeMillis())) })
            is Overlay.Transfer -> TransferScreen(
                items = o.items,
                onBack = ::back,
                onPickFiles = {
                    overlay = null
                    explorerState.tabs.firstOrNull { it.kind == TabKind.FOLDER }?.let { explorer.switchTab(it.id) }
                    explorer.toast("Select files, then More › Send to device")
                },
                onMakeLink = { overlay = Overlay.HttpShare },
            )
            null -> Scaffold { padding ->
                ExplorerScreen(
                    vm = explorer,
                    tasksRunning = tasks.count { it.active },
                    onOpenDrawer = { scope.launch { drawer.open() } },
                    onOpenSearch = { openSearch(it) },
                    onShowTasks = { showTasks = true },
                    onOpenFile = { e, how -> openFile(e, how) },
                    onOpenAs = { openAsFor = it },
                    onAnalyze = { analyze(it) },
                    onGesture = { overlay = Overlay.DrawGesture },
                    onCast = { castRequest = CastRequest(it) },
                    onSendToDevice = { overlay = Overlay.Transfer(it) },
                    onCompare = { l, r -> overlay = Overlay.Compare(l, r) },
                    modifier = Modifier.padding(padding).consumeWindowInsets(padding),
                    pageContent = { tab, m, onSelectionActive ->
                        when (tab.kind) {
                            TabKind.HOME -> HomeScreen(
                                onOpenFolder = ::browse,
                                onOpenFile = { openFile(it) },
                                // "Docs" covers PDFs too.
                                onSearchCategory = { openSearch(primary, if (it == FileCategory.DOCUMENT) setOf(FileCategory.DOCUMENT, FileCategory.PDF) else setOf(it)) },
                                onSeeAllRecent = { explorer.openTab(TabKind.RECENT) },
                                onOpenLabel = { overlay = Overlay.Label(it) },
                                onTool = { tool ->
                                    when (tool) {
                                        HomeTool.ANALYZER -> analyze(primary)
                                        HomeTool.NETWORK -> explorer.openTab(TabKind.NETWORK)
                                        HomeTool.ALL_TOOLS -> explorer.openTab(TabKind.TOOLS)
                                        HomeTool.CLOUD -> overlay = Overlay.Cloud
                                        HomeTool.TRASH -> overlay = Overlay.Trash
                                        HomeTool.APPS -> overlay = Overlay.Apps
                                        HomeTool.SEND -> overlay = Overlay.Transfer(emptyList())
                                        HomeTool.DOWNLOADS -> overlay = Overlay.Downloads
                                    }
                                },
                                modifier = m,
                            )
                            TabKind.RECENT -> RecentScreen(onOpenFolder = ::browse, onOpenFile = { openFile(it) }, onRevealFile = { overlay = null; explorer.reveal(it) }, modifier = m)
                            TabKind.NETWORK -> NetworkScreen(
                                onOpen = ::browse,
                                onFtpServer = { overlay = Overlay.FtpServer },
                                onHttpShare = { overlay = Overlay.HttpShare },
                                modifier = m,
                                onTransfer = { overlay = Overlay.Transfer(emptyList()) },
                                onCloud = { overlay = Overlay.Cloud },
                            )
                            TabKind.TOOLS -> ToolsScreen(
                                onTrash = { overlay = Overlay.Trash },
                                onSearch = { openSearch(explorerState.tab.dir) },
                                onTasks = { showTasks = true },
                                onPlayer = { overlay = Overlay.Audio(null, 0) },
                                onSettings = { overlay = Overlay.Settings },
                                onFtpServer = { overlay = Overlay.FtpServer },
                                onHttpShare = { overlay = Overlay.HttpShare },
                                onApps = { overlay = Overlay.Apps },
                                onBackup = { overlay = Overlay.Backup },
                                onEncrypt = { overlay = Overlay.Encrypt },
                                onHidden = { overlay = Overlay.Hidden },
                                onGestures = { overlay = Overlay.Gestures },
                                onRoot = {
                                    if (explorerState.settings.rootEnabled) browse(RootFileSystem.ROOT)
                                    else { overlay = Overlay.Settings; android.widget.Toast.makeText(context, "Turn on Root access under Advanced first", android.widget.Toast.LENGTH_LONG).show() }
                                },
                                onAnalyze = { view -> analyze(primary, view) },
                                onDownloads = { overlay = Overlay.Downloads },
                                onCast = { castRequest = CastRequest(null) },
                                onTransfer = { overlay = Overlay.Transfer(emptyList()) },
                                onVaults = { overlay = Overlay.Vaults },
                                modifier = m,
                            )
                            TabKind.ANALYZER -> Box(m) {
                                // The tab's back arrow on the summary closes the tab.
                                AnalyzerScreen(
                                    root = tab.dir,
                                    ui = analyzer.ui(tab.id),
                                    onBack = { explorer.closeTab(tab.id) },
                                    onOpenFolder = ::browse,
                                    onOpenFile = { openFile(it) },
                                    onMove = explorer::cutPaths,
                                    onSelectionActive = onSelectionActive,
                                )
                            }
                            TabKind.FOLDER -> Unit // drawn by ExplorerScreen
                        }
                    },
                )
            }
        }
    }

    if (showTasks) TasksSheet(onDismiss = { showTasks = false })
    openAsFor?.let { e ->
        OpenAsDialog(e.name, onPick = { kind -> openAsFor = null; openRequest = OpenRequest(e, kind, kind.mime, category = null) }, onDismiss = { openAsFor = null })
    }
    openRequest?.let { req ->
        OpenWithSheet(
            fileName = req.entry.name,
            builtIns = if (req.category != null) req.kind.tapBuiltInsFor(req.entry.name) else req.kind.builtIns,
            mime = req.mime,
            alwaysFor = req.category,
            onBuiltIn = { viewer, always ->
                openRequest = null
                if (always && req.category != null) scope.launch { context.app.settings.setOpenDefault(req.category.name, AppTarget.BUILT_IN) }
                openFile(req.entry, viewer.openAs)
            },
            onApp = { app, always ->
                openRequest = null
                if (always && req.category != null) scope.launch { context.app.settings.setOpenDefault(req.category.name, app.id) }
                openExternally(req.entry, app.component, req.mime)
            },
            onDismiss = { openRequest = null },
        )
    }
    castRequest?.let { req -> CastSheet(req.entry, onDismiss = { castRequest = null }) }
    // Host key / certificate questions can come from any screen that touches a server.
    TrustDialog()
    // Another phone asking for the FTP login: answered from whatever screen is showing.
    FtpPairingDialog()
}

@Composable
private fun PermissionGate(onGrant: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.permission_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.permission_body), style = MaterialTheme.typography.bodyMedium)
        Button(onClick = onGrant) { Text(stringResource(R.string.permission_grant)) }
    }
}
