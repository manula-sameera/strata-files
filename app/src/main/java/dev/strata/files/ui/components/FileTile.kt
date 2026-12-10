package dev.strata.files.ui.components

import androidx.compose.foundation.background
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
fun FileTile(entry: VfsEntry, selected: Boolean, thumbnails: Boolean, size: Dp = 44.dp, modifier: Modifier = Modifier) {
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
    Box(modifier.size(size).clip(shape).background(tint.container), contentAlignment = Alignment.Center) {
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
}
