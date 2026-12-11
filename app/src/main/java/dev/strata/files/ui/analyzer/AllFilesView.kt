package dev.strata.files.ui.analyzer

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.tasks.TaskState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.strata.files.R
import dev.strata.files.analyzer.FolderNode
import dev.strata.files.analyzer.find
import dev.strata.files.app
import dev.strata.files.tasks.startDelete
import dev.strata.files.ui.components.FileTile
import dev.strata.files.ui.components.rememberFolderBadge
import dev.strata.files.ui.components.size
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.FileTypes
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One line of the list: a subfolder from the scan tree or a file listed from disk. */
private data class Line(val entry: VfsEntry, val bytes: Long, val files: Int, val folders: Int)

@StringRes
private fun FileCategory.kindLabel(): Int = when (this) {
    FileCategory.IMAGE -> R.string.file_kind_image
    FileCategory.AUDIO -> R.string.file_kind_audio
    FileCategory.VIDEO -> R.string.file_kind_video
    FileCategory.TEXT -> R.string.file_kind_text
    FileCategory.CODE -> R.string.file_kind_code
    FileCategory.DOCUMENT -> R.string.file_kind_document
    FileCategory.PDF -> R.string.file_kind_pdf
    FileCategory.ARCHIVE -> R.string.file_kind_archive
    FileCategory.APK -> R.string.file_kind_apk
    else -> R.string.file_kind_other
}

/**
 * Drill-down through the scan's folder tree. Folders come from [tree]; the files of the open folder are listed from
 * disk when it opens (the tree holds no files, to keep memory low). [onDeleted] runs after a delete was started so
 * the caller can prune the report; [onMove] receives the selected paths and the folder they came from.
 */
@Composable
fun AllFilesView(
    tree: FolderNode,
    volumeUsed: Long,
    volumeFree: Long,
    onOpenFile: (VfsEntry) -> Unit,
    onDeleted: (List<VfsEntry>) -> Unit,
    useTrash: Boolean,
    folderApps: Map<String, String>,
    onMove: (List<VfsPath>, VfsPath) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val c = context.app
    var current by remember { mutableStateOf(tree.path) }
    var selected by remember { mutableStateOf(emptySet<VfsPath>()) }
    var confirm by remember { mutableStateOf(false) }
    // Files being deleted stay hidden while their task runs; they come back if it fails or is cancelled.
    var gone by remember { mutableStateOf(emptySet<VfsPath>()) }
    var pending by remember { mutableStateOf(emptyMap<Long, List<VfsEntry>>()) }
    val tasks by c.tasks.tasks.collectAsStateWithLifecycle()
    LaunchedEffect(tasks) {
        pending.forEach { (id, entries) ->
            when (tasks.firstOrNull { it.id == id }?.state) {
                TaskState.DONE -> { onDeleted(entries); pending = pending - id }
                TaskState.FAILED, TaskState.CANCELLED -> { gone = gone - entries.map { it.path }.toSet(); pending = pending - id }
                else -> Unit
            }
        }
    }
    // One list state per level so going back up lands where the user left.
    val scrollStates = remember { HashMap<VfsPath, LazyListState>() }

    // A folder that vanished (deleted or pruned) falls back to its closest surviving ancestor.
    fun survivor(): FolderNode {
        var p: VfsPath? = current
        while (p != null) { tree.find(p)?.let { return it }; p = p.parent }
        return tree
    }
    val found = tree.find(current)
    val open: FolderNode = found ?: survivor()
    fun go(p: VfsPath) { current = p; selected = emptySet() }
    LaunchedEffect(found == null, current) { if (found == null) go(open.path) }
    val atRoot = open.path == tree.path

    BackHandler(enabled = selected.isNotEmpty() || !atRoot) {
        if (selected.isNotEmpty()) selected = emptySet()
        else open.path.parent?.let(::go)
    }

    val files by produceState(emptyList<VfsEntry>(), open.path, open.files, open.bytes) {
        value = withContext(Dispatchers.IO) {
            runCatching { c.vfs.list(open.path).filter { !it.isDirectory } }.getOrDefault(emptyList())
        }
    }
    val lines = remember(open, files, gone) {
        val folders = open.children.map { Line(VfsEntry(it.path, true, it.bytes, 0), it.bytes, it.files, it.folders) }
        (folders + files.filter { it.path !in gone }.map { Line(it, it.size, 0, 0) }).sortedByDescending { it.bytes }
    }
    val chosen = lines.filter { it.entry.path in selected }
    val listState = scrollStates.getOrPut(open.path) { LazyListState() }
    val rootBytes = tree.bytes.coerceAtLeast(1)

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Crumbs(tree, open, onPick = ::go)
            SpaceBar(open.bytes, volumeUsed, volumeFree)
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.padding(horizontal = 12.dp).weight(1f).fillMaxWidth(),
            ) {
                if (lines.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.analyzer_empty_folder), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
                        items(lines, key = { it.entry.path.toString() }) { line ->
                            val on = line.entry.path in selected
                            fun toggle() { selected = if (on) selected - line.entry.path else selected + line.entry.path }
                            LineRow(
                                line = line,
                                share = line.bytes.toFloat() / rootBytes,
                                selected = on,
                                folderApps = folderApps,
                                onClick = {
                                    when {
                                        selected.isNotEmpty() -> toggle()
                                        line.entry.isDirectory -> go(line.entry.path)
                                        else -> onOpenFile(line.entry)
                                    }
                                },
                                onLongClick = ::toggle,
                                onCheck = ::toggle,
                            )
                        }
                    }
                }
            }
        }
        if (chosen.isNotEmpty()) {
            val freed = chosen.sumOf { it.bytes }
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp).fillMaxWidth(),
            ) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(stringResource(R.string.analyzer_selected, chosen.size), color = MaterialTheme.colorScheme.inverseOnSurface, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.analyzer_to_free, context.size(freed)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.inverseOnSurface)
                    }
                    TextButton(onClick = {
                        onMove(chosen.map { it.entry.path }, open.path)
                        selected = emptySet()
                        Toast.makeText(context, R.string.analyzer_moved_to_clipboard, Toast.LENGTH_SHORT).show()
                    }) { Text(stringResource(R.string.analyzer_move), color = MaterialTheme.colorScheme.inversePrimary) }
                    Surface(onClick = { confirm = true }, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Text(stringResource(R.string.analyzer_delete), color = MaterialTheme.colorScheme.onErrorContainer, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                    }
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(pluralStringResource(R.plurals.analyzer_delete_title, chosen.size, chosen.size)) },
            text = { Text(stringResource(if (useTrash) R.string.analyzer_delete_trash else R.string.analyzer_delete_permanent)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    val entries = chosen.map { it.entry }
                    val id = c.startDelete(entries.map { it.path }, useTrash = useTrash)
                    gone = gone + entries.map { it.path }
                    pending = pending + (id to entries)
                    selected = emptySet()
                }) { Text(stringResource(R.string.analyzer_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.analyzer_cancel)) } },
        )
    }
}

