package dev.strata.files.ui.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.View
import android.annotation.SuppressLint
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.vfs.VfsEntry
import kotlinx.coroutines.delay

/**
 * Plays the tapped video and continues through the other videos of its folder.
 *
 * The top bar (back, edit, cast, rotate) shows and hides with the player's controls, so nothing covers the
 * picture while it plays; the system bars hide with them. Rotate locks the screen to the other orientation
 * until the player closes, when the app's own orientation comes back.
 *
 * Dragging sideways across the picture seeks: the jump shows while dragging and happens on release. Dragging
 * up or down changes the brightness on the left half and the volume on the right. The brightness is the player's
 * own and goes back when it closes; the volume is the phone's media volume. Two fingers zoom and move the picture, and
 * the size button steps through fit, cropped, stretched and 100% (see [VideoPicture]). A tap still shows and hides the controls.
 */
@OptIn(UnstableApi::class)
@SuppressLint("ClickableViewAccessibility") // The swipe listener passes taps on to PlayerView, which handles clicks.
@Composable
fun VideoPlayer(videos: List<VfsEntry>, startIndex: Int, onBack: () -> Unit, onCast: ((VfsEntry) -> Unit)? = null, onEdit: ((VfsEntry) -> Unit)? = null) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setMediaItems(videos.map { MediaItem.fromUri(context.app.streams.uriFor(it)) }, startIndex.coerceAtLeast(0), 0L)
            prepare()
            playWhenReady = true
        }
    }
    var controlsVisible by remember { mutableStateOf(true) }
    val picture = remember { VideoPicture(player) }
    /** Name of the size just picked, shown for a moment. */
    var sizeNote by remember { mutableStateOf<PictureSize?>(null) }
    LaunchedEffect(sizeNote) { if (sizeNote != null) { delay(1200); sizeNote = null } }
    var dragPreview by remember { mutableStateOf<DragPreview?>(null) }
    val brightness = remember(activity) { activity?.window?.let(::WindowBrightness) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    DisposableEffect(Unit) {
        val originalOrientation = activity?.requestedOrientation
        onDispose {
            player.release()
            brightness?.restore()
            if (activity != null && originalOrientation != null) activity.requestedOrientation = originalOrientation
        }
    }
    // Full screen while the controls are hidden; the bars come back with them (and when the player closes).
    DisposableEffect(activity, controlsVisible) {
        val window = activity?.window
        val insets = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        insets?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (controlsVisible) insets?.show(WindowInsetsCompat.Type.systemBars()) else insets?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { insets?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    setShowNextButton(videos.size > 1)
                    setShowPreviousButton(videos.size > 1)
                    setShowSubtitleButton(true)
                    keepScreenOn = true
                    setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> controlsVisible = v == View.VISIBLE })
                    val drag = PlayerDrag(player, ViewConfiguration.get(ctx).scaledTouchSlop, brightness, MediaVolume(ctx), picture) { dragPreview = it }
                    picture.attach(this)
                    setOnTouchListener { v, event -> drag.onTouch(v, event) }
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        val preview = dragPreview
        val note = sizeNote
        if (preview != null) {
            DragPreviewPill(preview, Modifier.align(Alignment.Center))
        } else if (note != null) {
            Pill(Modifier.align(Alignment.Center)) { Text(stringResource(note.label), color = Color.White, style = MaterialTheme.typography.titleMedium) }
        }
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    // A light scrim so the white icons read over bright frames.
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)))
                    .statusBarsPadding()
                    .displayCutoutPadding(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { picture.nextSize(); sizeNote = picture.size }) {
                    Icon(Icons.Default.AspectRatio, stringResource(R.string.video_size, stringResource(picture.size.label)), tint = Color.White)
                }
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
                if (activity != null) {
                    IconButton(onClick = {
                        activity.requestedOrientation = if (landscape) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        }
                    }) {
                        Icon(Icons.Default.ScreenRotation, if (landscape) "Rotate to portrait" else "Rotate to landscape", tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun Pill(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) { content() }
}

/** The pill shown over the picture while dragging: the seek jump, the zoom, or a bar for brightness or volume. */
@Composable
private fun DragPreviewPill(preview: DragPreview, modifier: Modifier = Modifier) {
    Pill(modifier) {
        when (preview) {
            is DragPreview.Seek -> Text(preview.text, color = Color.White, style = MaterialTheme.typography.headlineSmall)
            is DragPreview.Zoom -> Text(stringResource(R.string.video_zoom, (preview.factor * 100).roundToInt()), color = Color.White, style = MaterialTheme.typography.headlineSmall)
            is DragPreview.Brightness -> LevelBar(Icons.Default.BrightnessMedium, "Brightness", preview.fraction)
            is DragPreview.Volume -> LevelBar(
                if (preview.fraction == 0f) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                "Volume",
                preview.fraction,
            )
        }
    }
}

@Composable
private fun LevelBar(icon: ImageVector, label: String, fraction: Float) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, label, tint = Color.White)
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.width(140.dp),
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.3f),
            drawStopIndicator = {},
        )
        // Wide enough for "100%", so the pill keeps its size while the number changes.
        Text(
            "${(fraction * 100).roundToInt()}%",
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 48.dp),
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
