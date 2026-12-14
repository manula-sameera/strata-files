package dev.strata.files.ui.components

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.strata.files.badges.FolderBadge
import dev.strata.files.data.LabelMark
import dev.strata.files.ui.theme.LocalFavouriteTint
import dev.strata.files.ui.theme.LocalLabelTints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.runtime.staticCompositionLocalOf
import dev.strata.files.data.ViewMode
import dev.strata.files.data.ViewSize
import dev.strata.files.data.ViewStyle
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Hidden entries (shown because "Show hidden" is on) are drawn at this alpha. */
private const val HIDDEN_ALPHA = 0.5f

/** Narrowest grid cell for an icon layout. */
fun gridCellWidth(size: ViewSize): Dp = when (size) {
    ViewSize.LARGE -> 136.dp
    ViewSize.MEDIUM -> 104.dp
    ViewSize.SMALL -> 76.dp
}

/** One cell of an icon layout. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EntryGridCell(
    e: VfsEntry,
    size: ViewSize,
    selected: Boolean,
    thumbnails: Boolean,
    badge: FolderBadge?,
    background: Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val tile = when (size) {
        ViewSize.LARGE -> 96.dp
        ViewSize.MEDIUM -> 72.dp
        ViewSize.SMALL -> 44.dp
    }
    Column(
        Modifier
            .padding(if (size == ViewSize.SMALL) 2.dp else 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else background)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(if (size == ViewSize.SMALL) 4.dp else 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (size == ViewSize.SMALL) 4.dp else 6.dp),
    ) {
        val fade = Modifier.alpha(if (e.isHidden && !selected) HIDDEN_ALPHA else 1f)
        FileTile(e, selected, thumbnails, size = tile, modifier = fade, badge = badge)
        Text(
            e.name,
            fade,
            style = when (size) {
                ViewSize.LARGE -> MaterialTheme.typography.labelLarge
                ViewSize.MEDIUM -> MaterialTheme.typography.labelMedium
                ViewSize.SMALL -> MaterialTheme.typography.labelSmall
            },
            maxLines = if (size == ViewSize.SMALL) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        LabelMarks(e.path)
    }
}

/** One row of a list or detail layout ([mode] must not be an icon layout). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EntryRow(
    e: VfsEntry,
    mode: ViewMode,
    selected: Boolean,
    thumbnails: Boolean,
    badge: FolderBadge?,
    background: Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val context = LocalContext.current
    val size = mode.size
    val tile = when (size) {
        ViewSize.LARGE -> 56.dp
        ViewSize.MEDIUM -> 44.dp
        ViewSize.SMALL -> 32.dp
    }
    val vertical = when (size) {
        ViewSize.LARGE -> 10.dp
        ViewSize.MEDIUM -> 8.dp
        ViewSize.SMALL -> 4.dp
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else background)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = vertical),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (size == ViewSize.SMALL) 10.dp else 14.dp),
    ) {
        val fade = Modifier.alpha(if (e.isHidden && !selected) HIDDEN_ALPHA else 1f)
        FileTile(e, selected, thumbnails, size = tile, modifier = fade, badge = badge)
        val nameStyle = when (size) {
            ViewSize.LARGE -> MaterialTheme.typography.titleMedium
            ViewSize.MEDIUM -> MaterialTheme.typography.bodyLarge
            ViewSize.SMALL -> MaterialTheme.typography.bodyMedium
        }
        val metaStyle = if (size == ViewSize.LARGE) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall
        when {
            // Small layouts: one line, details at the end.
            size == ViewSize.SMALL -> {
                Text(e.name, fade.weight(1f), style = nameStyle, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                if (mode.style == ViewStyle.DETAIL) {
                    Text(amountOf(e), fade.widthIn(min = 56.dp), style = MaterialTheme.typography.labelSmall, color = muted, textAlign = TextAlign.End, maxLines = 1)
                    Text(context.shortDate(e.lastModified), fade, style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1)
                } else if (!e.isDirectory) {
                    Text(context.size(e.size), fade, style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1)
                }
            }
            mode.style == ViewStyle.LIST -> Column(fade.weight(1f)) {
                Text(e.name, style = nameStyle, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                Text(context.entryMeta(e), style = metaStyle, color = muted, maxLines = 1)
            }
            else -> Column(fade.weight(1f)) {
                Text(
                    e.name, style = nameStyle, fontWeight = FontWeight.Medium,
                    maxLines = if (size == ViewSize.LARGE) 2 else 1, overflow = TextOverflow.MiddleEllipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(amountOf(e), style = metaStyle, color = muted, maxLines = 1)
                    Text(typeOf(e), Modifier.weight(1f), style = metaStyle, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(context.fullDate(e.lastModified), style = metaStyle, color = muted, maxLines = 1)
                }
            }
        }
        LabelMarks(e.path)
    }
}

/** Labels of the item at [path], as [LocalLabels] gives them: a star and a dot per colour. Nothing when unlabelled. */
@Composable
fun LabelMarks(path: VfsPath, modifier: Modifier = Modifier) {
    val mark = LabelMark(LocalLabels.current[path.toString()] ?: 0)
    if (mark.isEmpty) return
    val tints = LocalLabelTints.current
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        if (mark.favourite) Icon(Icons.Default.Star, "Favourite", Modifier.size(14.dp), tint = LocalFavouriteTint.current)
        mark.colors.forEach { c -> Box(Modifier.size(8.dp).background(tints[c], CircleShape)) }
    }
}

/** Labels of every labelled item (VFS URI to [LabelMark] bits); provided by the app's root. */
val LocalLabels = staticCompositionLocalOf<Map<String, Int>> { emptyMap() }

/** "12 items" for a local folder (counted off the main thread), the size for a file. */
@Composable
private fun amountOf(e: VfsEntry): String {
    val context = LocalContext.current
    if (!e.isDirectory) return context.size(e.size)
    val count by rememberItemCount(e)
    return count?.let { if (it == 1) "1 item" else "$it items" } ?: ""
}

@Composable
private fun rememberItemCount(e: VfsEntry) = produceState(itemCounts.get(e.countKey()), e.path, e.lastModified) {
    if (e.path.scheme != VfsPath.SCHEME_FILE) return@produceState
    val key = e.countKey()
    itemCounts.get(key)?.let { value = it; return@produceState }
    value = withContext(Dispatchers.IO) { File(e.path.path).list()?.size }?.also { itemCounts.put(key, it) }
}

private fun VfsEntry.countKey() = "$path|$lastModified"

/** Recently counted folders; the key holds the folder's modified time, which changes when its entries do. */
private val itemCounts = android.util.LruCache<String, Int>(1024)

private fun typeOf(e: VfsEntry): String = when {
    e.isDirectory -> "Folder"
    e.extension.isEmpty() -> "File"
    else -> e.extension.uppercase()
}

private fun Context.fullDate(millis: Long): String = DateUtils.formatDateTime(
    this, millis,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
)

private fun Context.shortDate(millis: Long): String = DateUtils.formatDateTime(
    this, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE or DateUtils.FORMAT_SHOW_YEAR,
)
