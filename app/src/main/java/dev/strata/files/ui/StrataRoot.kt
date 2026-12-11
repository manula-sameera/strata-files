package dev.strata.files.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import dev.strata.files.ui.drawer.StrataDrawer
import dev.strata.files.ui.explorer.ExplorerScreen
import dev.strata.files.ui.explorer.ExplorerViewModel
import dev.strata.files.ui.network.NetworkScreen
import dev.strata.files.ui.network.TrustDialog
import dev.strata.files.ui.server.FtpServerScreen
import dev.strata.files.ui.server.HttpShareScreen
import dev.strata.files.ui.recent.RecentScreen
import dev.strata.files.ui.search.SearchScreen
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
import dev.strata.files.archive.ArchiveFormat
import dev.strata.files.util.IncomingFiles

private enum class Section(val label: Int, val icon: ImageVector) {
    BROWSE(R.string.nav_browse, Icons.Default.Folder),
    RECENT(R.string.nav_recent, Icons.Default.History),
    NETWORK(R.string.nav_network, Icons.Default.Wifi),
    TOOLS(R.string.nav_tools, Icons.Default.Build),
}

sealed interface LaunchRequest {
    data object Tasks : LaunchRequest
    data object Player : LaunchRequest
    data class OpenFolder(val path: VfsPath) : LaunchRequest
    /** A file handed to us by another app (VIEW intent). */
    data class ViewUri(val uri: android.net.Uri, val mime: String?) : LaunchRequest
}

enum class OpenAs { DEFAULT, TEXT, HEX }

