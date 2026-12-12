package dev.strata.files.ui.analyzer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import android.os.StatFs
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.analysis.AnalysisState
import dev.strata.files.analyzer.JunkKind
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.storage.StorageRoots
import dev.strata.files.data.AppSettings
import dev.strata.files.tasks.startDelete
import dev.strata.files.ui.components.SimpleEntryRow
import dev.strata.files.ui.components.relativeDate
import dev.strata.files.ui.components.size
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath

enum class AnalyzerView { SUMMARY, LARGE, DUPLICATES, JUNK, NEW, REVIEW, ALL_FILES }

/** One deletable line in a detail list. */
private data class Item(val entry: VfsEntry, val bytes: Long, val note: String, val group: String? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnalyzerScreen(
    root: VfsPath,
    ui: AnalyzerUi,
    onBack: () -> Unit,
    onOpenFolder: (VfsPath) -> Unit,
    onOpenFile: (VfsEntry) -> Unit = {},
    onMove: (List<VfsPath>, VfsPath) -> Unit = { _, _ -> },
    /** Told whether rows are selected, so the tab pager can stop swiping meanwhile. */
    onSelectionActive: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val c = context.app
    val state by c.analysis.state.collectAsStateWithLifecycle()
    val tasks by c.tasks.tasks.collectAsStateWithLifecycle()
    val settings by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    val view = ui.view

    LaunchedEffect(root) {
        if (ui.root != root) ui.reset(root)
        val s = c.analysis.state.value
        if (s.root != root || (s.report == null && s.taskId == null)) c.analysis.scan(root)
    }
    BackHandler(enabled = view != AnalyzerView.SUMMARY) { ui.view = AnalyzerView.SUMMARY }

    val running = tasks.firstOrNull { it.id == state.taskId && it.active }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(view.title(), fontWeight = FontWeight.SemiBold)
                        Text(subtitle(context, state, root), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (view == AnalyzerView.SUMMARY) onBack() else ui.view = AnalyzerView.SUMMARY }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
                actions = { IconButton(onClick = { c.analysis.scan(root) }, enabled = running == null) { Icon(Icons.Default.Refresh, "Rescan") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (running != null || state.taskId != null) {
                val p = running?.progress
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val hashing = p != null && p.bytesTotal > 0
                        Text(if (hashing) "Looking for duplicates…" else "Scanning ${p?.filesDone ?: 0} files · ${context.size(p?.bytesDone ?: 0)}", style = MaterialTheme.typography.titleSmall)
                        if (hashing) LinearProgressIndicator(progress = { p.fraction }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(p?.currentName.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            TextButton(onClick = c.analysis::cancel) { Text("Cancel") }
                        }
                    }
                }
            }
            val report = state.report
            when {
                report == null && state.error != null -> Message(state.error!!, onRetry = { c.analysis.scan(root) })
                report == null -> Unit
                view == AnalyzerView.ALL_FILES -> {
                    val volume = remember(root) {
                        if (root.scheme != VfsPath.SCHEME_FILE) null
                        else runCatching { StorageRoots.rootOf(context, root)?.path?.path?.let { StatFs(it) } }.getOrNull()
                    }
                    AllFilesView(
                        tree = report.tree,
                        ui = ui,
                        hidden = state.hidden,
                        volumeUsed = volume?.let { it.totalBytes - it.availableBytes } ?: 0L,
                        volumeFree = volume?.availableBytes ?: 0L,
                        onOpenFile = onOpenFile,
                        onDelete = { entries -> c.analysis.track(c.startDelete(entries.map { it.path }, useTrash = settings.useTrash), entries) },
                        useTrash = settings.useTrash && root.scheme == VfsPath.SCHEME_FILE,
                        folderApps = settings.folderApps,
                        onMove = onMove,
                        onSelectionActive = onSelectionActive,
                    )
                }
                view == AnalyzerView.SUMMARY -> Summary(state, onView = { ui.view = it }, onOpenFolder = onOpenFolder)
                else -> DetailList(
                    items = itemsFor(context, state, view),
                    listState = ui.detailScroll.getOrPut(view) { LazyListState() },
                    groupedPreselect = view == AnalyzerView.DUPLICATES || view == AnalyzerView.REVIEW,
                    useTrash = settings.useTrash && root.scheme == VfsPath.SCHEME_FILE,
                    // Rows stay hidden while the delete runs; the report drops what is really gone when it ends.
                    onDelete = { entries -> c.analysis.track(c.startDelete(entries.map { it.path }, useTrash = settings.useTrash), entries) },
                    emptyText = if (view == AnalyzerView.DUPLICATES && state.duplicates == null) "Still comparing files…" else "Nothing here",
                    onSelectionActive = onSelectionActive,
                )
            }
        }
    }
}

