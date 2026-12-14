package dev.strata.files.ui.backup

import dev.strata.files.backup.BackupMode
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dev.strata.files.app
import dev.strata.files.backup.BackupJob
import dev.strata.files.backup.BackupRun
import dev.strata.files.backup.BackupScheduler
import dev.strata.files.backup.Repeat
import dev.strata.files.backup.RunStatus
import dev.strata.files.storage.StorageAccess
import dev.strata.files.ui.browser.BrowseMode
import dev.strata.files.ui.browser.FolderBrowser
import dev.strata.files.ui.components.size
import dev.strata.files.ui.network.icon
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsPath

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoBackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = context.app.backups
    val jobs by store.jobs.collectAsStateWithLifecycle()
    val history by store.history.collectAsStateWithLifecycle()
    val work by WorkManager.getInstance(context).getWorkInfosByTagFlow(BackupScheduler.TAG).collectAsStateWithLifecycle(emptyList())
    val running = work.filter { it.state == WorkInfo.State.RUNNING }.flatMap { it.tags }.toSet()
    var editing by remember { mutableStateOf<BackupJob?>(null) }
    var log by remember { mutableStateOf<BackupJob?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Auto backup", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    Button(onClick = { editing = newJob(store.newId()) }, contentPadding = PaddingValues(start = 12.dp, end = 16.dp), modifier = Modifier.padding(end = 8.dp)) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Text("New job", Modifier.padding(start = 6.dp))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (jobs.isEmpty()) item {
                Text(
                    "Copy chosen folders to another folder, a USB drive or a saved network location on a schedule. Only new and changed files are copied.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            }
            items(jobs, key = { it.id }) { job ->
                JobCard(
                    job,
                    last = history.firstOrNull { it.jobId == job.id },
                    isRunning = BackupScheduler.jobTag(job.id) in running,
                    onToggle = { on ->
                        val j = job.copy(enabled = on)
                        store.save(j)
                        BackupScheduler.schedule(context, j)
                    },
                    onEdit = { editing = job },
                    onRunNow = { BackupScheduler.runNow(context, job) },
                    onLog = { log = job },
                )
            }
            item { RulesCard() }
        }
    }

    editing?.let { job ->
        JobEditor(
            job,
            isNew = jobs.none { it.id == job.id },
            onDismiss = { editing = null },
            onSave = { j ->
                store.save(j)
                BackupScheduler.schedule(context, j)
                editing = null
            },
            onDelete = {
                BackupScheduler.cancel(context, job.id)
                store.delete(job.id)
                editing = null
            },
        )
    }
    log?.let { job -> HistorySheet(job, history.filter { it.jobId == job.id }, onDismiss = { log = null }) }
}

