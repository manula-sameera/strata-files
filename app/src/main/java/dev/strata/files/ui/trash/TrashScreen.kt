package dev.strata.files.ui.trash

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.ui.components.SimpleEntryRow
import dev.strata.files.ui.components.relativeDate
import dev.strata.files.ui.components.size
import dev.strata.files.vfs.RecycleBin
import dev.strata.files.vfs.TrashItem
import dev.strata.files.vfs.VfsEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = context.app
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<Pair<RecycleBin, TrashItem>>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var confirmEmpty by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        items = withContext(Dispatchers.IO) {
            c.allRecycleBins().flatMap { bin -> runCatching { bin.list() }.getOrDefault(emptyList()).map { bin to it } }
                .sortedByDescending { it.second.deletedAt }
        }
    }

    fun act(block: () -> Unit) = scope.launch {
        withContext(Dispatchers.IO) { runCatching(block) }
        reload++
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.recycle_bin)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (!items.isNullOrEmpty()) IconButton(onClick = { confirmEmpty = true }) { Icon(Icons.Default.DeleteSweep, stringResource(R.string.empty_trash)) }
                },
            )
        },
    ) { padding ->
        val list = items
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                list == null -> Unit
                list.isEmpty() -> Text(
                    "Recycle bin is empty",
                    Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyColumn {
                    items(list, key = { it.second.id }) { (bin, item) ->
                        val entry = VfsEntry(item.originalPath, item.isDirectory, item.size, item.deletedAt)
                        SimpleEntryRow(
                            entry = entry,
                            subtitle = buildString {
                                append("Deleted ").append(context.relativeDate(item.deletedAt))
                                if (!item.isDirectory) append(" · ").append(context.size(item.size))
                                append(" · ").append(item.originalPath.parent?.path.orEmpty())
                            },
                            onClick = {},
                            thumbnails = false,
                        ) {
                            IconButton(onClick = { act { bin.restore(item) } }) { Icon(Icons.Default.RestoreFromTrash, stringResource(R.string.restore)) }
                            IconButton(onClick = { act { bin.purge(item) } }) { Icon(Icons.Default.DeleteForever, stringResource(R.string.delete_forever)) }
                        }
                    }
                }
            }
        }
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text(stringResource(R.string.empty_trash)) },
            text = { Text("Permanently delete ${items?.size ?: 0} items? This cannot be undone.") },
            confirmButton = { TextButton(onClick = { confirmEmpty = false; act { c.allRecycleBins().forEach { it.empty() } } }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { confirmEmpty = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