@Composable
private fun AnalyzerView.title() = when (this) {
    AnalyzerView.SUMMARY -> "Storage analysis"
    AnalyzerView.LARGE -> "Large files"
    AnalyzerView.DUPLICATES -> "Duplicates"
    AnalyzerView.JUNK -> "Junk"
    AnalyzerView.NEW -> "New this week"
    AnalyzerView.REVIEW -> "Review"
    AnalyzerView.ALL_FILES -> stringResource(R.string.analyzer_all_files)
}

private fun subtitle(context: android.content.Context, s: AnalysisState, root: VfsPath): String {
    val r = s.report ?: return PathNames.name(root)
    return "${PathNames.name(root)} · scanned ${context.relativeDate(r.scannedAt).replaceFirstChar { it.lowercase() }} · ${"%,d".format(r.totalFiles)} files"
}

@Composable
private fun Message(text: String, onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        OutlinedButton(onClick = onRetry) { Text("Scan again") }
    }
}

@Composable
private fun Summary(s: AnalysisState, onView: (AnalyzerView) -> Unit, onOpenFolder: (VfsPath) -> Unit) {
    val context = LocalContext.current
    val r = s.report ?: return
    val tints = LocalTypeTints.current
    val dupBytes = s.duplicates?.sumOf { it.reclaimableBytes }
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("You can free up to", style = MaterialTheme.typography.bodyMedium)
                        Text(context.size(r.junkBytes + (dupBytes ?: 0)), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        Text("Nothing is deleted without a review step", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = { onView(AnalyzerView.REVIEW) }) { Text("Review all") }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Card("Large files", "${r.largeFileCount} files over 100 MB", context.size(r.largeFileBytes), Icons.Default.BarChart, FileCategory.VIDEO, Modifier.weight(1f)) { onView(AnalyzerView.LARGE) }
                    Card(
                        "Duplicates",
                        s.duplicates?.let { "${it.size} groups, same SHA-256" } ?: "Comparing files…",
                        dupBytes?.let { context.size(it) } ?: "…",
                        Icons.Default.ContentCopy, FileCategory.DOCUMENT, Modifier.weight(1f),
                    ) { onView(AnalyzerView.DUPLICATES) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Card("Junk", "Caches, empty folders, old APKs", context.size(r.junkBytes), Icons.Default.CleaningServices, FileCategory.CODE, Modifier.weight(1f)) { onView(AnalyzerView.JUNK) }
                    Card("New this week", "${r.newFiles.size} files", context.size(r.newFileBytes), Icons.Default.Schedule, FileCategory.AUDIO, Modifier.weight(1f)) { onView(AnalyzerView.NEW) }
                }
            }
        }
        item {
            Card(stringResource(R.string.analyzer_all_files), stringResource(R.string.analyzer_all_files_meta), context.size(r.tree.bytes), Icons.Default.Folder, FileCategory.FOLDER, Modifier.fillMaxWidth()) { onView(AnalyzerView.ALL_FILES) }
        }
        if (r.biggestFolders.isNotEmpty()) item {
            val max = r.biggestFolders.first().bytes.coerceAtLeast(1)
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("Biggest folders", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Text("tap to open", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    r.biggestFolders.forEach { f ->
                        Column(Modifier.fillMaxWidth().clickable { onOpenFolder(f.path) }.padding(vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row {
                                Text(f.path.path.removePrefix(r.root.path).trimStart('/').ifEmpty { f.path.name }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f))
                                Text(context.size(f.bytes), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                Box(Modifier.fillMaxWidth(f.bytes.toFloat() / max).height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.primary))
                            }
                        }
                    }
                }
            }
        }
        if (r.unreadableFolders > 0) item {
            Text("${r.unreadableFolders} folders could not be read and are not counted.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
        }
    }
}

@Composable
private fun Card(label: String, meta: String, size: String, icon: ImageVector, tintOf: FileCategory, modifier: Modifier, onClick: () -> Unit) {
    val tint = LocalTypeTints.current[tintOf]
    Surface(onClick = onClick, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = modifier) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(tint.container), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint.content, modifier = Modifier.size(18.dp))
            }
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(size, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = tint.content)
        }
    }
}

