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
import dev.strata.files.ui.drawer.StrataDrawer
import dev.strata.files.ui.explorer.ExplorerScreen
import dev.strata.files.ui.explorer.ExplorerViewModel
import dev.strata.files.ui.network.NetworkScreen
import dev.strata.files.ui.recent.RecentScreen
import dev.strata.files.ui.search.SearchScreen
import dev.strata.files.ui.settings.SettingsScreen
import dev.strata.files.ui.tasks.TasksSheet
import dev.strata.files.ui.tools.ToolsScreen
import dev.strata.files.ui.trash.TrashScreen
import dev.strata.files.util.FileOpener
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.launch

private enum class Section(val label: Int, val icon: ImageVector) {
    BROWSE(R.string.nav_browse, Icons.Default.Folder),
    RECENT(R.string.nav_recent, Icons.Default.History),
    NETWORK(R.string.nav_network, Icons.Default.Wifi),
    TOOLS(R.string.nav_tools, Icons.Default.Build),
}

/** Full-screen pages stacked over the sections. */
private sealed interface Overlay {
    data class Search(val root: VfsPath) : Overlay
    data object Trash : Overlay
    data object Settings : Overlay
}

@Composable
fun StrataRoot(showTasksOnStart: Boolean) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(StorageAccess.hasFullAccess(context)) }
    LifecycleResumeEffect(Unit) {
        granted = StorageAccess.hasFullAccess(context)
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
    var showTasks by rememberSaveable { mutableStateOf(showTasksOnStart) }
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

    fun openFile(e: VfsEntry) = FileOpener.open(context, e.path)

    BackHandler(enabled = overlay != null) { overlay = null }
    BackHandler(enabled = overlay == null && section != Section.BROWSE) { section = Section.BROWSE }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = overlay == null && section == Section.BROWSE,
        drawerContent = {
            StrataDrawer(
                current = explorerState.tab.dir,
                bookmarks = explorerState.settings.bookmarks,
                onOpen = ::browse,
                onTrash = { overlay = Overlay.Trash; scope.launch { drawer.close() } },
                onSettings = { overlay = Overlay.Settings; scope.launch { drawer.close() } },
            )
        },
    ) {
        when (val o = overlay) {
            is Overlay.Search -> SearchScreen(o.root, onBack = { overlay = null }, onOpenFolder = ::browse, onOpenFile = ::openFile)
            Overlay.Trash -> TrashScreen(onBack = { overlay = null })
            Overlay.Settings -> SettingsScreen(onBack = { overlay = null })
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
                        onOpenFile = ::openFile,
                        modifier = m,
                    )
                    Section.RECENT -> RecentScreen(onOpenFolder = ::browse, onOpenFile = ::openFile, modifier = m)
                    Section.NETWORK -> NetworkScreen(modifier = m)
                    Section.TOOLS -> ToolsScreen(
                        onTrash = { overlay = Overlay.Trash },
                        onSearch = { overlay = Overlay.Search(explorerState.tab.dir) },
                        onTasks = { showTasks = true },
                        onSettings = { overlay = Overlay.Settings },
                        modifier = m,
                    )
                }
            }
        }
    }

    if (showTasks) TasksSheet(onDismiss = { showTasks = false })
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
