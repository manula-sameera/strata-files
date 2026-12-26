package dev.strata.files.ui.explorer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.strata.files.R
import dev.strata.files.data.ViewMode
import dev.strata.files.root.RootFileSystem
import dev.strata.files.ui.components.EntryGridCell
import dev.strata.files.ui.components.EntryRow
import dev.strata.files.ui.components.gridCellWidth
import dev.strata.files.ui.components.rememberFolderBadge
import dev.strata.files.ui.components.size
import dev.strata.files.ui.main.Tab
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath

/**
 * Where each folder was scrolled to, per tab, so going back up to a parent lands where you left it.
 * Kept by the view model for the session; positions are (first visible item, its offset).
 */
class ScrollMemory {
    private val map = HashMap<String, Pair<Int, Int>>()
    private fun key(tabId: Long, dir: VfsPath) = "$tabId|$dir"
    fun get(tabId: Long, dir: VfsPath): Pair<Int, Int> = map[key(tabId, dir)] ?: (0 to 0)
    fun put(tabId: Long, dir: VfsPath, position: Pair<Int, Int>) { map[key(tabId, dir)] = position }
    /** Forgets a closed tab's positions. */
    fun dropTab(tabId: Long) { map.keys.removeAll { it.startsWith("$tabId|") } }
}

/** One FOLDER tab in the pager: breadcrumb and the folder's entries, in its own sort and layout. */
@Composable
internal fun FolderPage(
    tab: Tab,
    state: ExplorerState,
    onOpen: (VfsPath) -> Unit,
    onClick: (VfsEntry) -> Unit,
    onLongClick: (VfsEntry) -> Unit,
    scrollMemory: ScrollMemory,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val visible = state.visibleOf(tab)
    Column(modifier.fillMaxSize()) {
        PathBar(
            dir = tab.dir,
            summary = run {
                val bytes = visible.filterNot { it.isDirectory }.sumOf { it.size }
                "${visible.size} items" + if (bytes > 0) " · ${context.size(bytes)}" else ""
            },
            onOpen = onOpen,
        )
        Surface(
            modifier = Modifier.padding(horizontal = 12.dp).fillMaxSize(),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            EntryArea(
                tab = tab,
                visible = visible,
                viewMode = state.settings.viewModeFor(tab.dir.toString()),
                selection = state.selection,
                thumbnails = state.settings.thumbnails,
                folderApps = state.settings.folderApps,
                scrollMemory = scrollMemory,
                onClick = onClick,
                onLongClick = onLongClick,
                // Only offered: the root explorer opens when the user asks for it, and only with root turned on.
                onOpenAsRoot = RootFileSystem.asRoot(tab.dir)?.takeIf { state.settings.rootEnabled && tab.noAccess }?.let { dir -> { onOpen(dir) } },
            )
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

@Composable
private fun EntryArea(
    tab: Tab,
    visible: List<VfsEntry>,
    viewMode: ViewMode,
    selection: Set<VfsPath>,
    thumbnails: Boolean,
    folderApps: Map<String, String>,
    scrollMemory: ScrollMemory,
    onClick: (VfsEntry) -> Unit,
    onLongClick: (VfsEntry) -> Unit,
    onOpenAsRoot: (() -> Unit)?,
) {
    val loading = rememberUpdatedState(tab.loading)
    val background = MaterialTheme.colorScheme.surfaceContainerLowest
    Box(Modifier.fillMaxSize()) {
        when {
            tab.loading && tab.entries.isEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            tab.error != null -> Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(tab.error, textAlign = TextAlign.Center)
                if (onOpenAsRoot != null) FilledTonalButton(onClick = onOpenAsRoot) { Text("Open as root") }
            }
            visible.isEmpty() -> Text(stringResource(R.string.empty_folder), Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
            viewMode.isGrid -> key(tab.id, tab.dir) {
                val (index, offset) = scrollMemory.get(tab.id, tab.dir)
                val grid = rememberLazyGridState(index, offset)
                LaunchedEffect(grid) {
                    // Not while (re)loading: a list clamped against a partial listing must not overwrite the position.
                    snapshotFlow { Triple(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset, loading.value) }
                        .collect { (i, o, busy) -> if (!busy) scrollMemory.put(tab.id, tab.dir, i to o) }
                }
                LazyVerticalGrid(
                    state = grid,
                    columns = GridCells.Adaptive(gridCellWidth(viewMode.size)),
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 112.dp),
                ) {
                    items(visible, key = { it.path.toString() }) { e ->
                        EntryGridCell(
                            e, viewMode.size, e.path in selection, thumbnails, rememberFolderBadge(e, folderApps),
                            background, { onClick(e) }, { onLongClick(e) },
                        )
                    }
                }
            }
            else -> key(tab.id, tab.dir) {
                val (index, offset) = scrollMemory.get(tab.id, tab.dir)
                val list = rememberLazyListState(index, offset)
                LaunchedEffect(list) {
                    snapshotFlow { Triple(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, loading.value) }
                        .collect { (i, o, busy) -> if (!busy) scrollMemory.put(tab.id, tab.dir, i to o) }
                }
                LazyColumn(state = list, contentPadding = PaddingValues(top = 4.dp, bottom = 112.dp)) {
                    items(visible, key = { it.path.toString() }) { e ->
                        EntryRow(
                            e, viewMode, e.path in selection, thumbnails, rememberFolderBadge(e, folderApps),
                            background, { onClick(e) }, { onLongClick(e) },
                        )
                    }
                }
            }
        }
    }
}