private fun JunkKind.label() = when (this) {
    JunkKind.EMPTY_FOLDER -> "Empty folder"
    JunkKind.CACHE -> "App cache"
    JunkKind.THUMBNAILS -> "Thumbnails"
    JunkKind.APK -> "Installer (APK)"
    JunkKind.TEMP -> "Temporary file"
}

private fun itemsFor(context: android.content.Context, s: AnalysisState, view: AnalyzerView): List<Item> {
    val r = s.report ?: return emptyList()
    fun shown(e: VfsEntry) = e.path !in s.hidden
    fun where(e: VfsEntry) = e.path.parent?.path?.removePrefix(r.root.path)?.trimStart('/')?.ifEmpty { "/" } ?: ""
    val junk = r.junk.filter { shown(it.entry) }.map { Item(it.entry, it.bytes, "${it.kind.label()} · ${where(it.entry)}") }
    val dups = s.duplicates.orEmpty().map { g -> g.copy(files = g.files.filter(::shown)) }.filter { it.files.size > 1 }.flatMapIndexed { i, g ->
        g.files.map { Item(it, g.size, "${context.relativeDate(it.lastModified)} · ${where(it)}", group = "${g.files.size} copies · ${context.size(g.size)} each#$i") }
    }
    return when (view) {
        AnalyzerView.LARGE -> r.largestFiles.filter(::shown).map { Item(it, it.size, where(it)) }
        AnalyzerView.NEW -> r.newFiles.filter(::shown).map { Item(it, it.size, "${context.relativeDate(it.lastModified)} · ${where(it)}") }
        AnalyzerView.JUNK -> junk
        AnalyzerView.DUPLICATES -> dups
        AnalyzerView.REVIEW -> junk.map { it.copy(group = "Junk#j") } + dups
        AnalyzerView.SUMMARY, AnalyzerView.ALL_FILES -> emptyList()
    }
}

@Composable
private fun DetailList(
    items: List<Item>,
    listState: LazyListState,
    groupedPreselect: Boolean,
    useTrash: Boolean,
    onDelete: (List<VfsEntry>) -> Unit,
    emptyText: String,
    onSelectionActive: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    // Duplicates and the review list start with every copy but the oldest of each group selected.
    val preselected = remember(items) {
        if (!groupedPreselect) emptySet()
        else items.groupBy { it.group }.flatMap { (g, list) ->
            if (g == null || g.startsWith("Junk")) list.map { it.entry.path } else list.sortedBy { it.entry.lastModified }.drop(1).map { it.entry.path }
        }.toSet()
    }
    var selected by remember(items) { mutableStateOf(preselected) }
    var confirm by remember { mutableStateOf(false) }
    // The suggested selection doesn't stop tab swiping; only one the user has changed does.
    val selecting = selected != preselected && items.any { it.entry.path in selected }
    LaunchedEffect(selecting) { onSelectionActive(selecting) }
    DisposableEffect(Unit) { onDispose { onSelectionActive(false) } }
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(emptyText, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        return
    }
    val chosen = items.filter { it.entry.path in selected }.distinctBy { it.entry.path }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
            var lastGroup: String? = null
            items.forEach { it ->
                if (it.group != null && it.group != lastGroup) {
                    lastGroup = it.group
                    val header = it.group.substringBefore('#')
                    item(key = "h:${it.group}") {
                        Text(header, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 2.dp))
                    }
                }
                item(key = "${it.group}:${it.entry.path}") {
                    val on = it.entry.path in selected
                    SimpleEntryRow(
                        entry = it.entry,
                        subtitle = "${context.size(it.bytes)} · ${it.note}",
                        onClick = { selected = if (on) selected - it.entry.path else selected + it.entry.path },
                    ) { Checkbox(checked = on, onCheckedChange = { v -> selected = if (v) selected + it.entry.path else selected - it.entry.path }) }
                }
            }
        }
        if (chosen.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp).fillMaxWidth(),
            ) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${chosen.size} selected · ${context.size(chosen.sumOf { it.bytes })}",
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.weight(1f).padding(start = 10.dp),
                    )
                    TextButton(onClick = { selected = emptySet() }) { Text("Clear", color = MaterialTheme.colorScheme.inversePrimary) }
                    Spacer(Modifier.size(4.dp))
                    Surface(onClick = { confirm = true }, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Text("Delete", color = MaterialTheme.colorScheme.onErrorContainer, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                    }
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete ${chosen.size} item${if (chosen.size == 1) "" else "s"}?") },
            text = { Text(if (useTrash) "They go to the recycle bin, where you can restore them." else "This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    onDelete(chosen.map { it.entry })
                    selected = emptySet()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}
