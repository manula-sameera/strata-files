package dev.strata.files.ui.open

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.strata.files.R
import dev.strata.files.office.OfficeReader
import dev.strata.files.ui.OpenAs
import dev.strata.files.vfs.FileCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the user wants a file treated as, for picking viewers and apps ("Open as"). */
enum class OpenKind(val label: Int, val mime: String, val icon: ImageVector, val builtIns: List<BuiltInViewer>) {
    TEXT(R.string.open_kind_text, "text/plain", Icons.AutoMirrored.Filled.TextSnippet, listOf(BuiltInViewer.TEXT_EDITOR)),
    AUDIO(R.string.open_kind_audio, "audio/*", Icons.Default.Audiotrack, listOf(BuiltInViewer.MUSIC_PLAYER)),
    VIDEO(R.string.open_kind_video, "video/*", Icons.Default.Movie, listOf(BuiltInViewer.VIDEO_PLAYER)),
    IMAGE(R.string.open_kind_image, "image/*", Icons.Default.Image, listOf(BuiltInViewer.IMAGE_VIEWER)),
    PDF(R.string.open_kind_pdf, "application/pdf", Icons.Default.PictureAsPdf, listOf(BuiltInViewer.PDF_VIEWER)),
    DOCUMENT(R.string.open_kind_document, "*/*", Icons.Default.Description, listOf(BuiltInViewer.DOCUMENT_VIEWER)),
    ARCHIVE(R.string.open_kind_archive, "application/zip", Icons.Default.FolderZip, listOf(BuiltInViewer.ARCHIVE_VIEWER)),
    OTHER(R.string.open_kind_other, "*/*", Icons.AutoMirrored.Filled.InsertDriveFile, listOf(BuiltInViewer.HEX_VIEWER));

    /** Viewers offered on a plain tap: the hex viewer only makes sense when asked for through "Open as…". */
    val tapBuiltIns: List<BuiltInViewer> get() = if (this == OTHER) emptyList() else builtIns

    /** [tapBuiltIns] for one file: the document viewer only reads the zip-based office formats, not doc / xls / ppt. */
    fun tapBuiltInsFor(name: String): List<BuiltInViewer> =
        tapBuiltIns.filter { it != BuiltInViewer.DOCUMENT_VIEWER || OfficeReader.canRead(name) }

    companion object {
        fun of(category: FileCategory): OpenKind = when (category) {
            FileCategory.IMAGE -> IMAGE
            FileCategory.VIDEO -> VIDEO
            FileCategory.AUDIO -> AUDIO
            FileCategory.TEXT, FileCategory.CODE -> TEXT
            FileCategory.PDF -> PDF
            FileCategory.DOCUMENT -> DOCUMENT
            FileCategory.ARCHIVE -> ARCHIVE
            else -> OTHER
        }
    }
}

/** Strata's own viewers, offered first in the chooser. */
enum class BuiltInViewer(val label: Int, val icon: ImageVector, val openAs: OpenAs) {
    TEXT_EDITOR(R.string.builtin_text_editor, Icons.AutoMirrored.Filled.TextSnippet, OpenAs.TEXT),
    MUSIC_PLAYER(R.string.builtin_music_player, Icons.Default.Audiotrack, OpenAs.AUDIO),
    VIDEO_PLAYER(R.string.builtin_video_player, Icons.Default.Movie, OpenAs.VIDEO),
    IMAGE_VIEWER(R.string.builtin_image_viewer, Icons.Default.Image, OpenAs.IMAGE),
    HEX_VIEWER(R.string.builtin_hex_viewer, Icons.Default.DataObject, OpenAs.HEX),
    PDF_VIEWER(R.string.builtin_pdf_viewer, Icons.Default.PictureAsPdf, OpenAs.PDF),
    DOCUMENT_VIEWER(R.string.builtin_document_viewer, Icons.Default.Description, OpenAs.DOCUMENT),
    ARCHIVE_VIEWER(R.string.builtin_archive_viewer, Icons.Default.FolderZip, OpenAs.ARCHIVE),
}

/** Another installed app that can view a file. [id] is what "always use" stores. */
data class AppTarget(val label: String, val packageName: String, val activity: String) {
    val id: String get() = "$packageName/$activity"
    val component: ComponentName get() = ComponentName(packageName, activity)

