package dev.strata.files.ui.apps

import android.content.Context
import android.text.format.DateUtils
import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.apps.AppInfo
import dev.strata.files.apps.Apps
import dev.strata.files.tasks.TaskKind
import dev.strata.files.ui.components.relativeDate
import dev.strata.files.ui.components.size
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.util.FileOpener
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import dev.strata.files.vfs.bestEffort

private enum class AppSort(val label: String) { SIZE("Size"), NAME("Name"), UPDATED("Updated"), USED("Last used") }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AppManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = context.app
    var apps by remember { mutableStateOf<List<AppInfo>?>(null) }
    var backups by remember { mutableStateOf<List<File>>(emptyList()) }
    var usageAccess by remember { mutableStateOf(Apps.hasUsageAccess(context)) }
    var reload by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    var sort by remember { mutableStateOf(AppSort.SIZE) }
    var query by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var details by remember { mutableStateOf<AppInfo?>(null) }
    var backupFile by remember { mutableStateOf<File?>(null) }

    // Coming back from an uninstall dialog or the usage-access page: refresh.
    LifecycleResumeEffect(Unit) {
        val now = Apps.hasUsageAccess(context)
        if (now != usageAccess || apps != null) { usageAccess = now; reload++ }
        onPauseOrDispose { }
    }
    LaunchedEffect(reload) {
        apps = withContext(Dispatchers.IO) { runCatching { Apps.list(context) }.getOrDefault(emptyList()) }
        backups = withContext(Dispatchers.IO) { Apps.backups() }
        selected = selected.filterTo(mutableSetOf()) { p -> apps?.any { it.packageName == p } == true }
    }
    LaunchedEffect(Unit) { c.tasks.finished.collect { backups = withContext(Dispatchers.IO) { Apps.backups() } } }

    val all = apps.orEmpty()
    val user = all.filterNot { it.isSystem }
    val system = all.filter { it.isSystem }
    val backedUp = backups.map { it.name }.toSet()
    val shown = (if (tab == 0) user else system)
        .filter { q -> query.isNullOrBlank() || q.label.contains(query!!, true) || q.packageName.contains(query!!, true) }
        .let { list ->
            when (sort) {
                AppSort.SIZE -> list.sortedByDescending { it.sizeBytes }
                AppSort.NAME -> list.sortedBy { it.label.lowercase() }
                AppSort.UPDATED -> list.sortedByDescending { it.updatedAt }
                AppSort.USED -> list.sortedByDescending { it.lastUsed ?: 0 }
            }
        }
    val chosen = all.filter { it.packageName in selected }

    fun backup(list: List<AppInfo>) {
        val title = if (list.size == 1) "Backing up ${list[0].label}" else "Backing up ${list.size} apps"
        c.tasks.start(TaskKind.COPY, title) { ctx ->
            val failures = mutableListOf<Pair<VfsPath, String>>()
            list.forEach { a ->
                runCatching { Apps.backup(a, Apps.backupDir(), ctx::progress) }
                    .onFailure { if (it is kotlin.coroutines.cancellation.CancellationException) throw it; failures += VfsPath.local(a.apks.first().path) to (it.message ?: "error") }
            }
            OperationResult(list.size - failures.size, 0, failures)
        }
    }

    fun share(a: AppInfo) {
        c.tasks.start(TaskKind.COPY, "Preparing ${a.label}") { ctx ->
            val dir = File(context.cacheDir, "app-share").apply { deleteRecursively(); mkdirs() }
            val f = Apps.backup(a, dir, ctx::progress)
            withContext(Dispatchers.Main) { FileOpener.share(context, listOf(VfsPath.local(f.absolutePath))) }
            OperationResult(1, 0, emptyList())
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (query == null) {
                        Text("Apps", fontWeight = FontWeight.SemiBold)
                    } else {
                        OutlinedTextField(query!!, { query = it }, singleLine = true, placeholder = { Text("Search apps") }, modifier = Modifier.fillMaxWidth())
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { query = if (query == null) "" else null }) {
                        Icon(if (query == null) Icons.Default.Search else Icons.Default.Close, if (query == null) "Search apps" else "Close search")
                    }
                    if (tab < 2) {
                        var open by remember { mutableStateOf(false) }
                        Box {
                            OutlinedButton(onClick = { open = true }, contentPadding = PaddingValues(start = 12.dp, end = 6.dp)) {
                                Text(sort.label)
                                Icon(Icons.Default.ArrowDropDown, null)
                            }
                            DropdownMenu(open, { open = false }) {
                                AppSort.entries.filter { it != AppSort.USED || usageAccess }.forEach { s ->
                                    DropdownMenuItem(text = { Text(s.label) }, onClick = { sort = s; open = false }, trailingIcon = { if (s == sort) Icon(Icons.Default.Check, null) })
                                }
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab) {
                listOf("User · ${user.size}", "System · ${system.size}", "Backups · ${backups.size}").forEachIndexed { i, label ->
                    Tab(selected = tab == i, onClick = { tab = i; selected = emptySet() }, text = { Text(label, fontWeight = FontWeight.SemiBold) })
                }
            }
            if (!usageAccess && tab < 2) {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
                    Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Sizes count APK files only. Allow usage access for full sizes and last-used dates.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { bestEffort { context.startActivity(Apps.usageAccessIntent()) } }) { Text("Allow") }
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                when {
                    apps == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    tab == 2 -> BackupList(backups, onOpen = { backupFile = it })
                    else -> Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.padding(12.dp).fillMaxSize()) {
                        LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = if (chosen.isEmpty()) 4.dp else 88.dp)) {
                            items(shown, key = { it.packageName }) { a ->
                                val on = a.packageName in selected
                                fun toggle() { selected = if (on) selected - a.packageName else selected + a.packageName }
                                AppRow(
                                    a, on, backedUp = a.backupName in backedUp,
                                    modifier = Modifier.combinedClickable(
                                        onClick = { if (selected.isNotEmpty()) toggle() else details = a },
                                        onLongClick = ::toggle,
                                    ),
                                )
                            }
                        }
                    }
                }
                if (chosen.isNotEmpty() && tab < 2) {
                    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.inverseSurface, modifier = Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 16.dp).fillMaxWidth()) {
                        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${chosen.size} selected · ${context.size(chosen.sumOf { it.sizeBytes })}", color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.weight(1f).padding(start = 10.dp))
                            Surface(onClick = { backup(chosen); selected = emptySet() }, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.inversePrimary) {
                                Text("Back up APK", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp))
                            }
                            Surface(onClick = { chosen.forEach { Apps.uninstall(context, it.packageName) }; selected = emptySet() }, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.errorContainer) {
                                Text("Uninstall", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    details?.let { a ->
        AppSheet(
            a,
            onDismiss = { details = null },
            onBackup = { backup(listOf(a)); details = null },
            onShare = { share(a); details = null },
        )
    }
    backupFile?.let { f ->
        BackupSheet(f, onDismiss = { backupFile = null }, onDeleted = { backupFile = null; reload++ })
    }
}

private val iconCache = LruCache<String, ImageBitmap>(200)

@Composable
private fun AppIcon(packageName: String, sizeDp: Int = 40) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { sizeDp.dp.roundToPx() }
    val bmp by produceState(iconCache.get(packageName), packageName) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching { context.packageManager.getApplicationIcon(packageName).toBitmap(px, px).asImageBitmap() }.getOrNull()
            }?.also { iconCache.put(packageName, it) }
        }
    }
    val b = bmp
    if (b != null) {
        Image(b, null, Modifier.size(sizeDp.dp))
    } else {
        val tint = LocalTypeTints.current[FileCategory.APK]
        Box(Modifier.size(sizeDp.dp).clip(RoundedCornerShape(12.dp)).background(tint.container), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Android, null, tint = tint.content)
        }
    }
}

