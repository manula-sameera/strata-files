package dev.strata.files.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import dev.strata.files.badges.FolderBadge
import dev.strata.files.badges.InstalledApps
import dev.strata.files.badges.SystemFolder
import dev.strata.files.badges.resolveBadge
import dev.strata.files.storage.StorageRoots
import dev.strata.files.util.PathNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.FileTypes
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import java.io.File

fun FileCategory.icon(): ImageVector = when (this) {
    FileCategory.FOLDER -> Icons.Default.Folder
    FileCategory.IMAGE -> Icons.Default.Image
    FileCategory.AUDIO -> Icons.Default.Audiotrack
    FileCategory.VIDEO -> Icons.Default.Movie
    FileCategory.TEXT -> Icons.AutoMirrored.Filled.TextSnippet
    FileCategory.CODE -> Icons.Default.Code
    FileCategory.DOCUMENT -> Icons.Default.Description
    FileCategory.PDF -> Icons.Default.PictureAsPdf
    FileCategory.ARCHIVE -> Icons.Default.FolderZip
    FileCategory.APK -> Icons.Default.Android
    FileCategory.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
}

/**
 * Rounded tonal tile for a file. Selected tiles turn into a filled primary circle with a check,
 * as in the design canvas. Images and videos show a thumbnail when [thumbnails] is on.
 */
@Composable
fun FileTile(
    entry: VfsEntry,
    selected: Boolean,
    thumbnails: Boolean,
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
    badge: FolderBadge? = null,
) {
    val category = FileTypes.category(entry)
    val tint = LocalTypeTints.current[category]
    val shape = if (selected) CircleShape else RoundedCornerShape(size * 0.32f)
    if (selected) {
        Box(modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.onPrimary)
        }
        return
    }
    val canThumb = thumbnails && entry.path.scheme == VfsPath.SCHEME_FILE &&
        (category == FileCategory.IMAGE || category == FileCategory.VIDEO)
    Box(modifier.size(size)) {
    Box(Modifier.size(size).clip(shape).background(tint.container), contentAlignment = Alignment.Center) {
        if (canThumb) {
            SubcomposeAsyncImage(
                model = File(entry.path.path),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
                loading = { Icon(category.icon(), null, tint = tint.content) },
                error = { Icon(category.icon(), null, tint = tint.content) },
            )
        } else {
            Icon(category.icon(), null, tint = tint.content, modifier = Modifier.size(size * 0.5f))
        }
    }
    if (badge != null) {
        val badgeSize = when {
            size <= 44.dp -> 14.dp
            size >= 72.dp -> 26.dp
            else -> 22.dp
        }
        FolderBadgeMark(badge, badgeSize, Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp))
    }
    }
}

/** Bumped when installed apps may have changed; folder badges re-resolve. */
val badgeEpoch = mutableIntStateOf(0)

/**
 * The badge for a local folder, resolved off the main thread and remembered by path, or null for
 * files, remote folders and folders without a badge. [overrides] is `AppSettings.folderApps`.
 */
@Composable
fun rememberFolderBadge(entry: VfsEntry, overrides: Map<String, String> = emptyMap()): FolderBadge? {
    if (!entry.isDirectory || entry.path.scheme != VfsPath.SCHEME_FILE) return null
    val context = LocalContext.current
    val path = entry.path.path
    val epoch = badgeEpoch.intValue
    val override = overrides[path.trimEnd('/')]
    val key = "$epoch|$path|$override"
    // A row scrolling back in starts from the badge it had, instead of popping in again.
    val cached = badgeCache.get(key)
    val badge by produceState(cached?.badge, key) {
        // The state outlives a key change (a folder re-linked to another app): always set the new value.
        if (cached != null) { value = cached.badge; return@produceState }
        value = withContext(Dispatchers.IO) {
            // The volume list PathNames keeps; only a path it doesn't know asks StorageManager.
            val root = PathNames.volumeRootOf(entry.path)?.path ?: StorageRoots.rootOf(context, entry.path)?.path?.path
            root?.let { resolveBadge(path, it, InstalledApps.index(context), overrides) }
        }.also { badgeCache.put(key, CachedBadge(it)) }
    }
    return badge
}

/** A resolved badge, null meaning "no badge" (LruCache can't hold nulls). */
private class CachedBadge(val badge: FolderBadge?)

/** Recently resolved folder badges, by epoch, path and app override. */
private val badgeCache = android.util.LruCache<String, CachedBadge>(512)

@Composable
private fun FolderBadgeMark(badge: FolderBadge, size: Dp, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val ring = 2.dp
    when (badge) {
        is FolderBadge.System -> Box(
            modifier.size(size + ring * 2).clip(CircleShape).background(colors.surfaceContainerLowest),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(size).clip(CircleShape).background(colors.primary), contentAlignment = Alignment.Center) {
                Icon(badge.folder.glyph(), null, tint = colors.onPrimary, modifier = Modifier.size(size * 0.62f))
            }
        }
        is FolderBadge.App -> {
            val context = LocalContext.current
            val icon by produceState<ImageBitmap?>(null, badge.packageName, badgeEpoch.intValue) {
                value = InstalledApps.icon(context, badge.packageName)
            }
            val img = icon ?: return
            Box(
                modifier.size(size + ring * 2).clip(RoundedCornerShape(30)).background(colors.surfaceContainerLowest),
                contentAlignment = Alignment.Center,
            ) {
                Image(img, null, Modifier.size(size).clip(RoundedCornerShape(30)))
            }
        }
    }
}

private fun SystemFolder.glyph(): ImageVector = when (this) {
    SystemFolder.DCIM -> Icons.Default.PhotoCamera
    SystemFolder.DOWNLOAD -> Icons.Default.Download
    SystemFolder.PICTURES -> Icons.Default.Image
    SystemFolder.MOVIES -> Icons.Default.Movie
    SystemFolder.MUSIC, SystemFolder.RINGTONES, SystemFolder.ALARMS, SystemFolder.NOTIFICATIONS -> Icons.Default.MusicNote
    SystemFolder.PODCASTS -> Icons.Default.Podcasts
    SystemFolder.AUDIOBOOKS -> Icons.AutoMirrored.Filled.MenuBook
    SystemFolder.RECORDINGS -> Icons.Default.Mic
    SystemFolder.DOCUMENTS -> Icons.Default.Description
    SystemFolder.ANDROID -> Icons.Default.Android
}
