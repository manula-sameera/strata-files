package dev.strata.files.ui.home

import android.content.Context
import android.os.StatFs
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.data.AppSettings
import dev.strata.files.recent.RecentFiles
import dev.strata.files.storage.StorageRoot
import dev.strata.files.storage.StorageRoots
import dev.strata.files.ui.components.FileTile
import dev.strata.files.ui.components.size
import dev.strata.files.ui.main.volumeShortName
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shortcuts on the Home tab that open another tab or a full screen. */
enum class HomeTool { ANALYZER, NETWORK, CLOUD, TRASH, APPS, SEND, DOWNLOADS, ALL_TOOLS }

private data class Volume(val root: StorageRoot, val used: Long, val total: Long)

private data class HomeCategory(val category: FileCategory, @StringRes val label: Int, val icon: ImageVector)

private data class HomeToolItem(val tool: HomeTool, @StringRes val label: Int, val icon: ImageVector, val tint: FileCategory)

private val categories = listOf(
    HomeCategory(FileCategory.IMAGE, R.string.home_cat_images, Icons.Default.Image),
    HomeCategory(FileCategory.VIDEO, R.string.home_cat_video, Icons.Default.Movie),
    HomeCategory(FileCategory.AUDIO, R.string.home_cat_audio, Icons.Default.MusicNote),
    HomeCategory(FileCategory.DOCUMENT, R.string.home_cat_docs, Icons.Default.Description),
    HomeCategory(FileCategory.APK, R.string.home_cat_apps, Icons.Default.Android),
)

private val tools = listOf(
    HomeToolItem(HomeTool.ANALYZER, R.string.home_tool_analyser, Icons.Default.Analytics, FileCategory.FOLDER),
    HomeToolItem(HomeTool.NETWORK, R.string.home_tool_network, Icons.Default.Lan, FileCategory.DOCUMENT),
    HomeToolItem(HomeTool.CLOUD, R.string.home_tool_cloud, Icons.Default.Cloud, FileCategory.IMAGE),
    HomeToolItem(HomeTool.TRASH, R.string.home_tool_trash, Icons.Default.Delete, FileCategory.PDF),
    HomeToolItem(HomeTool.APPS, R.string.home_tool_apps, Icons.Default.Widgets, FileCategory.APK),
    HomeToolItem(HomeTool.SEND, R.string.home_tool_send, Icons.AutoMirrored.Filled.Send, FileCategory.AUDIO),
    HomeToolItem(HomeTool.DOWNLOADS, R.string.home_tool_downloads, Icons.Default.Download, FileCategory.VIDEO),
    HomeToolItem(HomeTool.ALL_TOOLS, R.string.home_tool_all, Icons.Default.GridView, FileCategory.ARCHIVE),
)

private fun loadVolumes(context: Context): List<Volume> = StorageRoots.list(context).map { root ->
    val stat = runCatching { StatFs(root.path.path) }.getOrNull()
    val total = stat?.totalBytes ?: root.totalBytes
    val free = stat?.availableBytes ?: root.freeBytes
    Volume(root, (total - free).coerceAtLeast(0), total)
}

/** Emits when MediaStore's file index changes (files added, removed or renamed), while collected. */
private fun mediaStoreChanges(context: Context) = callbackFlow {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { trySend(Unit) }
    }
    val uri = MediaStore.Files.getContentUri("external")
    val _ = runCatching { context.contentResolver.registerContentObserver(uri, true, observer) }
    awaitClose { context.contentResolver.unregisterContentObserver(observer) }
}

/** The Home tab: storage volumes, file categories, the newest files and a tools grid. */
@Composable
fun HomeScreen(
    onOpenFolder: (VfsPath) -> Unit,
    onOpenFile: (VfsEntry) -> Unit,
    onSearchCategory: (FileCategory) -> Unit,
    onTool: (HomeTool) -> Unit,
    modifier: Modifier = Modifier,
    onSeeAllRecent: () -> Unit = {},
    onOpenLabel: (dev.strata.files.data.LabelColor?) -> Unit = {},
) {
    val context = LocalContext.current
    val settings by context.app.settings.settings.collectAsStateWithLifecycle(AppSettings())
    var volumes by remember { mutableStateOf<List<Volume>>(emptyList()) }
    var recent by remember { mutableStateOf<List<VfsEntry>>(emptyList()) }
    // Reloads when the app comes back, when a task (copy, delete...) ends and when MediaStore sees new files,
    // so the cards stay current while Home stays on screen.
    var reload by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reload++ }
    LaunchedEffect(Unit) { context.app.tasks.finished.collect { reload++ } }
    LaunchedEffect(Unit) { mediaStoreChanges(context).collect { reload++ } }
    // Looks for a new release once per app start (unless turned off in Settings).
    LaunchedEffect(Unit) { context.app.updater.autoCheck() }
    val update by context.app.updater.state.collectAsStateWithLifecycle()
    LaunchedEffect(reload) {
        // Several changes in a row (a copy of many files) reload once.
        delay(300)
        volumes = withContext(Dispatchers.IO) { loadVolumes(context) }
        recent = runCatching { RecentFiles.load(context, 4) }.getOrDefault(emptyList())
    }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (update.available != null) dev.strata.files.ui.update.UpdateBanner()
        volumes.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { v -> StorageCard(v, { onOpenFolder(v.root.path) }, Modifier.weight(1f)) }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            categories.forEach { c -> CategoryTile(c, { onSearchCategory(c.category) }, Modifier.weight(1f)) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.home_recent), Modifier.weight(1f).padding(start = 4.dp),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                )
                TextButton(onClick = onSeeAllRecent) { Text(stringResource(R.string.home_see_all)) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in 0 until 4) {
                    val e = recent.getOrNull(i)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (e != null) {
                            Box(Modifier.fillMaxWidth().height(78.dp).clip(RoundedCornerShape(20.dp)).clickable { onOpenFile(e) }, contentAlignment = Alignment.Center) {
                                FileTile(e, selected = false, thumbnails = settings.thumbnails, size = 78.dp)
                            }
                            Text(
                                e.name, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
        dev.strata.files.ui.labels.LabelsSection(onOpen = onOpenLabel)
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(stringResource(R.string.home_tools), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                tools.chunked(4).forEach { rowItems ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        rowItems.forEach { t -> ToolTile(t, { onTool(t.tool) }, Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageCard(v: Volume, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val fraction = if (v.total > 0) (v.used.toFloat() / v.total).coerceIn(0f, 1f) else 0f
    Surface(onClick = onClick, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = modifier) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { fraction }, modifier = Modifier.size(52.dp), strokeWidth = 5.dp,
                    color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                Text("${(fraction * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            }
            Column(Modifier.weight(1f)) {
                Text(volumeShortName(v.root.kind) ?: v.root.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(R.string.home_free_of, context.size(v.total - v.used), context.size(v.total)),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CategoryTile(c: HomeCategory, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tint = LocalTypeTints.current[c.category]
    Column(modifier.clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
            Surface(color = tint.container, shape = RoundedCornerShape(18.dp), modifier = Modifier.size(52.dp)) {}
            Icon(c.icon, null, tint = tint.content)
        }
        Text(stringResource(c.label), style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

@Composable
private fun ToolTile(t: HomeToolItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tint = LocalTypeTints.current[t.tint]
    Column(modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            Surface(color = tint.container, shape = RoundedCornerShape(14.dp), modifier = Modifier.size(44.dp)) {}
            Icon(t.icon, null, tint = tint.content)
        }
        Text(stringResource(t.label), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