@Composable
private fun Crumbs(tree: FolderNode, open: FolderNode, onPick: (VfsPath) -> Unit) {
    // Root first, then every folder down to the open one.
    val trail = remember(tree.path, open.path) {
        generateSequence(open.path) { if (it == tree.path) null else it.parent }.toList().reversed()
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState(Int.MAX_VALUE)), verticalAlignment = Alignment.CenterVertically) {
            trail.forEachIndexed { i, p ->
                val last = i == trail.lastIndex
                val name = if (p == tree.path) PathNames.name(p) else p.name
                Text(
                    name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (last) FontWeight.Bold else FontWeight.Normal,
                    color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(onClick = { if (!last) onPick(p) }).padding(horizontal = 6.dp, vertical = 6.dp),
                )
                if (!last) Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun SpaceBar(folder: Long, used: Long, free: Long) {
    val context = LocalContext.current
    val total = (used + free).toFloat()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (total > 0f) {
            val f = (folder / total).coerceIn(0f, 1f)
            val rest = ((used - folder).coerceAtLeast(0) / total).coerceIn(0f, 1f - f)
            Row(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(colors.surfaceContainerHighest)) {
                if (f > 0f) Box(Modifier.weight(f).fillMaxHeight().background(colors.primary))
                if (rest > 0f) Box(Modifier.weight(rest).fillMaxHeight().background(colors.secondaryContainer))
                val tail = 1f - f - rest
                if (tail > 0f) Box(Modifier.weight(tail).fillMaxHeight())
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val style = MaterialTheme.typography.labelMedium
            Text(stringResource(R.string.analyzer_this_folder, context.size(folder)), style = style, color = colors.primary, fontWeight = FontWeight.SemiBold)
            if (total > 0f) {
                Text(stringResource(R.string.analyzer_used, context.size(used)), style = style, color = colors.onSurfaceVariant)
                Text(stringResource(R.string.analyzer_free, context.size(free)), style = style, color = colors.onSurfaceVariant)
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun LineRow(
    line: Line,
    share: Float,
    selected: Boolean,
    folderApps: Map<String, String>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onCheck: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val entry = line.entry
    val barColor = if (selected) colors.secondaryContainer else colors.secondaryContainer.copy(alpha = 0.4f)
    Box(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .background(if (selected) colors.secondaryContainer.copy(alpha = 0.35f) else colors.surfaceContainerLowest)
            .drawBehind {
                // Share of the scan root, never thinner than a sliver so tiny items still show.
                drawRect(barColor, size = Size(size.width * share.coerceIn(0.015f, 1f), size.height))
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileTile(entry, selected = false, thumbnails = true, size = 40.dp, badge = rememberFolderBadge(entry, folderApps))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(entry.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f, fill = false))
                    Text(context.size(line.bytes), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
                }
                Row {
                    Text(
                        if (entry.isDirectory) stringResource(R.string.analyzer_contents, pluralStringResource(R.plurals.analyzer_files, line.files, line.files), pluralStringResource(R.plurals.analyzer_folders, line.folders, line.folders)) else stringResource(FileTypes.category(entry).kindLabel()),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Text("%.1f%%".format(share * 100), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            val desc = stringResource(R.string.analyzer_select_row, entry.name)
            Box(
                Modifier.size(24.dp).clip(CircleShape)
                    .then(if (selected) Modifier.background(colors.primary) else Modifier.border(2.dp, colors.outline, CircleShape))
                    .semantics { contentDescription = desc }
                    .combinedClickable(onClick = onCheck),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Icon(Icons.Default.Check, null, tint = colors.onPrimary, modifier = Modifier.size(16.dp))
            }
        }
    }
}
