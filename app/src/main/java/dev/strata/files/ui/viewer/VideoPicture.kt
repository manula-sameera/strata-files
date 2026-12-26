package dev.strata.files.ui.viewer

import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import dev.strata.files.R
import kotlin.math.abs
import kotlin.math.max

/** How the picture fills the screen; the button steps through them in this order. */
internal enum class PictureSize(@param:StringRes val label: Int) {
    FIT(R.string.video_size_fit),
    CROP(R.string.video_size_crop),
    STRETCH(R.string.video_size_stretch),
    /** One video pixel per screen pixel. */
    ORIGINAL(R.string.video_size_original);

    val next: PictureSize get() = entries[(ordinal + 1) % entries.size]
}

internal data class PictureScale(val x: Float, val y: Float)

/**
 * Scale for a picture laid out at [w] x [h] (fitted to the screen) in a [screenW] x [screenH] player. [videoW] and
 * [videoH] are the video's own size in square pixels, 0 while unknown.
 */
internal fun pictureScale(size: PictureSize, w: Float, h: Float, screenW: Float, screenH: Float, videoW: Float, videoH: Float): PictureScale {
    if (w <= 0f || h <= 0f) return PictureScale(1f, 1f)
    return when (size) {
        PictureSize.FIT -> PictureScale(1f, 1f)
        PictureSize.CROP -> max(screenW / w, screenH / h).let { PictureScale(it, it) }
        PictureSize.STRETCH -> PictureScale(screenW / w, screenH / h)
        PictureSize.ORIGINAL -> if (videoW > 0f && videoH > 0f) PictureScale(videoW / w, videoH / h) else PictureScale(1f, 1f)
    }
}

/** Keeps [pan] from pulling an edge of the picture past the screen's; a picture that fits stays centred. */
internal fun clampPan(pan: Float, picture: Float, screen: Float): Float {
    val room = ((picture - screen) / 2f).coerceAtLeast(0f)
    return pan.coerceIn(-room, room)
}

/** The pan after zooming by [ratio] around [focus] (measured from the middle of the screen), so that point stays put. */
internal fun panAround(pan: Float, focus: Float, ratio: Float): Float = focus - (focus - pan) * ratio

/**
 * Size, zoom and position of the video picture. The player view lays the picture out to fit, and this scales only
 * the video surface, so subtitles and controls keep their place and size.
 */
@OptIn(UnstableApi::class)
internal class VideoPicture(private val player: Player) {
    var size by mutableStateOf(PictureSize.FIT)
        private set

    /** Pinch zoom on top of [size]; 1 is none. */
    var zoom = 1f
        private set
    private var panX = 0f
    private var panY = 0f
    private var view: PlayerView? = null

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) = apply()
        // The size chosen stays for the next video, a zoom into one picture does not.
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = resetZoom()
    }

    fun attach(view: PlayerView) {
        this.view = view
        // The picture may grow out of the frame that fits it.
        view.clipChildren = false
        (view.videoSurfaceView?.parent as? ViewGroup)?.clipChildren = false
        val onLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> apply() }
        view.addOnLayoutChangeListener(onLayout)
        view.videoSurfaceView?.addOnLayoutChangeListener(onLayout)
        player.addListener(listener)
    }

    fun nextSize() {
        size = size.next
        resetZoom()
    }

    /** Two fingers moved: zoom by [ratio] around ([focusX], [focusY]) in the view, then shift by ([dx], [dy]). */
    fun zoomBy(ratio: Float, focusX: Float, focusY: Float, dx: Float, dy: Float) {
        val v = view ?: return
        val target = (zoom * ratio).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val real = target / zoom
        zoom = target
        panX = panAround(panX, focusX - v.width / 2f, real) + dx
        panY = panAround(panY, focusY - v.height / 2f, real) + dy
        apply()
    }

    /** Fingers lifted: a zoom that is almost none becomes none. */
    fun settle() {
        if (abs(zoom - 1f) < 0.05f) resetZoom()
    }

    private fun resetZoom() {
        zoom = 1f
        panX = 0f
        panY = 0f
        apply()
    }

    private fun apply() {
        val v = view ?: return
        val surface = v.videoSurfaceView ?: return
        if (surface.width == 0 || surface.height == 0) return
        val video = player.videoSize
        val base = pictureScale(
            size, surface.width.toFloat(), surface.height.toFloat(), v.width.toFloat(), v.height.toFloat(),
            video.width * video.pixelWidthHeightRatio, video.height.toFloat(),
        )
        val sx = base.x * zoom
        val sy = base.y * zoom
        panX = clampPan(panX, surface.width * sx, v.width.toFloat())
        panY = clampPan(panY, surface.height * sy, v.height.toFloat())
        surface.scaleX = sx
        surface.scaleY = sy
        surface.translationX = panX
        surface.translationY = panY
    }

    private companion object {
        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 8f
    }
}