/** Full-screen pages stacked over the sections. */
private sealed interface Overlay {
    data class Search(val root: VfsPath) : Overlay
    data object Trash : Overlay
    data object Settings : Overlay
    data class Images(val items: List<VfsEntry>, val index: Int) : Overlay
    data class Video(val items: List<VfsEntry>, val index: Int) : Overlay
    data class Audio(val queue: List<AudioTrack>?, val index: Int) : Overlay
    data class Editor(val path: VfsPath, val readOnly: Boolean = false) : Overlay
    data class Hex(val path: VfsPath) : Overlay
    data object FtpServer : Overlay
    data object HttpShare : Overlay
    data object Apps : Overlay
    data object Backup : Overlay
    data object Encrypt : Overlay
    data object Hidden : Overlay
    data object DrawGesture : Overlay
    data object Gestures : Overlay
    data class Analyzer(val root: VfsPath, val view: AnalyzerView) : Overlay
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
    var section by rememberSaveable { mutableStateOf(Section.BROWSE) }
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var showTasks by rememberSaveable { mutableStateOf(false) }
    var castRequest by remember { mutableStateOf<CastRequest?>(null) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()


    // A conflict needs an answer: bring the Tasks sheet up.
    LaunchedEffect(conflict) { if (conflict != null) showTasks = true }

    fun browse(path: VfsPath) {
        overlay = null
        section = Section.BROWSE
        explorer.open(path)
        scope.launch { drawer.close() }
    }

    /**
     * Routes a file to the built-in viewer for its type; others go to an external app.
     * Network files are downloaded to the cache first and opened as read-only copies.
     */
    fun openFile(e: VfsEntry, how: OpenAs = OpenAs.DEFAULT, snapshot: Boolean = false) {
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
        val media = FileTypes.categoryOf(e.name).takeIf { it == FileCategory.VIDEO || it == FileCategory.AUDIO }
        if (how == OpenAs.DEFAULT && media != null && MediaStreams.canStream(e.path)) {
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
            OpenAs.DEFAULT -> when (FileTypes.categoryOf(e.name)) {
                FileCategory.IMAGE -> siblings(FileCategory.IMAGE).let { (l, i) -> Overlay.Images(l, i) }
                FileCategory.VIDEO -> siblings(FileCategory.VIDEO).let { (l, i) -> Overlay.Video(l, i) }
                FileCategory.AUDIO -> siblings(FileCategory.AUDIO).let { (l, i) -> Overlay.Audio(l.map(AudioTrack::of), i) }
                FileCategory.TEXT, FileCategory.CODE -> Overlay.Editor(e.path, readOnly = snapshot)
                else -> { FileOpener.open(context, e.path); null }
            }
        }
    }

    fun runGesture(action: GestureAction) {
        when (action) {
            is GestureAction.OpenFolder -> browse(action.path)
            is GestureAction.OpenTool -> {
                overlay = null
                when (action.tool) {
                    GestureTool.RECENT -> section = Section.RECENT
                    GestureTool.NETWORK -> section = Section.NETWORK
                    GestureTool.TOOLS -> section = Section.TOOLS
                    GestureTool.SEARCH -> overlay = Overlay.Search(explorerState.tab.dir)
                    GestureTool.RECYCLE_BIN -> overlay = Overlay.Trash
                    GestureTool.APPS -> overlay = Overlay.Apps
                    GestureTool.ANALYZER -> overlay = Overlay.Analyzer(VfsPath.local(StorageAccess.primaryStoragePath()), AnalyzerView.SUMMARY)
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
            is LaunchRequest.ViewUri -> {
                val local = withContext(Dispatchers.IO) { runCatching { IncomingFiles.toLocal(context, r.uri) }.getOrNull() }
                if (local == null) {
                    explorer.toast("Can't open that file")
                } else {
                    val entry = VfsEntry(local.path, false, java.io.File(local.path.path).length(), System.currentTimeMillis())
                    when {
                        ArchiveFormat.detect(entry.name) != null -> { section = Section.BROWSE; overlay = null; explorer.openArchive(entry.path) }
                        // A cache copy of someone else's file: editing it would not change the original.
                        FileTypes.isTextLike(entry.name) || r.mime?.startsWith("text/") == true ->
                            overlay = Overlay.Editor(entry.path, readOnly = local.isCopy)
                        else -> openFile(entry)
                    }
                }
            }
            null -> return@LaunchedEffect
        }
        onRequestHandled()
    }

    BackHandler(enabled = overlay != null) { overlay = null }
    BackHandler(enabled = overlay == null && section != Section.BROWSE) { section = Section.BROWSE }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = overlay == null && section == Section.BROWSE,
        drawerContent = {
            StrataDrawer(
                current = explorerState.tab.dir,
                bookmarks = explorerState.settings.bookmarks,
                rootEnabled = explorerState.settings.rootEnabled,
                onOpen = ::browse,
                onTrash = { overlay = Overlay.Trash; scope.launch { drawer.close() } },
                onSettings = { overlay = Overlay.Settings; scope.launch { drawer.close() } },
                onNetwork = { section = Section.NETWORK; overlay = null; scope.launch { drawer.close() } },
            )
        },
    ) {
        when (val o = overlay) {
            is Overlay.Search -> SearchScreen(o.root, onBack = { overlay = null }, onOpenFolder = ::browse, onOpenFile = { openFile(it) })
            is Overlay.Images -> ImageViewer(o.items, o.index, onBack = { overlay = null }, onEdit = { img ->
                // A downloaded copy of a network image lives in the cache: an edit saved next to it would be lost.
                if (img.path.scheme != VfsPath.SCHEME_FILE || img.path.path.startsWith(context.cacheDir.path)) {
                    explorer.toast("Copy the image to this phone to edit it")
                } else {
                    overlay = Overlay.ImageEdit(img, o)
                }
            })
            is Overlay.ImageEdit -> ImageEditScreen(o.image, onBack = { overlay = o.back })
            is Overlay.Video -> VideoPlayer(o.items, o.index, onBack = { overlay = null }, onCast = { castRequest = CastRequest(it) }, onEdit = { if (it.path.scheme == VfsPath.SCHEME_FILE) overlay = Overlay.VideoEdit(it) else explorer.toast("Copy the video to this phone to edit it") })
            is Overlay.VideoEdit -> VideoEditScreen(o.video, onBack = { overlay = null })
            is Overlay.Audio -> AudioPlayerScreen(o.queue, o.index, onBack = { overlay = null })
            is Overlay.Editor -> TextEditor(o.path, o.readOnly, onBack = { overlay = null }, onOpenHex = { overlay = Overlay.Hex(o.path) })
            is Overlay.Hex -> HexViewer(o.path, onBack = { overlay = null })
            Overlay.Trash -> TrashScreen(onBack = { overlay = null })
            Overlay.Settings -> SettingsScreen(onBack = { overlay = null })
            Overlay.FtpServer -> FtpServerScreen(onBack = { overlay = null })
            Overlay.HttpShare -> HttpShareScreen(onBack = { overlay = null })
            Overlay.Apps -> AppManagerScreen(onBack = { overlay = null })
            Overlay.Backup -> AutoBackupScreen(onBack = { overlay = null })
            Overlay.Encrypt -> EncryptTool(onDone = { overlay = null })
            Overlay.DrawGesture -> DrawGestureScreen(onBack = { overlay = null }, onAction = ::runGesture, onManage = { overlay = Overlay.Gestures })
            Overlay.Gestures -> GesturesScreen(onBack = { overlay = null }, onTry = { overlay = Overlay.DrawGesture })
            Overlay.Hidden -> HiddenListScreen(onBack = { overlay = null }, onOpenFolder = ::browse)
            is Overlay.Analyzer -> AnalyzerScreen(o.root, o.view, onBack = { overlay = null }, onOpenFolder = ::browse)
            Overlay.Cloud -> CloudScreen(onBack = { overlay = null }, onOpen = ::browse)
            Overlay.Downloads -> DownloadsScreen(onBack = { overlay = null }, onOpen = { p -> openFile(VfsEntry(p, false, java.io.File(p.path).length(), System.currentTimeMillis())) })
            is Overlay.Transfer -> TransferScreen(
                items = o.items,
                onBack = { overlay = null },
                onPickFiles = { overlay = null; section = Section.BROWSE; explorer.toast("Select files, then More › Send to device") },
                onMakeLink = { overlay = Overlay.HttpShare },
            )
            null -> Scaffold(
                bottomBar = {
                    NavigationBar {
                        Section.entries.forEach { s ->
                            NavigationBarItem(
                                selected = section == s,
                                onClick = { section = s },
                                icon = { Icon(s.icon, null) },
                                label = { Text(stringResource(s.label)) },
                            )
                        }
                    }
                },
            ) { padding ->
                val m = Modifier.padding(padding)
                when (section) {
                    Section.BROWSE -> ExplorerScreen(
                        vm = explorer,
                        tasksRunning = tasks.count { it.active },
                        onOpenDrawer = { scope.launch { drawer.open() } },
                        onOpenSearch = { overlay = Overlay.Search(it) },
                        onShowTasks = { showTasks = true },
                        onOpenFile = { e, how -> openFile(e, how) },
                        onAnalyze = { overlay = Overlay.Analyzer(it, AnalyzerView.SUMMARY) },
                        onGesture = { overlay = Overlay.DrawGesture },
                        onCast = { castRequest = CastRequest(it) },
                        onSendToDevice = { overlay = Overlay.Transfer(it) },
                        modifier = m,
                    )
                    Section.RECENT -> RecentScreen(onOpenFolder = ::browse, onOpenFile = { openFile(it) }, modifier = m)
                    Section.NETWORK -> NetworkScreen(
                        onOpen = ::browse,
                        onFtpServer = { overlay = Overlay.FtpServer },
                        onHttpShare = { overlay = Overlay.HttpShare },
                        modifier = m,
                        onTransfer = { overlay = Overlay.Transfer(emptyList()) },
                        onCloud = { overlay = Overlay.Cloud },
                    )
                    Section.TOOLS -> ToolsScreen(
                        onTrash = { overlay = Overlay.Trash },
                        onSearch = { overlay = Overlay.Search(explorerState.tab.dir) },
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
                        onAnalyze = { view -> overlay = Overlay.Analyzer(VfsPath.local(StorageAccess.primaryStoragePath()), view) },
                        onDownloads = { overlay = Overlay.Downloads },
                        onCast = { castRequest = CastRequest(null) },
                        onTransfer = { overlay = Overlay.Transfer(emptyList()) },
                        modifier = m,
                    )
                }
            }
        }
    }

    if (showTasks) TasksSheet(onDismiss = { showTasks = false })
    castRequest?.let { req -> CastSheet(req.entry, onDismiss = { castRequest = null }) }
    // Host key / certificate questions can come from any screen that touches a server.
    TrustDialog()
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
