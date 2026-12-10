package dev.strata.files.ui.properties

import android.content.ClipData
import android.content.ClipboardManager
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.strata.files.app
import dev.strata.files.ui.components.FileTile
import dev.strata.files.ui.components.size
import dev.strata.files.vfs.Checksums
import dev.strata.files.vfs.FileTypes
import dev.strata.files.vfs.HashAlgorithm
import dev.strata.files.vfs.TreeStats
import dev.strata.files.vfs.VfsEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PropertiesSheet(entries: List<VfsEntry>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val c = context.app
    val scope = rememberCoroutineScope()
    var stats by remember { mutableStateOf<TreeStats?>(null) }
    var hashes by remember { mutableStateOf<Map<HashAlgorithm, String>?>(null) }
    var hashProgress by remember { mutableFloatStateOf(-1f) }
    val single = entries.singleOrNull()

    LaunchedEffect(entries) {
        stats = withContext(Dispatchers.IO) { runCatching { c.operations.stats(entries.map { it.path }) }.getOrNull() }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (single != null) FileTile(single, selected = false, thumbnails = true, size = 56.dp)
                Column {
                    Text(single?.name ?: "${entries.size} items", style = MaterialTheme.typography.titleLarge)
                    Text(
                        single?.let { if (it.isDirectory) "Folder" else FileTypes.mimeOf(it.name) } ?: "Multiple items",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            single?.let { Field("Location", it.path.parent?.toString() ?: "/", copyable = true) }
            Field(
                "Size",
                stats?.let { s ->
                    buildString {
                        append(context.size(s.bytes)).append(" (").append("%,d".format(s.bytes)).append(" bytes)")
                        if (s.folders > 0 || entries.size > 1) append("\n${s.files} files, ${s.folders} folders")
                    }
                } ?: "Calculating…",
            )
            single?.let {
                Field("Modified", DateUtils.formatDateTime(context, it.lastModified, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR))
                if (it.path.scheme == "file") {
                    val f = File(it.path.path)
                    Field("Access", listOfNotNull(if (f.canRead()) "read" else null, if (f.canWrite()) "write" else null, if (f.canExecute() && !it.isDirectory) "execute" else null).joinToString(" · ").ifEmpty { "none" })
                }
                if (it.isHidden) Field("Hidden", "Yes")
            }

            if (single != null && !single.isDirectory) {
                if (hashes == null) {
                    if (hashProgress >= 0f) {
                        LinearProgressIndicator(progress = { hashProgress }, modifier = Modifier.fillMaxWidth())
                    } else {
                        FilledTonalButton(onClick = {
                            hashProgress = 0f
                            scope.launch {
                                hashes = withContext(Dispatchers.IO) {
                                    runCatching {
                                        Checksums.compute(c.vfs.provider(single.path).openInput(single.path), listOf(HashAlgorithm.MD5, HashAlgorithm.SHA1, HashAlgorithm.SHA256)) { done ->
                                            if (single.size > 0) hashProgress = done.toFloat() / single.size
                                        }
                                    }.getOrElse { mapOf() }
                                }
                            }
                        }) { Text("Calculate checksums") }
                    }
                } else {
                    hashes!!.forEach { (alg, hex) -> Field(alg.label, hex, mono = true, copyable = true) }
                }
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, mono: Boolean = false, copyable: Boolean = false) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().then(
            if (copyable) {
                Modifier.clickable {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, value))
                    Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
                }
            } else {
                Modifier
            },
        ),
    ) {
        Text(label, Modifier.width(96.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = if (mono) FontFamily.Monospace else null, fontWeight = if (mono) FontWeight.Normal else null)
    }
}
