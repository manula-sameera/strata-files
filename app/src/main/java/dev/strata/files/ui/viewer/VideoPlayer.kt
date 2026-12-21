package dev.strata.files.ui.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.View
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.math.min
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
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import dev.strata.files.app
import dev.strata.files.vfs.VfsEntry

/**
 * Plays the tapped video and continues through the other videos of its folder.
 *
 * The top bar (back, edit, cast, rotate) shows and hides with the player's controls, so nothing covers the
 * picture while it plays; the system bars hide with them. Rotate locks the screen to the other orientation
 * until the player closes, when the app's own orientation comes back.
 *
 * Dragging sideways across the picture seeks: the jump shows while dragging and happens on release. A tap still
 * shows and hides the controls.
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
    var seekPreview by remember { mutableStateOf<String?>(null) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    DisposableEffect(Unit) {
        val originalOrientation = activity?.requestedOrientation
        onDispose {
            player.release()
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
                    val swipe = SwipeSeek(player, ViewConfiguration.get(ctx).scaledTouchSlop) { seekPreview = it }
                    setOnTouchListener { v, event -> swipe.onTouch(v, event) }
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        seekPreview?.let { text ->
            Text(
                text,
                color = Color.White,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            )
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

/**
 * Seeks by dragging sideways: the full width of the view is two minutes (or the whole video when shorter).
 * Vertical drags and taps are left to the player view, so the controls still toggle on a tap.
 */
private class SwipeSeek(private val player: Player, private val slop: Int, private val onPreview: (String?) -> Unit) {
    private var downX = 0f
    private var downY = 0f
    private var start = 0L
    private var target = 0L
    private var seeking = false

    fun onTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; seeking = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                val dy = e.y - downY
                val duration = player.duration
                if (!seeking && abs(dx) > slop * 2 && abs(dx) > abs(dy) * 2 && player.isCurrentMediaItemSeekable && duration != C.TIME_UNSET) {
                    seeking = true
                    start = player.currentPosition
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (seeking) {
                    val span = min(duration, 120_000L).coerceAtLeast(1L)
                    target = (start + (dx / v.width.coerceAtLeast(1) * span).toLong()).coerceIn(0L, duration)
                    val delta = (target - start) / 1000
                    onPreview("${if (delta < 0) "−" else "+"}${clock(abs(delta) * 1000)}\n${clock(target)} / ${clock(duration)}")
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (seeking) {
                seeking = false
                onPreview(null)
                if (e.actionMasked == MotionEvent.ACTION_UP) player.seekTo(target)
                return true
            }
        }
        return false
    }

    private fun clock(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = total % 3600 / 60
        val sec = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
