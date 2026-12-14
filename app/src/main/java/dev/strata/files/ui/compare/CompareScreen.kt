package dev.strata.files.ui.compare

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.strata.files.app
import dev.strata.files.compare.CompareOptions
import dev.strata.files.compare.CompareResult
import dev.strata.files.compare.Diff
import dev.strata.files.compare.DiffKind
import dev.strata.files.compare.Direction
import dev.strata.files.compare.FolderCompare
import dev.strata.files.tasks.TaskKind
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private enum class Filter(val label: String, val kinds: Set<DiffKind>) {
    CHANGES("Changes", DiffKind.entries.toSet() - DiffKind.SAME),
    ONLY_LEFT("Only left", setOf(DiffKind.ONLY_LEFT)),
    ONLY_RIGHT("Only right", setOf(DiffKind.ONLY_RIGHT)),
    NEWER("Newer", setOf(DiffKind.LEFT_NEWER, DiffKind.RIGHT_NEWER, DiffKind.DIFFERENT)),
    SAME("Same", setOf(DiffKind.SAME)),
}

/**
 * Compare folders (design canvas: "Compare folders"): what is only on one side, newer or different, with
 * checkboxes and Copy to left / right. Copies run as a task; the folders are compared again when it ends.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompareScreen(left: VfsPath, right: VfsPath, onBack: () -> Unit) {
    val context = LocalContext.current
    val c = context.app
    val engine = remember { FolderCompare(c.vfs) }
    val scope = rememberCoroutineScope()
    var run by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<CompareResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var scanned by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf(Filter.CHANGES) }
    var unchecked by remember { mutableStateOf(setOf<String>()) }
    var contents by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }

    LaunchedEffect(run, contents) {
        error = null
        scanned = 0
        val r = withContext(Dispatchers.IO) {
            runCatching { engine.compare(left, right, CompareOptions(compareContent = contents)) { scanned = it.filesDone } }
        }
        r.onSuccess { result = it; unchecked = emptySet() }.onFailure { error = it.message ?: "Can't compare these folders" }
    }

    fun copy(direction: Direction, diffs: List<Diff>) {
        val res = result ?: return
        val side = if (direction == Direction.TO_RIGHT) right else left
        copying = true
        val id = c.tasks.start(TaskKind.COPY, "Copying ${diffs.size} item${if (diffs.size == 1) "" else "s"} to ${PathNames.name(side)}") { ctx ->
            engine.copy(res, diffs, direction, ctx::progress)
        }
        // Compare again once the copy ends, however it ends.
        scope.launch {
            c.tasks.tasks.first { list -> list.none { it.id == id && it.active } }
            copying = false
            run++
        }
    }

    val rows = result?.diffs.orEmpty().filter { it.kind in filter.kinds }
    val chosen = rows.filter { it.relPath !in unchecked && it.kind != DiffKind.SAME && it.kind != DiffKind.TYPE_CLASH }
    val toRight = chosen.filter { it.left != null }
    val toLeft = chosen.filter { it.right != null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Compare folders") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { IconButton(onClick = { run++ }, enabled = result != null) { Icon(Icons.Default.Refresh, "Compare again") } },
            )
        },
        bottomBar = {
            if (result != null) Surface(color = MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { copy(Direction.TO_LEFT, toLeft) }, enabled = toLeft.isNotEmpty() && !copying, modifier = Modifier.weight(1f)) {
                        Text(if (toLeft.isEmpty()) "Copy to left" else "Copy ${toLeft.size} to left")
                    }
                    Button(onClick = { copy(Direction.TO_RIGHT, toRight) }, enabled = toRight.isNotEmpty() && !copying, modifier = Modifier.weight(1f)) {
                        Text(if (toRight.isEmpty()) "Copy to right" else "Copy ${toRight.size} to right")
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Side("LEFT", left, MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                Side("RIGHT", right, MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
            }
            when {
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(24.dp))
                result == null || copying -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(if (copying) "Copying…" else "Compared $scanned items…", style = MaterialTheme.typography.bodyMedium)
                }
                else -> {
                    val res = result!!
                    LazyRow(
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(Filter.entries) { f ->
                            val n = res.diffs.count { it.kind in f.kinds }
                            FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text("${f.label} $n") })
                        }
                        item {
                            FilterChip(selected = contents, onClick = { contents = !contents }, label = { Text("Check contents") })
                        }
                    }
                    if (rows.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(if (filter == Filter.CHANGES) "These folders are the same" else "Nothing here", style = MaterialTheme.typography.bodyLarge)
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp)) {
                            items(rows, key = { it.relPath }) { d ->
                                DiffRow(
                                    d,
                                    checked = d.relPath !in unchecked,
                                    onCheck = { on -> unchecked = if (on) unchecked - d.relPath else unchecked + d.relPath },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Side(tag: String, path: VfsPath, color: Color, modifier: Modifier) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier) {
        Column(Modifier.padding(12.dp, 10.dp)) {
            Text(tag, style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.Bold)
            Text(PathNames.name(path), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                PathNames.volumeRootOf(path)?.let(PathNames::name) ?: path.parent?.let(PathNames::name).orEmpty(),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
        }
    }
}

@Composable
private fun DiffRow(d: Diff, checked: Boolean, onCheck: (Boolean) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val (label, bg, fg) = when (d.kind) {
        DiffKind.ONLY_LEFT -> Triple("Only left", colors.primaryContainer, colors.onPrimaryContainer)
        DiffKind.ONLY_RIGHT -> Triple("Only right", colors.tertiaryContainer, colors.onTertiaryContainer)
        DiffKind.LEFT_NEWER -> Triple("Left newer", colors.secondaryContainer, colors.onSecondaryContainer)
        DiffKind.RIGHT_NEWER -> Triple("Right newer", colors.secondaryContainer, colors.onSecondaryContainer)
        DiffKind.DIFFERENT -> Triple("Different", colors.errorContainer, colors.onErrorContainer)
        DiffKind.TYPE_CLASH -> Triple("File vs folder", colors.errorContainer, colors.onErrorContainer)
        DiffKind.SAME -> Triple("Same", colors.surfaceContainerHigh, colors.onSurfaceVariant)
    }
    fun size(b: Long) = Formatter.formatShortFileSize(context, b)
    fun date(t: Long) = DateUtils.formatDateTime(context, t, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    val detail = when {
        d.isDirectory -> "Folder"
        d.left != null && d.right != null && d.kind == DiffKind.DIFFERENT -> "${size(d.left!!.size)} vs ${size(d.right!!.size)}"
        d.left != null && d.right != null && d.kind != DiffKind.SAME -> "${date(d.left!!.lastModified)} vs ${date(d.right!!.lastModified)}"
        else -> (d.left ?: d.right)!!.let { "${size(it.size)} · ${date(it.lastModified)}" }
    }
    val selectable = d.kind != DiffKind.SAME && d.kind != DiffKind.TYPE_CLASH
    ListItem(
        leadingContent = { Checkbox(checked = checked && selectable, onCheckedChange = onCheck, enabled = selectable) },
        headlineContent = { Text(d.relPath, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
        supportingContent = { Text(detail) },
        trailingContent = {
            Surface(shape = RoundedCornerShape(8.dp), color = bg) {
                Text(label, color = fg, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
            }
        },
    )
}
