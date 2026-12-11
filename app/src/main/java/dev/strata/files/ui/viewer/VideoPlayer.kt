package dev.strata.files.ui.viewer

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import dev.strata.files.vfs.VfsEntry
import java.io.File

/** Plays the tapped video and continues through the other videos of its folder. */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(videos: List<VfsEntry>, startIndex: Int, onBack: () -> Unit, onCast: ((VfsEntry) -> Unit)? = null, onEdit: ((VfsEntry) -> Unit)? = null) {
    val context = LocalContext.current
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setMediaItems(videos.map { MediaItem.fromUri(Uri.fromFile(File(it.path.path))) }, startIndex.coerceAtLeast(0), 0L)
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(Unit) { onDispose { player.release() } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    setShowNextButton(videos.size > 1)
                    setShowPreviousButton(videos.size > 1)
                    setShowSubtitleButton(true)
                    keepScreenOn = true
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).statusBarsPadding()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
        }
        Row(Modifier.align(Alignment.TopEnd).statusBarsPadding()) {
            if (onEdit != null) {
                IconButton(onClick = { player.pause(); videos.getOrNull(player.currentMediaItemIndex)?.let(onEdit) }) {
                    Icon(Icons.Default.ContentCut, "Edit video", tint = Color.White)
                }
            }
            if (onCast != null) {
                IconButton(onClick = { player.pause(); videos.getOrNull(player.currentMediaItemIndex)?.let(onCast) }) {
                    Icon(Icons.Default.Cast, "Play on TV", tint = Color.White)
                }
            }
        }
    }
}
