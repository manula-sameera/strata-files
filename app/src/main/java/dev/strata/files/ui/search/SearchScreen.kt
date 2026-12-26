package dev.strata.files.ui.search

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.data.AppSettings
import dev.strata.files.ui.explorer.DeleteDialog
import dev.strata.files.ui.explorer.ExplorerViewModel
import dev.strata.files.ui.explorer.NameInputDialog
import dev.strata.files.ui.explorer.SelectionBar
import dev.strata.files.ui.explorer.SelectionToolbar
import dev.strata.files.ui.labels.LabelSheet
import dev.strata.files.ui.properties.PropertiesSheet
import dev.strata.files.util.FileOpener
import dev.strata.files.util.PathNames
import dev.strata.files.util.Shortcuts
import dev.strata.files.ui.components.SimpleEntryRow
import dev.strata.files.ui.components.entryMeta
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath

private val filters = listOf(
    "Images" to FileCategory.IMAGE, "Videos" to FileCategory.VIDEO, "Audio" to FileCategory.AUDIO,
    "Documents" to FileCategory.DOCUMENT, "PDF" to FileCategory.PDF, "Archives" to FileCategory.ARCHIVE,
    "APKs" to FileCategory.APK, "Text" to FileCategory.TEXT,
)

private val sizeFilters: List<Pair<String, Long>> = listOf("> 10 MB" to (10L shl 20), "> 100 MB" to (100L shl 20), "> 1 GB" to (1L shl 30))

