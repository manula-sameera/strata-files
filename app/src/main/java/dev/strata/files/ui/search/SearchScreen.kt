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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import dev.strata.files.vfs.SearchQuery
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val filters = listOf(
    "Images" to FileCategory.IMAGE, "Videos" to FileCategory.VIDEO, "Audio" to FileCategory.AUDIO,
    "Documents" to FileCategory.DOCUMENT, "PDF" to FileCategory.PDF, "Archives" to FileCategory.ARCHIVE,
    "APKs" to FileCategory.APK, "Text" to FileCategory.TEXT,
)

private val sizeFilters: List<Pair<String, Long>> = listOf("> 10 MB" to (10L shl 20), "> 100 MB" to (100L shl 20), "> 1 GB" to (1L shl 30))

@Composable
fun SearchScreen(
    root: VfsPath,
    vm: ExplorerViewModel,
    onBack: () -> Unit,
    onOpenFolder: (VfsPath) -> Unit,
    onOpenFile: (VfsEntry) -> Unit,
    /** Shows the folder holding an item, with the item selected. */
    onReveal: (VfsPath) -> Unit,
    onOpenInNewTab: (VfsPath) -> Unit,
    onOpenAs: (VfsEntry) -> Unit,
    onSendToDevice: (List<VfsPath>) -> Unit,
    initialCategories: Set<FileCategory> = emptySet(),
) {
    val context = LocalContext.current
    val search = context.app.search
    var text by remember { mutableStateOf("") }
    var categories by remember { mutableStateOf(initialCategories) }
    var minSize by remember { mutableStateOf<Long?>(null) }
    var running by remember { mutableStateOf(false) }
    val results = remember { mutableStateListOf<VfsEntry>() }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val settings by context.app.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var selected by remember { mutableStateOf(emptySet<VfsPath>()) }
    var confirmDelete by remember { mutableStateOf<Boolean?>(null) } // value = permanent
    var renaming by remember { mutableStateOf<VfsPath?>(null) }
    var propertiesFor by remember { mutableStateOf<List<VfsEntry>?>(null) }
    var labelsFor by remember { mutableStateOf<List<VfsPath>?>(null) }
    /** Deletes started here, by task id: their items are checked again when the task ends. */
    val deletes = remember { mutableMapOf<Long, suspend () -> Unit>() }
    /** Counts searches, so items of an earlier one are not put back into the results of the next. */
    var searchNo by remember { mutableIntStateOf(0) }
    val chosen = results.filter { it.path in selected }
    val selecting = chosen.isNotEmpty()

    fun say(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    fun toggle(p: VfsPath) { selected = if (p in selected) selected - p else selected + p }
    fun show(entries: List<VfsEntry>) { results.clear(); results.addAll(entries) }

    /** Drops the [items] (found by search [from]) that are gone from the results and puts back those an undo restored. */
    suspend fun recheck(items: List<VfsEntry>, from: Int) {
        val gone = withContext(Dispatchers.IO) {
            // An item that can't be checked (server out of reach) counts as still there.
            items.filter { e -> runCatching { context.app.vfs.provider(e.path).stat(e.path) == null }.getOrDefault(false) }
        }.mapTo(HashSet()) { it.path }
        val listed = results.mapTo(HashSet()) { it.path }
        val restored = if (from == searchNo) items.filter { it.path !in gone && it.path !in listed } else emptyList()
        show(results.toList().without(gone) + restored)
        selected = selected - gone
    }

    /** Runs [action] on local copies: network files are downloaded to the cache first. */
    fun withLocal(action: (List<VfsPath>) -> Unit) {
        val files = chosen.filterNot { it.isDirectory }
        selected = emptySet()
        when {
            files.isEmpty() -> say("Folders can't be shared directly")
            files.any { PathNames.needsLocalCopy(it.path) } -> vm.fetchToCache(files, action)
            else -> action(files.map { it.path })
        }
    }

    fun toClipboard(cut: Boolean) {
        val items = chosen.topmost()
        vm.clipPaths(items.map { it.path }, from = items.commonFolder() ?: root, cut = cut)
        selected = emptySet()
        say("${if (cut) "Ready to move" else "Copied"}. Open a folder to paste")
    }

    BackHandler(enabled = selecting) { selected = emptySet() }
    // The keyboard would cover the toolbar.
    LaunchedEffect(selecting) { if (selecting) focusManager.clearFocus() }
    LaunchedEffect(Unit) {
        context.app.tasks.finished.collect { task -> deletes.remove(task.id)?.invoke() }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(text, categories, minSize) {
        searchNo++
        results.clear()
        selected = emptySet()
        if (text.isBlank() && categories.isEmpty() && minSize == null) return@LaunchedEffect
        delay(250) // debounce typing
        running = true
        try {
            // Items on the Hidden list (Tools › Hidden), and everything inside a hidden folder, stay out of results.
            val hidden = context.app.settings.settings.first().hiddenPaths.toSet()
            search.search(root, SearchQuery(text = text.trim(), categories = categories, minSize = minSize))
                .filter { e -> hidden.isEmpty() || generateSequence(e.path) { it.parent }.none { it.toString() in hidden } }
                .flowOn(Dispatchers.IO)
                .collect { if (results.size < 2000) results.add(it) }
        } finally {
            running = false
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        if (selecting) Box(Modifier.height(88.dp), contentAlignment = Alignment.Center) {
            SelectionBar(
                count = chosen.size,
                bytes = chosen.filterNot { it.isDirectory }.sumOf { it.size },
                onClose = { selected = emptySet() },
                onSelectAll = { selected = results.mapTo(HashSet()) { it.path } },
                onInvert = { selected = results.mapTo(HashSet()) { it.path } - selected },
            )
        } else Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.padding(16.dp).fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                TextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("Search in ${root.name} (use * and ?)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                if (text.isNotEmpty()) IconButton(onClick = { text = "" }) { Icon(Icons.Default.Close, "Clear") }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            filters.forEach { (label, cat) ->
                FilterChip(selected = cat in categories, onClick = { categories = if (cat in categories) categories - cat else categories + cat }, label = { Text(label) })
            }
            sizeFilters.forEach { (label, bytes) ->
                FilterChip(selected = minSize == bytes, onClick = { minSize = if (minSize == bytes) null else bytes }, label = { Text(label) })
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
        LazyColumn(contentPadding = PaddingValues(bottom = if (selecting) 128.dp else 48.dp)) {
            items(results, key = { it.path.toString() }) { e ->
                SimpleEntryRow(
                    entry = e,
                    subtitle = "${context.entryMeta(e)} · ${e.path.parent?.path.orEmpty()}",
                    selected = e.path in selected,
                    onLongClick = { toggle(e.path) },
                    onClick = {
                        when {
                            selecting -> toggle(e.path)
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
            onLabels = if (inArchive) null else ({ labelsFor = chosen.map { it.path }; selected = emptySet() }),
            onProperties = { propertiesFor = chosen },
            onBookmark = { single?.let { vm.toggleBookmark(it.path) }; selected = emptySet() },
            onNewTab = { single?.let { onOpenInNewTab(it.path) } },
            onPinShortcut = {
                single?.let { if (!Shortcuts.pinFolder(context, it.path, it.name)) say("Your launcher doesn't support shortcuts") }
                selected = emptySet()
            },
            onOpenAs = if (inArchive) null else ({ single?.let { selected = emptySet(); onOpenAs(it) } }),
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
                selected = emptySet()
                val covered = results.filter { r -> items.any { i -> generateSequence(r.path) { it.parent }.any { it == i.path } } }
                val from = searchNo
                val id = vm.delete(items.map { it.path }, items, permanent, onUndo = { scope.launch { recheck(covered, from) } })
                deletes[id] = { recheck(covered, from) }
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
                selected = emptySet()
                vm.renameListed(path, name) { r ->
                    r.onSuccess { show(results.toList().renamed(path, it)) }
                        .onFailure { say("Rename failed: ${it.message}") }
                }
            },
        )
    }
    propertiesFor?.let { PropertiesSheet(entries = it, onDismiss = { propertiesFor = null }) }
    labelsFor?.let { LabelSheet(it, onDismiss = { labelsFor = null }) }
}
