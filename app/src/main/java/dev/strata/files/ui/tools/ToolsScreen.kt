package dev.strata.files.ui.tools

import android.content.Context
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PhonelinkRing
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.strata.files.storage.StorageRoot
import dev.strata.files.storage.StorageRoots
import dev.strata.files.ui.analyzer.AnalyzerView
import dev.strata.files.ui.components.size
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.vfs.FileCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class Tool(val label: String, val icon: ImageVector, val category: FileCategory, val onClick: (() -> Unit)?)

@Composable
fun ToolsScreen(
    onTrash: () -> Unit,
    onSearch: () -> Unit,
    onTasks: () -> Unit,
    onPlayer: () -> Unit,
    onSettings: () -> Unit,
    onFtpServer: () -> Unit,
    onHttpShare: () -> Unit,
    onApps: () -> Unit,
    onRoot: () -> Unit,
    onBackup: () -> Unit,
    onEncrypt: () -> Unit,
    onHidden: () -> Unit,
    onGestures: () -> Unit,
    onAnalyze: (AnalyzerView) -> Unit,
    modifier: Modifier = Modifier,
    onDownloads: () -> Unit = {},
    onCast: () -> Unit = {},
    onTransfer: () -> Unit = {},
    onVaults: () -> Unit = {},
) {
    val context = LocalContext.current
    var root by remember { mutableStateOf<StorageRoot?>(null) }
    var usage by remember { mutableStateOf<Map<FileCategory, Long>>(emptyMap()) }
    LaunchedEffect(Unit) {
        root = withContext(Dispatchers.IO) { StorageRoots.list(context).firstOrNull() }
        usage = withContext(Dispatchers.IO) { runCatching { mediaUsage(context) }.getOrDefault(emptyMap()) }
    }

    // Tools without an onClick arrive in later milestones and render dimmed.
    val tools = listOf(
        Tool("Recycle bin", Icons.Default.DeleteOutline, FileCategory.PDF, onTrash),
        Tool("Search", Icons.AutoMirrored.Filled.ManageSearch, FileCategory.FOLDER, onSearch),
        Tool("Tasks", Icons.AutoMirrored.Filled.PlaylistPlay, FileCategory.DOCUMENT, onTasks),
        Tool("Music", Icons.Default.MusicNote, FileCategory.AUDIO, onPlayer),
        Tool("Apps", Icons.Default.Apps, FileCategory.APK, onApps),
        Tool("Cleaner", Icons.Default.CleaningServices, FileCategory.FOLDER) { onAnalyze(AnalyzerView.JUNK) },
        Tool("Duplicates", Icons.Default.ContentCopy, FileCategory.DOCUMENT) { onAnalyze(AnalyzerView.DUPLICATES) },
        Tool("FTP server", Icons.Default.Dns, FileCategory.ARCHIVE, onFtpServer),
        Tool("Share link", Icons.AutoMirrored.Filled.Send, FileCategory.IMAGE, onHttpShare),
        Tool("Cast", Icons.Default.Cast, FileCategory.VIDEO, onCast),
        Tool("Send files", Icons.Default.PhonelinkRing, FileCategory.IMAGE, onTransfer),
        Tool("Downloads", Icons.Default.Download, FileCategory.FOLDER, onDownloads),
        Tool("Backup", Icons.Default.Backup, FileCategory.APK, onBackup),
        Tool("Encrypt", Icons.Default.Lock, FileCategory.AUDIO, onEncrypt),
        Tool("Vaults", Icons.Default.Shield, FileCategory.FOLDER, onVaults),
        Tool("Root", Icons.Default.Security, FileCategory.PDF, onRoot),
        Tool("Hidden", Icons.Default.VisibilityOff, FileCategory.DOCUMENT, onHidden),
        Tool("Gestures", Icons.Default.Gesture, FileCategory.IMAGE, onGestures),
        Tool("Settings", Icons.Default.Settings, FileCategory.OTHER, onSettings),
    )

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Tools", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 4.dp))
        }
        item(span = { GridItemSpan(maxLineSpan) }) { root?.let { StorageCard(it, usage, onAnalyze = { onAnalyze(AnalyzerView.SUMMARY) }) } }
        items(tools) { t -> ToolCell(t) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageCard(root: StorageRoot, usage: Map<FileCategory, Long>, onAnalyze: () -> Unit) {
    val context = LocalContext.current
    val tints = LocalTypeTints.current
    val used = root.totalBytes - root.freeBytes
    val order = listOf(FileCategory.IMAGE, FileCategory.VIDEO, FileCategory.AUDIO, FileCategory.DOCUMENT)
    val other = (used - order.sumOf { usage[it] ?: 0L }).coerceAtLeast(0)
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(root.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text("${context.size(used)} of ${context.size(root.totalBytes)}", style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surface), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                (order.map { it to (usage[it] ?: 0L) } + (FileCategory.OTHER to other)).forEach { (cat, bytes) ->
                    val w = if (root.totalBytes > 0) bytes.toFloat() / root.totalBytes else 0f
                    if (w > 0.002f) Box(Modifier.weight(w).fillMaxSize().background(tints[cat].content))
                }
                val free = if (root.totalBytes > 0) root.freeBytes.toFloat() / root.totalBytes else 1f
                if (free > 0.002f) Spacer(Modifier.weight(free))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                (order + FileCategory.OTHER).forEach { cat ->
                    val bytes = if (cat == FileCategory.OTHER) other else usage[cat] ?: 0L
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(tints[cat].content))
                        Text("${cat.label()} ${context.size(bytes)}", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Button(onClick = onAnalyze) { Text("Analyse storage") }
        }
    }
}

private fun FileCategory.label() = when (this) {
    FileCategory.IMAGE -> "Images"
    FileCategory.VIDEO -> "Video"
    FileCategory.AUDIO -> "Audio"
    FileCategory.DOCUMENT -> "Docs"
    else -> "Other"
}

@Composable
private fun ToolCell(t: Tool) {
    val tint = LocalTypeTints.current[t.category]
    val enabled = t.onClick != null
    Surface(
        onClick = { t.onClick?.invoke() },
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier.height(96.dp).alpha(if (enabled) 1f else 0.45f),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(tint.container), contentAlignment = Alignment.Center) {
                Icon(t.icon, null, tint = tint.content, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(8.dp))
            Text(t.label, style = MaterialTheme.typography.labelLarge)
            if (!enabled) Text("Coming soon", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Bytes per media kind, summed by MediaStore. Documents are counted by MIME prefix. */
private fun mediaUsage(context: Context): Map<FileCategory, Long> {
    val uri = MediaStore.Files.getContentUri("external")
    val out = mutableMapOf<FileCategory, Long>()
    context.contentResolver.query(
        uri,
        arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.Files.FileColumns.MIME_TYPE, MediaStore.Files.FileColumns.SIZE),
        null, null, null,
    )?.use { c ->
        while (c.moveToNext()) {
            val cat = when (c.getInt(0)) {
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> FileCategory.IMAGE
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> FileCategory.VIDEO
                MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> FileCategory.AUDIO
                else -> {
                    val mime = c.getString(1).orEmpty()
                    if (mime.startsWith("application/pdf") || mime.contains("document") || mime.contains("msword") || mime.startsWith("text/")) FileCategory.DOCUMENT else null
                }
            } ?: continue
            out[cat] = (out[cat] ?: 0L) + c.getLong(2)
        }
    }
    return out
}
