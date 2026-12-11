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
import androidx.compose.runtime.mutableIntStateOf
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
import dev.strata.files.root.RootFileSystem
import dev.strata.files.root.RootStat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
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
                if (it.path.scheme == RootFileSystem.SCHEME) RootPermissions(it)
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

/** Root explorer: shows mode and owner, and changes them with chmod / chown through the root shell. */
@Composable
private fun RootPermissions(entry: VfsEntry) {
    val context = LocalContext.current
    val fs = context.app.rootFs
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<RootStat?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(entry, reload) {
        withContext(Dispatchers.IO) { runCatching { fs.info(entry.path) } }.fold({ info = it; error = null }, { error = it.message })
    }
    val i = info
    if (i == null) {
        Field("Permissions", error ?: "Reading…")
        return
    }
    Field("Permissions", "${i.mode}  ${symbolic(i.mode, entry.isDirectory)}", mono = true)
    Field("Owner", "${i.owner}:${i.group}  (${i.uid}:${i.gid})")
    FilledTonalButton(onClick = { editing = true }) { Text("Change permissions") }
    if (editing) {
        var mode by remember { mutableStateOf(i.mode) }
        var owner by remember { mutableStateOf(i.owner) }
        var group by remember { mutableStateOf(i.group) }
        var recursive by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Permissions") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(mode, { mode = it.filter(Char::isDigit).take(4) }, label = { Text("Mode (octal)") }, supportingText = { Text(symbolic(mode, entry.isDirectory)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(owner, { owner = it.trim() }, label = { Text("Owner") }, singleLine = true)
                    OutlinedTextField(group, { group = it.trim() }, label = { Text("Group") }, singleLine = true)
                    if (entry.isDirectory) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(recursive, { recursive = it })
                        Text("Apply to everything inside")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    editing = false
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            runCatching {
                                if (mode != i.mode) fs.chmod(entry.path, mode, recursive)
                                if (owner != i.owner || group != i.group) fs.chown(entry.path, owner, group, recursive)
                            }
                        }
                        Toast.makeText(context, r.fold({ "Permissions changed" }, { it.message ?: "Failed" }), Toast.LENGTH_SHORT).show()
                        reload++
                    }
                }) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
}

/** "755" -> "rwxr-xr-x" (setuid/setgid/sticky from a fourth digit shown as s/t). */
internal fun symbolic(mode: String, dir: Boolean): String {
    val m = mode.toIntOrNull(8) ?: return ""
    val sb = StringBuilder(if (dir) "d" else "-")
    for (shift in intArrayOf(6, 3, 0)) {
        val bits = (m shr shift) and 7
        sb.append(if (bits and 4 != 0) 'r' else '-').append(if (bits and 2 != 0) 'w' else '-')
        val special = when (shift) { 6 -> m and 0x800 != 0; 3 -> m and 0x400 != 0; else -> m and 0x200 != 0 }
        val x = bits and 1 != 0
        sb.append(
            when {
                special && shift == 0 -> if (x) 't' else 'T'
                special -> if (x) 's' else 'S'
                x -> 'x'
                else -> '-'
            },
        )
    }
    return sb.toString()
}
