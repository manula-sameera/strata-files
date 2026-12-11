package dev.strata.files.ui.viewer

import android.app.WallpaperManager
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.strata.files.ui.properties.PropertiesSheet
import dev.strata.files.util.FileOpener
import dev.strata.files.vfs.VfsEntry
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import java.io.File

/** Full-screen image viewer: pinch/double-tap zoom, swipe between the folder's images. */
@Composable
fun ImageViewer(images: List<VfsEntry>, startIndex: Int, onBack: () -> Unit, onEdit: ((VfsEntry) -> Unit)? = null) {
    val context = LocalContext.current
    val pager = rememberPagerState(initialPage = startIndex.coerceIn(0, (images.size - 1).coerceAtLeast(0))) { images.size }
    var chrome by remember { mutableStateOf(true) }
    var info by remember { mutableStateOf<VfsEntry?>(null) }
    val current = images.getOrNull(pager.currentPage)

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
            ZoomableAsyncImage(
                model = File(images[page].path.path),
                contentDescription = images[page].name,
                modifier = Modifier.fillMaxSize(),
                onClick = { chrome = !chrome },
            )
        }
        AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).statusBarsPadding().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(current?.name.orEmpty(), color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Text("${pager.currentPage + 1} / ${images.size}", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        AnimatedVisibility(chrome, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).navigationBarsPadding().padding(8.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceEvenly,
            ) {
                val tint = Color.White
                IconButton(onClick = { current?.let { FileOpener.share(context, listOf(it.path)) } }) { Icon(Icons.Default.Share, "Share", tint = tint) }
                if (onEdit != null) IconButton(onClick = { current?.let(onEdit) }) { Icon(Icons.Default.Crop, "Crop and rotate", tint = tint) }
                IconButton(onClick = {
                    current?.let { img ->
                        // Hands the image to the system "Set as" picker (wallpaper, contact photo…).
                        val uri = FileOpener.uriFor(context, img.path)
                        val intent = WallpaperManager.getInstance(context).getCropAndSetWallpaperIntent(uri)
                        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                            .onFailure {
                                val attach = Intent(Intent.ACTION_ATTACH_DATA).setDataAndType(uri, FileOpener.mimeFor(img.path.name))
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                context.startActivity(Intent.createChooser(attach, "Set as").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                    }
                }) { Icon(Icons.Default.Wallpaper, "Set as wallpaper", tint = tint) }
                IconButton(onClick = { current?.let { FileOpener.open(context, it.path, chooser = true) } }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open with", tint = tint) }
                IconButton(onClick = { info = current }) { Icon(Icons.Default.Info, "Properties", tint = tint) }
            }
        }
    }
    info?.let { PropertiesSheet(listOf(it), onDismiss = { info = null }) }
}
