package dev.strata.files.ui.explorer

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.strata.files.R
import dev.strata.files.vfs.SortKey
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath

private sealed interface NameDialog {
    data object NewFolder : NameDialog
    data object NewFile : NameDialog
    data class Rename(val path: VfsPath) : NameDialog
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerScreen(vm: ExplorerViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var nameDialog by remember { mutableStateOf<NameDialog?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    BackHandler(enabled = state.selection.isNotEmpty() || state.dir.parent != null) { vm.up() }

    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); vm.consumeMessage() }
    }

    Scaffold(
        topBar = {
            if (state.selection.isEmpty()) {
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name)) },
                    actions = { BrowseActions(state, vm, onNew = { nameDialog = it }) },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = vm::clearSelection) { Icon(Icons.Default.Close, null) }
                    },
                    title = { Text("${state.selection.size}") },
                    actions = {
                        IconButton(onClick = vm::selectAll) { Icon(Icons.Default.SelectAll, stringResource(R.string.select_all)) }
                        IconButton(onClick = { vm.copySelection(cut = false) }) { Icon(Icons.Default.ContentCopy, stringResource(R.string.copy)) }
                        IconButton(onClick = { vm.copySelection(cut = true) }) { Icon(Icons.Default.ContentCut, stringResource(R.string.cut)) }
                        if (state.selection.size == 1) {
                            IconButton(onClick = { nameDialog = NameDialog.Rename(state.selection.first()) }) {
                                Icon(Icons.Default.DriveFileRenameOutline, stringResource(R.string.rename))
                            }
                        }
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    },
                )
            }
        },
        floatingActionButton = {
            if (state.clipboard != null && state.selection.isEmpty()) {
                FloatingActionButton(onClick = vm::paste) { Icon(Icons.Default.ContentPaste, stringResource(R.string.paste)) }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Breadcrumbs(state.dir, onOpen = vm::open)
            HorizontalDivider()
            Box(Modifier.fillMaxSize()) {
                when {
                    state.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    state.error != null -> Text(state.error!!, Modifier.align(Alignment.Center).padding(24.dp))
                    state.visible.isEmpty() -> Text(stringResource(R.string.empty_folder), Modifier.align(Alignment.Center))
                    else -> LazyColumn(Modifier.fillMaxSize()) {
                        items(state.visible, key = { it.path.toString() }) { entry ->
                            EntryRow(
                                entry = entry,
                                selected = entry.path in state.selection,
                                selecting = state.selection.isNotEmpty(),
                                onClick = {
                                    when {
                                        state.selection.isNotEmpty() -> vm.toggleSelect(entry.path)
                                        entry.isDirectory -> vm.open(entry.path)
                                        else -> Unit // viewers/open-with arrive in M1
                                    }
                                },
                                onLongClick = { vm.toggleSelect(entry.path) },
                            )
                        }
                    }
                }
            }
        }
    }

    nameDialog?.let { dialog ->
        val initial = (dialog as? NameDialog.Rename)?.path?.name.orEmpty()
        NameInputDialog(
            title = stringResource(
                when (dialog) {
                    NameDialog.NewFolder -> R.string.new_folder
                    NameDialog.NewFile -> R.string.new_file
                    is NameDialog.Rename -> R.string.rename
                },
            ),
            initial = initial,
            onDismiss = { nameDialog = null },
            onConfirm = { name ->
                when (dialog) {
                    NameDialog.NewFolder -> vm.createFolder(name)
                    NameDialog.NewFile -> vm.createFile(name)
                    is NameDialog.Rename -> vm.rename(dialog.path, name)
                }
                nameDialog = null
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text("Delete ${state.selection.size} item(s)? This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteSelection(); confirmDelete = false }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun BrowseActions(state: ExplorerState, vm: ExplorerViewModel, onNew: (NameDialog) -> Unit) {
    var sortOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }

    IconButton(onClick = { onNew(NameDialog.NewFolder) }) { Icon(Icons.Default.CreateNewFolder, stringResource(R.string.new_folder)) }
    Box {
        IconButton(onClick = { sortOpen = true }) { Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.sort)) }
        DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
            SortKey.entries.forEach { key ->
                val active = state.sort.key == key
                DropdownMenuItem(
                    text = { Text(key.name.lowercase().replaceFirstChar { it.uppercase() } + if (active) (if (state.sort.descending) " ↓" else " ↑") else "") },
                    onClick = {
                        vm.setSort(state.sort.copy(key = key, descending = active && !state.sort.descending))
                        sortOpen = false
                    },
                )
            }
        }
    }
    Box {
        IconButton(onClick = { moreOpen = true }) { Icon(Icons.Default.MoreVert, null) }
        DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.new_file)) }, onClick = { onNew(NameDialog.NewFile); moreOpen = false })
            DropdownMenuItem(
                text = { Text(stringResource(R.string.show_hidden)) },
                trailingIcon = { Checkbox(checked = state.showHidden, onCheckedChange = null) },
                onClick = { vm.toggleHidden(); moreOpen = false },
            )
        }
    }
}

@Composable
private fun Breadcrumbs(dir: VfsPath, onOpen: (VfsPath) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        dir.lineage().forEachIndexed { i, p ->
            if (i > 0) Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.outline)
            TextButton(onClick = { onOpen(p) }) { Text(p.name, maxLines = 1) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(
    entry: VfsEntry,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val subtitle = buildString {
        append(DateUtils.formatDateTime(context, entry.lastModified, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE))
        if (!entry.isDirectory) append(" · ").append(Formatter.formatShortFileSize(context, entry.size))
    }
    ListItem(
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
        colors = if (selected) ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else ListItemDefaults.colors(),
        leadingContent = {
            Icon(
                if (entry.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                contentDescription = null,
                tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        supportingContent = { Text(subtitle) },
        trailingContent = if (selecting) ({ Checkbox(checked = selected, onCheckedChange = null) }) else null,
    ) {
        Text(entry.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
    }
}

@Composable
private fun NameInputDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val valid = text.isNotBlank() && '/' !in text && text != "." && text != ".."
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
        confirmButton = { TextButton(enabled = valid, onClick = { onConfirm(text.trim()) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
