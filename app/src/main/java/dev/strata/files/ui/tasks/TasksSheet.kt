package dev.strata.files.ui.tasks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.tasks.PendingConflict
import dev.strata.files.tasks.TaskInfo
import dev.strata.files.tasks.TaskKind
import dev.strata.files.tasks.TaskState
import dev.strata.files.ui.components.relativeDate
import dev.strata.files.ui.components.size
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.vfs.ConflictChoice
import dev.strata.files.vfs.ConflictDecision
import dev.strata.files.vfs.FileCategory

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksSheet(onDismiss: () -> Unit) {
    val tm = LocalContext.current.app.tasks
    val tasks by tm.tasks.collectAsStateWithLifecycle()
    val conflict by tm.conflict.collectAsStateWithLifecycle()
    val running = tasks.count { it.active }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tasks", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("$running running · ${tasks.size - running} done", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (tasks.isEmpty()) {
                Text("No tasks yet. Copies, moves and extractions show up here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            tasks.filter { it.active }.forEach { t ->
                RunningTask(t, conflict?.takeIf { it.taskId == t.id }, onCancel = { tm.cancel(t.id) }, onAnswer = tm::answerConflict)
            }
            tasks.filterNot { it.active }.asReversed().forEach { FinishedTask(it, onUndo = { it.undo?.invoke(); tm.clearFinished() }) }
            if (tasks.any { !it.active }) {
                TextButton(onClick = tm::clearFinished, modifier = Modifier.align(Alignment.End)) { Text("Clear finished") }
            }
        }
    }
}

private fun TaskKind.icon() = when (this) {
    TaskKind.COPY -> Icons.Default.ContentCopy
    TaskKind.MOVE -> Icons.AutoMirrored.Filled.DriveFileMove
    TaskKind.DELETE, TaskKind.TRASH -> Icons.Default.DeleteOutline
    TaskKind.EXTRACT -> Icons.Default.Unarchive
    TaskKind.COMPRESS, TaskKind.OTHER -> Icons.Default.FolderZip
}

private fun TaskKind.category() = when (this) {
    TaskKind.EXTRACT, TaskKind.COMPRESS -> FileCategory.ARCHIVE
    TaskKind.DELETE, TaskKind.TRASH -> FileCategory.PDF
    else -> FileCategory.FOLDER
}

@Composable
private fun RunningTask(t: TaskInfo, conflict: PendingConflict?, onCancel: () -> Unit, onAnswer: (ConflictDecision) -> Unit) {
    val context = LocalContext.current
    val tint = LocalTypeTints.current[t.kind.category()]
    val p = t.progress
    val elapsed = (System.currentTimeMillis() - t.startedAt).coerceAtLeast(1)
    val rate = p.bytesDone * 1000 / elapsed
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(tint.container), contentAlignment = Alignment.Center) {
                    Icon(t.kind.icon(), null, tint = tint.content, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(t.title, style = MaterialTheme.typography.titleSmall)
                    val detail = when {
                        p.bytesTotal > 0 -> buildString {
                            append("${context.size(p.bytesDone)} of ${context.size(p.bytesTotal)}")
                            if (rate > 0) {
                                append(" · ${context.size(rate)}/s")
                                val left = (p.bytesTotal - p.bytesDone) / rate
                                if (left > 0) append(" · ${left}s left")
                            }
                        }
                        p.filesTotal > 0 -> "${p.currentName} · ${p.filesDone} of ${p.filesTotal}"
                        else -> p.currentName.ifEmpty { "Preparing…" }
                    }
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onCancel) { Icon(Icons.Default.Close, "Cancel task") }
            }
            if (p.bytesTotal > 0 || p.filesTotal > 0) {
                LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth(), color = tint.content, trackColor = tint.container)
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = tint.content, trackColor = tint.container)
            }
            conflict?.let { ConflictCard(it, onAnswer) }
        }
    }
}

@Composable
private fun ConflictCard(c: PendingConflict, onAnswer: (ConflictDecision) -> Unit) {
    val context = LocalContext.current
    var all by remember(c) { mutableStateOf(false) }
    val tint = LocalTypeTints.current[FileCategory.AUDIO]
    Surface(shape = RoundedCornerShape(16.dp), color = tint.container.copy(alpha = 0.45f), border = BorderStroke(1.dp, tint.container)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("“${c.source.name}” already exists", style = MaterialTheme.typography.titleSmall, color = tint.content)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Incoming", style = MaterialTheme.typography.labelMedium)
                    Text(describe(context, c.source), style = MaterialTheme.typography.bodySmall)
                }
                Column(Modifier.weight(1f)) {
                    Text("Existing", style = MaterialTheme.typography.labelMedium)
                    Text(describe(context, c.existing), style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onAnswer(ConflictDecision(ConflictChoice.REPLACE, all)) }) { Text("Replace") }
                OutlinedButton(onClick = { onAnswer(ConflictDecision(ConflictChoice.KEEP_BOTH, all)) }) { Text("Keep both") }
                TextButton(onClick = { onAnswer(ConflictDecision(ConflictChoice.SKIP, all)) }) { Text("Skip") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = all, onCheckedChange = { all = it })
                Text("Do this for all conflicts", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun describe(context: android.content.Context, e: dev.strata.files.vfs.VfsEntry) =
    if (e.isDirectory) "Folder · ${context.relativeDate(e.lastModified)}" else "${context.size(e.size)} · ${context.relativeDate(e.lastModified)}"

@Composable
private fun FinishedTask(t: TaskInfo, onUndo: () -> Unit) {
    val ok = t.state == TaskState.DONE
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(
            if (ok) Icons.Default.Check else Icons.Default.ErrorOutline, null,
            tint = if (ok) LocalTypeTints.current[FileCategory.APK].content else MaterialTheme.colorScheme.error,
        )
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.bodyMedium)
            t.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (t.undo != null && ok) TextButton(onClick = onUndo) { Text("Undo") }
    }
}