    companion object {
        /** Value stored for "always use Strata's own viewer". */
        const val BUILT_IN = "builtin"

        fun fromId(id: String): ComponentName? =
            id.split('/', limit = 2).takeIf { it.size == 2 && it.all(String::isNotEmpty) }?.let { ComponentName(it[0], it[1]) }
    }
}

/** Installed apps (not Strata) that handle ACTION_VIEW for [mime], sorted by name. Call off the main thread. */
fun appsFor(context: Context, mime: String): List<AppTarget> {
    val pm = context.packageManager
    // A content URI makes apps that only accept content:// (most of them, for files from other apps) match.
    val probe = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://${context.packageName}.files/probe"), mime)
    val infos = if (Build.VERSION.SDK_INT >= 33) {
        pm.queryIntentActivities(probe, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
    } else {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
    }
    return infos
        .filter { it.activityInfo.packageName != context.packageName }
        .map { AppTarget(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
        .distinctBy { it.id }
        .sortedBy { it.label.lowercase() }
}

/** "Open as": the type to treat the file as; the chooser follows. */
@Composable
fun OpenAsDialog(fileName: String, onPick: (OpenKind) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.open_as_title)) },
        text = {
            Column {
                Text(fileName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                OpenKind.entries.forEach { kind ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).clickable { onPick(kind) }.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(kind.icon, null, tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(kind.label), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Strata's own "Open with" window: [builtIns] first, then installed apps for [mime].
 * With [alwaysFor], a checkbox makes the choice the default for that type of file.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenWithSheet(
    fileName: String,
    builtIns: List<BuiltInViewer>,
    mime: String,
    /** The file type an "always use" choice is remembered for; null hides the checkbox. */
    alwaysFor: FileCategory?,
    onBuiltIn: (BuiltInViewer, always: Boolean) -> Unit,
    onApp: (AppTarget, always: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var always by remember { mutableStateOf(false) }
    val apps by produceState<List<AppTarget>?>(null, mime) { value = withContext(Dispatchers.IO) { appsFor(context, mime) } }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding()) {
            Text(stringResource(R.string.open_with), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
            Text(fileName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(builtIns) { viewer ->
                    TargetRow(stringResource(viewer.label), stringResource(R.string.builtin_subtitle), onClick = { onBuiltIn(viewer, always) }) {
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                            Icon(viewer.icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                }
                if (builtIns.isNotEmpty()) item { HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) }
                val list = apps
                when {
                    list == null -> item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                    list.isEmpty() -> item {
                        Text(stringResource(R.string.open_no_apps), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
                    }
                    else -> items(list, key = { it.id }) { app ->
                        TargetRow(app.label, null, onClick = { onApp(app, always) }) { AppIcon(app) }
                    }
                }
            }
            if (alwaysFor != null) {
                Row(
                    Modifier.fillMaxWidth().clickable { always = !always }.padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = always, onCheckedChange = { always = it })
                    Text(stringResource(R.string.open_always, stringResource(typeLabel(alwaysFor))), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** Name of a file type in "Always use this for … files". */
private fun typeLabel(c: FileCategory): Int = when (c) {
    FileCategory.IMAGE -> R.string.type_image
    FileCategory.VIDEO -> R.string.type_video
    FileCategory.AUDIO -> R.string.type_audio
    FileCategory.TEXT -> R.string.type_text
    FileCategory.CODE -> R.string.type_code
    FileCategory.DOCUMENT -> R.string.type_document
    FileCategory.PDF -> R.string.type_pdf
    FileCategory.ARCHIVE -> R.string.type_archive
    FileCategory.APK -> R.string.type_apk
    FileCategory.FOLDER, FileCategory.OTHER -> R.string.type_other
}

@Composable
private fun TargetRow(title: String, subtitle: String?, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        icon()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AppIcon(app: AppTarget) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { 40.dp.roundToPx() }
    val bitmap by produceState<ImageBitmap?>(null, app.id) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getActivityIcon(app.component).toBitmap(px, px).asImageBitmap() }.getOrNull()
        }
    }
    val b = bitmap
    if (b != null) Image(b, null, Modifier.size(40.dp)) else Box(Modifier.size(40.dp))
}