@Composable
fun SearchScreen(
    session: SearchSession,
    vm: ExplorerViewModel,
    onBack: () -> Unit,
    onOpenFolder: (VfsPath) -> Unit,
    onOpenFile: (VfsEntry) -> Unit,
    /** Shows the folder holding an item, with the item selected. */
    onReveal: (VfsPath) -> Unit,
    onOpenInNewTab: (VfsPath) -> Unit,
    onOpenAs: (VfsEntry) -> Unit,
    onSendToDevice: (List<VfsPath>) -> Unit,
) {
    val context = LocalContext.current
    val root = session.root
    val results = session.results
    val text = session.text
    val categories = session.categories
    val minSize = session.minSize
    val running = session.running
    val selected = session.selected
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val settings by context.app.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var confirmDelete by remember { mutableStateOf<Boolean?>(null) } // value = permanent
    var renaming by remember { mutableStateOf<VfsPath?>(null) }
    var propertiesFor by remember { mutableStateOf<List<VfsEntry>?>(null) }
    var labelsFor by remember { mutableStateOf<List<VfsPath>?>(null) }
    val chosen = results.filter { it.path in selected }
    val selecting = chosen.isNotEmpty()

    fun say(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    /** Runs [action] on local copies: network files are downloaded to the cache first. */
    fun withLocal(action: (List<VfsPath>) -> Unit) {
        val files = chosen.filterNot { it.isDirectory }
        session.clearSelection()
        when {
            files.isEmpty() -> say("Folders can't be shared directly")
            files.any { PathNames.needsLocalCopy(it.path) } -> vm.fetchToCache(files, action)
            else -> action(files.map { it.path })
        }
    }

    fun toClipboard(cut: Boolean) {
        val items = chosen.topmost()
        vm.clipPaths(items.map { it.path }, from = items.commonFolder() ?: root, cut = cut)
        session.clearSelection()
        say("${if (cut) "Ready to move" else "Copied"}. Open a folder to paste")
    }

    BackHandler(enabled = selecting) { session.clearSelection() }
    // The keyboard would cover the toolbar.
    LaunchedEffect(selecting) { if (selecting) focusManager.clearFocus() }
    LaunchedEffect(session) {
        if (!session.focusRequested) { session.focusRequested = true; focus.requestFocus() }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (selecting) Box(Modifier.height(88.dp), contentAlignment = Alignment.Center) {
            SelectionBar(
                count = chosen.size,
                bytes = chosen.filterNot { it.isDirectory }.sumOf { it.size },
                onClose = { session.clearSelection() },
                onSelectAll = session::selectAll,
                onInvert = session::invertSelection,
            )
        } else Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.padding(16.dp).fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                TextField(
                    value = text,
                    onValueChange = session::changeText,
                    placeholder = { Text("Search in ${root.name} (use * and ?)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                if (text.isNotEmpty()) IconButton(onClick = { session.changeText("") }) { Icon(Icons.Default.Close, "Clear") }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            filters.forEach { (label, cat) ->
                FilterChip(selected = cat in categories, onClick = { session.toggleCategory(cat) }, label = { Text(label) })
            }
            sizeFilters.forEach { (label, bytes) ->
                FilterChip(selected = minSize == bytes, onClick = { session.toggleMinSize(bytes) }, label = { Text(label) })
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Text(
            if (running) "Searching… ${results.size} found" else "${results.size} results",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        LazyColumn(state = session.listState, contentPadding = PaddingValues(bottom = if (selecting) 128.dp else 48.dp)) {
            items(results, key = { it.path.toString() }) { e ->
                SimpleEntryRow(
                    entry = e,
                    subtitle = "${context.entryMeta(e)} · ${e.path.parent?.path.orEmpty()}",
                    selected = e.path in selected,
                    onLongClick = { session.toggle(e.path) },
                    onClick = {
                        when {
                            selecting -> session.toggle(e.path)
                            e.isDirectory -> onOpenFolder(e.path)
                            else -> onOpenFile(e)
                        }
                    },
                ) {
                    if (!selecting) IconButton(onClick = { onReveal(e.path) }) {
                        Icon(Icons.Default.FolderOpen, stringResource(R.string.open_file_location), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (selecting) {
        val single = chosen.singleOrNull()
        val inArchive = root.scheme == ArchiveFileSystem.SCHEME
        SelectionToolbar(
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp),
            single = single,
            onCopy = { toClipboard(cut = false) },
            onMove = { toClipboard(cut = true) },
            onShare = { withLocal { FileOpener.share(context, it) } },
            onBluetooth = { withLocal { FileOpener.sendViaBluetooth(context, it) } },
            onSendToDevice = if (chosen.all { it.path.scheme == VfsPath.SCHEME_FILE }) ({ onSendToDevice(chosen.topmost().map { it.path }) }) else null,
            // No recycle bin on a server: confirm a permanent delete instead.
            onTrash = { confirmDelete = chosen.any { it.path.scheme != VfsPath.SCHEME_FILE } },
            onDeleteForever = { confirmDelete = true },
            onRename = { renaming = single?.path },
            onLabels = if (inArchive) null else ({ labelsFor = chosen.map { it.path }; session.clearSelection() }),
            onProperties = { propertiesFor = chosen },
            onBookmark = { single?.let { vm.toggleBookmark(it.path) }; session.clearSelection() },
            onNewTab = { single?.let { onOpenInNewTab(it.path) } },
            onPinShortcut = {
                single?.let { if (!Shortcuts.pinFolder(context, it.path, it.name)) say("Your launcher doesn't support shortcuts") }
                session.clearSelection()
            },
            onOpenAs = if (inArchive) null else ({ single?.let { session.clearSelection(); onOpenAs(it) } }),
            onOpenLocation = single?.let { e -> { onReveal(e.path) } },
            // These write next to their source, and results come from many folders: they stay in the folder view.
            canExtract = false,
            onExtractHere = {},
            onExtractToFolder = {},
            onCompress = null,
            readOnly = inArchive,
        )
    }
    }

    confirmDelete?.let { permanent ->
        val items = chosen.topmost()
        DeleteDialog(
            count = items.size,
            trash = !permanent && settings.useTrash,
            onDismiss = { confirmDelete = null },
            onConfirm = {
                confirmDelete = null
                session.delete(items) { onUndo -> vm.delete(items.map { it.path }, items, permanent, onUndo) }
            },
        )
    }
    renaming?.let { path ->
        NameInputDialog(
            title = stringResource(R.string.rename),
            initial = path.name,
            onDismiss = { renaming = null },
            onConfirm = { name ->
                renaming = null
                session.clearSelection()
                vm.renameListed(path, name) { r ->
                    r.onSuccess { session.renamed(path, it) }
                        .onFailure { say("Rename failed: ${it.message}") }
                }
            },
        )
    }
    propertiesFor?.let { PropertiesSheet(entries = it, onDismiss = { propertiesFor = null }) }
    labelsFor?.let { LabelSheet(it, onDismiss = { labelsFor = null }) }
}