@Composable
private fun AppRow(a: AppInfo, selected: Boolean, backedUp: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val tints = LocalTypeTints.current
    Row(
        modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (selected) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.onPrimary)
            }
        } else {
            AppIcon(a.packageName)
        }
        Column(Modifier.weight(1f)) {
            Text(a.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(appMeta(context, a), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (backedUp) {
            val t = tints[FileCategory.CODE]
            Text("Backed up", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = t.content, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(t.container).padding(horizontal = 6.dp, vertical = 3.dp))
        }
        Text(context.size(a.sizeBytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(60.dp), maxLines = 1)
    }
}

private fun appMeta(context: Context, a: AppInfo): String {
    val version = a.versionName.ifEmpty { a.versionCode.toString() }
    val day = 24L * 3600 * 1000
    val used = a.lastUsed?.let { t ->
        val days = (System.currentTimeMillis() - t) / day
        when {
            days < 1 -> "used today"
            days < 2 -> "used yesterday"
            days >= 60 -> "not used in $days days"
            else -> "used ${context.relativeDate(t)}"
        }
    }
    return "$version · ${used ?: "updated ${context.relativeDate(a.updatedAt)}"}"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AppSheet(a: AppInfo, onDismiss: () -> Unit, onBackup: () -> Unit, onShare: () -> Unit) {
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                AppIcon(a.packageName, 56)
                Column {
                    Text(a.label, style = MaterialTheme.typography.titleLarge)
                    Text(a.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val date = { t: Long -> DateUtils.formatDateTime(context, t, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR) }
            Info("Version", "${a.versionName} (${a.versionCode})")
            Info("APK", context.size(a.apkBytes) + if (a.hasSplits) " · base + ${a.apks.size - 1} splits" else "")
            a.totalBytes?.let { Info("Total", context.size(it) + " with data and cache") }
            Info("Installed", date(a.installedAt))
            Info("Updated", date(a.updatedAt))
            a.lastUsed?.let { Info("Last used", date(it)) }
            Info("Type", if (a.isSystem) "System app" else "User app")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (a.launchable) FilledTonalButton(onClick = { Apps.launch(context, a.packageName); onDismiss() }) { Text("Open") }
                FilledTonalButton(onClick = onBackup) { Text("Back up APK") }
                FilledTonalButton(onClick = onShare) { Text("Share") }
                FilledTonalButton(onClick = { Apps.openInStore(context, a.packageName) }) { Text("Store") }
                FilledTonalButton(onClick = { Apps.openAppInfo(context, a.packageName) }) { Text("App info") }
                OutlinedButton(onClick = { Apps.uninstall(context, a.packageName); onDismiss() }) { Text("Uninstall") }
            }
        }
    }
}

@Composable
private fun Info(label: String, value: String) {
    Row {
        Text(label, Modifier.width(96.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun BackupList(files: List<File>, onOpen: (File) -> Unit) {
    val context = LocalContext.current
    if (files.isEmpty()) {
        Text(
            "No backups yet. Select apps and tap Back up APK; files go to ${Apps.backupDir().path.removePrefix(dev.strata.files.storage.StorageAccess.primaryStoragePath()).trimStart('/')}.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(24.dp),
        )
        return
    }
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.padding(12.dp).fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(vertical = 4.dp)) {
            items(files, key = { it.path }) { f ->
                dev.strata.files.ui.components.SimpleEntryRow(
                    entry = dev.strata.files.vfs.VfsEntry(VfsPath.local(f.absolutePath), false, f.length(), f.lastModified()),
                    subtitle = "${context.size(f.length())} · ${context.relativeDate(f.lastModified())}${if (f.name.endsWith(".apks", true)) " · split APKs" else ""}",
                    onClick = { onOpen(f) },
                    thumbnails = false,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BackupSheet(f: File, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val context = LocalContext.current
    val c = context.app
    var confirmDelete by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(f.name, style = MaterialTheme.typography.titleLarge)
            Text(context.size(f.length()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    if (f.name.endsWith(".apks", true)) {
                        c.tasks.start(TaskKind.OTHER, "Installing ${f.name}") { ctx ->
                            Apps.installSplits(context, f, ctx::progress)
                            OperationResult(1, 0, emptyList())
                        }
                    } else {
                        FileOpener.open(context, VfsPath.local(f.absolutePath), mimeOverride = "application/vnd.android.package-archive")
                    }
                    onDismiss()
                }) { Text("Install") }
                FilledTonalButton(onClick = { FileOpener.share(context, listOf(VfsPath.local(f.absolutePath))); onDismiss() }) { Text("Share") }
                OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${f.name}?") },
            text = { Text("This can't be undone.") },
            confirmButton = { TextButton(onClick = { f.delete(); confirmDelete = false; onDeleted() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}