private fun newJob(id: String) = BackupJob(
    id = id,
    name = "",
    sources = emptyList(),
    target = VfsPath.local(StorageAccess.primaryStoragePath()).child("Backups"),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JobCard(job: BackupJob, last: BackupRun?, isRunning: Boolean, onToggle: (Boolean) -> Unit, onEdit: () -> Unit, onRunNow: () -> Unit, onLog: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val failed = last != null && (last.status == RunStatus.FAILED || last.status == RunStatus.PARTIAL)
    Surface(
        onClick = onEdit,
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerLowest,
        modifier = if (failed && job.enabled) Modifier.border(1.dp, colors.error, RoundedCornerShape(20.dp)) else Modifier,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(job.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(BackupScheduler.sourceLabel(job.sources), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                        Text(targetLabel(job.target), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    }
                }
                Switch(checked = job.enabled, onCheckedChange = onToggle)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BackupScheduler.describe(job).forEach { chip ->
                    Text(chip, style = MaterialTheme.typography.labelMedium, modifier = Modifier.background(colors.surfaceContainerHigh, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
            val (fg, bg, icon) = when {
                isRunning -> Triple(colors.onPrimaryContainer, colors.primaryContainer, Icons.Default.Sync)
                failed -> Triple(colors.onErrorContainer, colors.errorContainer, Icons.Default.ErrorOutline)
                last != null && job.enabled -> Triple(colors.onTertiaryContainer, colors.tertiaryContainer, Icons.Default.CheckCircle)
                else -> Triple(colors.onSurfaceVariant, colors.surfaceContainerHigh, Icons.Default.Schedule)
            }
            val status = when {
                isRunning -> "Backing up now…"
                last == null -> if (job.enabled) "Not run yet" else "Paused"
                else -> {
                    val at = DateUtils.formatDateTime(context, last.startedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
                    when (last.status) {
                        RunStatus.OK -> "$at · ${last.copied} files · ${context.size(last.bytes)}"
                        RunStatus.PARTIAL -> "$at · ${last.copied} copied, some failed"
                        RunStatus.FAILED -> "Failed $at · ${last.message.orEmpty()}"
                        RunStatus.CANCELLED -> "Stopped $at"
                    } + if (!job.enabled) " · paused" else ""
                }
            }
            Row(Modifier.fillMaxWidth().background(bg, RoundedCornerShape(12.dp)).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, Modifier.size(16.dp), tint = fg)
                Text(status, style = MaterialTheme.typography.bodySmall, color = fg, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (last != null) TextButton(onClick = onLog) { Text("Log", color = fg, fontWeight = FontWeight.Bold) }
                if (!isRunning) TextButton(onClick = onRunNow) { Text("Run now", color = fg, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

private fun targetLabel(p: VfsPath): String =
    if (PathNames.isRemote(p)) "${PathNames.name(VfsPath(p.scheme, p.authority, "/"))}${if (p.isRoot) "" else p.path}" else PathNames.name(p)

@Composable
private fun RulesCard() {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text("Rules for all jobs", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
            listOf(
                "Delete source after backup" to "Never",
                "Files deleted from the source" to "Kept in backup",
                "Notify" to "Only on failure",
                "Battery low" to "Pause jobs",
            ).forEach { (k, v) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(k, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(v, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

private sealed interface Picking {
    data object Source : Picking
    data class Target(val start: VfsPath) : Picking
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun JobEditor(job: BackupJob, isNew: Boolean, onDismiss: () -> Unit, onSave: (BackupJob) -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val locations by context.app.locations.locations.collectAsStateWithLifecycle()
    var j by remember { mutableStateOf(job) }
    var picking by remember { mutableStateOf<Picking?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val overlap = j.sources.any { s -> s.scheme == j.target.scheme && s.authority == j.target.authority && (j.target.path == s.path || j.target.path.startsWith(s.path.trimEnd('/') + "/")) }
    val valid = j.name.isNotBlank() && j.sources.isNotEmpty() && !overlap

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (isNew) "New backup job" else "Edit job") },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Cancel") } },
                    actions = { TextButton(enabled = valid, onClick = { onSave(j.copy(name = j.name.trim())) }) { Text("Save") } },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(j.name, { j = j.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                Section("Folders to back up")
                j.sources.forEach { s ->
                    ListItem(
                        supportingContent = { Text(s.path, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
                        leadingContent = { Icon(Icons.Default.Folder, null) },
                        trailingContent = { IconButton(onClick = { j = j.copy(sources = j.sources - s) }) { Icon(Icons.Default.Close, "Remove") } },
                    ) { Text(PathNames.name(s)) }
                }
                OutlinedButton(onClick = { picking = Picking.Source }) { Icon(Icons.Default.Add, null); Text("Add folder", Modifier.padding(start = 6.dp)) }

                Section("Back up to")
                ListItem(
                    supportingContent = { Text("Each folder goes into its own subfolder here") },
                    leadingContent = { Icon(targetIcon(j.target), null) },
                ) { Text(targetLabel(j.target)) }
                if (overlap) Text("The target can't be inside a folder being backed up.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = j.target.scheme == VfsPath.SCHEME_FILE, onClick = { picking = Picking.Target(VfsPath.local(StorageAccess.primaryStoragePath())) }, label = { Text("This phone") }, leadingIcon = { Icon(Icons.Default.PhoneAndroid, null, Modifier.size(18.dp)) })
                    locations.forEach { loc ->
                        FilterChip(
                            selected = j.target.scheme == loc.protocol.scheme && j.target.authority == loc.id,
                            onClick = { picking = Picking.Target(loc.root) },
                            label = { Text(loc.displayName.ifBlank { loc.host }) },
                            leadingIcon = { Icon(loc.protocol.icon(), null, Modifier.size(18.dp)) },
                        )
                    }
                }

                Section("How to back up")
                Column(Modifier.selectableGroup()) {
                    listOf(
                        BackupMode.COPY to ("Copy new and changed files" to "Nothing in the target is ever deleted. The safest choice."),
                        BackupMode.MIRROR to ("Mirror" to "The target ends up exactly like the source, extra files removed."),
                        BackupMode.TWO_WAY to ("Two-way" to "Changes on either side go to the other; the newer file wins. Nothing is deleted."),
                    ).forEach { (m, text) ->
                        ListItem(
                            leadingContent = { RadioButton(selected = j.mode == m, onClick = null) },
                            headlineContent = { Text(text.first) },
                            supportingContent = { Text(text.second) },
                            modifier = Modifier.selectable(selected = j.mode == m, role = Role.RadioButton, onClick = { j = j.copy(mode = m) }),
                        )
                    }
                }
                if (j.mode == BackupMode.MIRROR) {
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Text(
                            "Mirror deletes files in the target that are no longer in the source. It never deletes anything when a source folder is missing, empty or couldn't be read.",
                            Modifier.padding(14.dp, 12.dp), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (j.mode == BackupMode.TWO_WAY) {
                    Text(
                        "Files the target gets from elsewhere are copied into the source folders too.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Section("Schedule")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    Repeat.entries.forEachIndexed { i, r ->
                        SegmentedButton(selected = j.repeat == r, onClick = { j = j.copy(repeat = r) }, shape = SegmentedButtonDefaults.itemShape(i, Repeat.entries.size)) {
                            Text(when (r) { Repeat.HOURS_6 -> "6 h"; Repeat.HOURS_12 -> "12 h"; Repeat.DAILY -> "Daily"; Repeat.WEEKLY -> "Weekly" })
                        }
                    }
                }
                if (j.repeat == Repeat.WEEKLY) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").forEachIndexed { i, d ->
                            FilterChip(selected = j.dayOfWeek == i + 1, onClick = { j = j.copy(dayOfWeek = i + 1) }, label = { Text(d) })
                        }
                    }
                }
                if (j.repeat == Repeat.DAILY || j.repeat == Repeat.WEEKLY) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("At", style = MaterialTheme.typography.bodyLarge)
                        NumberMenu("%02d".format(j.hour), (0..23).toList()) { j = j.copy(hour = it) }
                        Text(":")
                        NumberMenu("%02d".format(j.minute), listOf(0, 15, 30, 45)) { j = j.copy(minute = it) }
                        Text("(Android may run it a little later)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                Section("Run only")
                Toggle("On Wi-Fi", "Network targets wait for an unmetered network", j.wifiOnly) { j = j.copy(wifiOnly = it) }
                Toggle("While charging", null, j.chargingOnly) { j = j.copy(chargingOnly = it) }

                if (!isNew) {
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete job", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }

    picking?.let { mode ->
        Dialog(onDismissRequest = { picking = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                FolderBrowser(
                    title = if (mode is Picking.Source) "Folder to back up" else "Back up to",
                    mode = BrowseMode.Folder,
                    confirmLabel = if (mode is Picking.Source) "Add this folder" else "Back up here",
                    start = (mode as? Picking.Target)?.start ?: VfsPath.local(StorageAccess.primaryStoragePath()),
                    onCancel = { picking = null },
                    onConfirm = { folder, _ ->
                        j = if (mode is Picking.Source) {
                            j.copy(sources = (j.sources + folder).distinct(), name = j.name.ifBlank { PathNames.name(folder) })
                        } else {
                            j.copy(target = folder)
                        }
                        picking = null
                    },
                )
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${job.name}”?") },
            text = { Text("The schedule and log are removed. Files already backed up stay where they are.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun targetIcon(p: VfsPath): ImageVector =
    dev.strata.files.net.Protocol.ofScheme(p.scheme)?.icon() ?: Icons.Default.PhoneAndroid

@Composable
private fun Section(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Toggle(title: String, body: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        supportingContent = body?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
    ) { Text(title) }
}

@Composable
private fun NumberMenu(label: String, values: List<Int>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(label) }
        DropdownMenu(open, { open = false }) {
            values.forEach { v -> DropdownMenuItem(text = { Text("%02d".format(v)) }, onClick = { onPick(v); open = false }) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistorySheet(job: BackupJob, runs: List<BackupRun>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text("${job.name} · log", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            items(runs) { r ->
                val ok = r.status == RunStatus.OK
                ListItem(
                    leadingContent = {
                        Icon(
                            if (ok) Icons.Default.CheckCircle else Icons.Default.ErrorOutline, null,
                            tint = if (ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                        )
                    },
                    supportingContent = {
                        val secs = ((r.finishedAt - r.startedAt) / 1000).coerceAtLeast(0)
                        Text(
                            buildString {
                                append("${r.copied} copied · ${r.unchanged} unchanged · ${context.size(r.bytes)} · ${secs}s")
                                r.message?.let { append("\n").append(it) }
                            },
                        )
                    },
                ) {
                    Text(DateUtils.formatDateTime(context, r.startedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR))
                }
            }
        }
    }
}
