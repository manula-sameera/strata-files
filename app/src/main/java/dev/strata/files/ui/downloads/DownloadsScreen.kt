package dev.strata.files.ui.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.downloads.DownloadItem
import dev.strata.files.downloads.DownloadStatus
import dev.strata.files.storage.StorageRoots
import dev.strata.files.ui.browser.BrowseMode
import dev.strata.files.ui.browser.FolderBrowser
import dev.strata.files.ui.components.size
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsPath

/** Download manager (design canvas: "Download manager"). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(onBack: () -> Unit, onOpen: (VfsPath) -> Unit) {
    val context = LocalContext.current
    val dm = context.app.downloads
    val items by dm.items.collectAsStateWithLifecycle()
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var dir by remember { mutableStateOf(StorageRoots.standardFolders().first().second) }
    var picking by remember { mutableStateOf(false) }

    if (picking) {
        FolderBrowser(
            title = "Save downloads to…",
            mode = BrowseMode.Folder,
            confirmLabel = "Use this folder",
            onCancel = { picking = false },
            onConfirm = { folder, _ -> dir = folder; picking = false },
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Downloads") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (items.any { it.status == DownloadStatus.DONE }) TextButton(onClick = dm::clearFinished) { Text("Clear done") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it; error = null },
                            label = { Text("Link to download") },
                            singleLine = true,
                            isError = error != null,
                            supportingText = error?.let { { Text(it) } },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Save to ${PathNames.name(dir)}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { picking = true }) { Text("Change") }
                            Button(enabled = url.isNotBlank(), onClick = {
                                runCatching { dm.add(url, dir) }.onSuccess { url = "" }.onFailure { error = it.message }
                            }) { Text("Download") }
                        }
                    }
                }
            }
            if (items.isEmpty()) {
                item {
                    Text(
                        "Paste a link above. Paused downloads resume where they stopped when the server allows it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            items(items, key = { it.id }) { d -> DownloadRow(d, onOpen) }
        }
    }
}

@Composable
private fun DownloadRow(d: DownloadItem, onOpen: (VfsPath) -> Unit) {
    val context = LocalContext.current
    val dm = context.app.downloads
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(d.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    val meta = when (d.status) {
                        DownloadStatus.QUEUED -> "Starting…"
                        DownloadStatus.RUNNING -> buildString {
                            append(context.size(d.bytesDone))
                            if (d.bytesTotal > 0) append(" of ").append(context.size(d.bytesTotal))
                            if (d.bytesPerSecond > 0) {
                                append(" · ").append(context.size(d.bytesPerSecond)).append("/s")
                                if (d.bytesTotal > 0) append(" · ").append(((d.bytesTotal - d.bytesDone) / d.bytesPerSecond).coerceAtLeast(0)).append(" s left")
                            }
                        }
                        DownloadStatus.PAUSED -> "Paused at ${context.size(d.bytesDone)}" + if (d.bytesTotal > 0) " of ${context.size(d.bytesTotal)}" else ""
                        DownloadStatus.DONE -> "Done · ${context.size(d.bytesTotal)} · ${PathNames.name(d.dir)}"
                        DownloadStatus.FAILED -> "Failed: ${d.error ?: "unknown error"}"
                    }
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = if (d.status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when (d.status) {
                    DownloadStatus.RUNNING, DownloadStatus.QUEUED -> OutlinedButton(onClick = { dm.pause(d.id) }) { Text("Pause") }
                    DownloadStatus.PAUSED -> OutlinedButton(onClick = { dm.resume(d.id) }) { Text("Resume") }
                    DownloadStatus.FAILED -> OutlinedButton(onClick = { dm.resume(d.id) }) { Text("Retry") }
                    DownloadStatus.DONE -> OutlinedButton(onClick = { d.file?.let(onOpen) }) { Text("Open") }
                }
                IconButton(onClick = { dm.remove(d.id) }) { Icon(Icons.Default.Close, "Remove from list") }
            }
            val fraction = if (d.bytesTotal > 0) (d.bytesDone.toFloat() / d.bytesTotal).coerceIn(0f, 1f) else 0f
            when {
                d.status == DownloadStatus.RUNNING && d.bytesTotal <= 0 -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(end = 8.dp))
                d.status != DownloadStatus.DONE -> LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                    color = if (d.status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
