package dev.strata.files.ui.labels

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.data.LabelColor
import dev.strata.files.data.LabelMark
import dev.strata.files.ui.components.SimpleEntryRow
import dev.strata.files.ui.components.entryMeta
import dev.strata.files.ui.theme.LocalFavouriteTint
import dev.strata.files.ui.theme.LocalLabelTints
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Labels for the selected items (design canvas: "Labels and favourites"). Changes apply as they are tapped. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabelSheet(paths: List<VfsPath>, onDismiss: () -> Unit) {
    val store = LocalContext.current.app.labels
    val marks by store.marks.collectAsStateWithLifecycle()
    val names by store.names.collectAsStateWithLifecycle()
    val tints = LocalLabelTints.current
    val counts = remember(marks) { LabelColor.entries.associateWith { c -> marks.values.count { LabelMark(it).has(c) } } }
    fun state(test: (LabelMark) -> Boolean): ToggleableState {
        val n = paths.count { test(LabelMark(marks[it.toString()] ?: 0)) }
        return when (n) { 0 -> ToggleableState.Off; paths.size -> ToggleableState.On; else -> ToggleableState.Indeterminate }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (paths.size == 1) "Labels for “${paths[0].name}”" else "Labels for ${paths.size} items",
                style = MaterialTheme.typography.titleLarge,
            )
            val fav = state { it.favourite }
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                ListItem(
                    leadingContent = { Icon(if (fav == ToggleableState.Off) Icons.Default.StarBorder else Icons.Default.Star, null, tint = LocalFavouriteTint.current) },
                    headlineContent = { Text("Favourite") },
                    trailingContent = { Switch(checked = fav == ToggleableState.On, onCheckedChange = { on -> store.change(paths) { it.withFavourite(on) } }) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Column {
                    LabelColor.entries.forEach { c ->
                        val st = state { it.has(c) }
                        ListItem(
                            leadingContent = { Box(Modifier.size(18.dp).background(tints[c], CircleShape)) },
                            headlineContent = { Text(names[c.ordinal]) },
                            supportingContent = { Text(itemCount(counts[c] ?: 0)) },
                            trailingContent = {
                                TriStateCheckbox(state = st, onClick = { val on = st != ToggleableState.On; store.change(paths) { it.with(c, on) } })
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                    }
                }
            }
            Text(
                "Labels follow files you rename or move in Strata. Long-press a label on Home to rename it.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Home's Labels section: favourites and each colour in use, with counts. Long-press a colour to rename it. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun LabelsSection(onOpen: (LabelColor?) -> Unit) {
    val store = LocalContext.current.app.labels
    val marks by store.marks.collectAsStateWithLifecycle()
    val names by store.names.collectAsStateWithLifecycle()
    val tints = LocalLabelTints.current
    val favourites = marks.values.count { LabelMark(it).favourite }
    val used = LabelColor.entries.map { c -> c to marks.values.count { LabelMark(it).has(c) } }.filter { it.second > 0 }
    if (favourites == 0 && used.isEmpty()) return
    var renaming by remember { mutableStateOf<LabelColor?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Labels", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (favourites > 0) LabelChip("Favourites", favourites, onClick = { onOpen(null) }) {
                Icon(Icons.Default.Star, null, Modifier.size(18.dp), tint = LocalFavouriteTint.current)
            }
            used.forEach { (c, n) ->
                LabelChip(names[c.ordinal], n, onClick = { onOpen(c) }, onLongClick = { renaming = c }) {
                    Box(Modifier.size(14.dp).background(tints[c], CircleShape))
                }
            }
        }
    }
    renaming?.let { c ->
        var text by remember(c) { mutableStateOf(names[c.ordinal]) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename label") },
            text = { OutlinedTextField(text, { text = it.take(24) }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { store.rename(c, text); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LabelChip(label: String, count: Int, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, icon: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Row(
            Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon()
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Everything carrying a label (or the favourites when [color] is null). Items that are gone lose the label. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabelScreen(color: LabelColor?, onBack: () -> Unit, onOpenFolder: (VfsPath) -> Unit, onOpenFile: (VfsEntry) -> Unit) {
    val context = LocalContext.current
    val c = context.app
    val names by c.labels.names.collectAsStateWithLifecycle()
    val marks by c.labels.marks.collectAsStateWithLifecycle()
    val entries by produceState<List<VfsEntry>?>(null, color, marks) {
        value = withContext(Dispatchers.IO) {
            val found = mutableListOf<VfsEntry>()
            val gone = mutableListOf<VfsPath>()
            for (p in c.labels.pathsWith(color)) {
                // Only local items are checked: a server may simply be out of reach.
                val e = runCatching { c.vfs.provider(p).stat(p) }.getOrNull()
                when {
                    e != null -> found += e
                    p.scheme == VfsPath.SCHEME_FILE -> gone += p
                    else -> found += VfsEntry(p, isDirectory = false, size = 0, lastModified = 0)
                }
            }
            if (gone.isNotEmpty()) c.labels.removed(gone)
            found.sortedWith(compareBy<VfsEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(color?.let { names[it.ordinal] } ?: "Favourites") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        val list = entries
        when {
            list == null -> Text("Loading…", Modifier.padding(padding).padding(24.dp))
            list.isEmpty() -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { Text("Nothing has this label") }
            else -> LazyColumn(Modifier.padding(padding).fillMaxWidth()) {
                items(list, key = { it.path.toString() }) { e ->
                    SimpleEntryRow(
                        e,
                        "${if (e.lastModified > 0) context.entryMeta(e) + " · " else ""}${e.path.parent?.let(PathNames::name).orEmpty()}",
                        onClick = { if (e.isDirectory || e.path.isRoot) onOpenFolder(e.path) else onOpenFile(e) },
                    )
                }
            }
        }
    }
}

private fun itemCount(n: Int) = if (n == 1) "1 item" else "$n items"
