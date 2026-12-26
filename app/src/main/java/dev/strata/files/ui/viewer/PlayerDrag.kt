package dev.strata.files.ui.viewer

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.Window
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** What a drag across the picture changes; null until it has moved far enough in one direction to tell. */
internal enum class DragKind { Seek, Brightness, Volume }

/** What the player shows over the picture during a drag. */
internal sealed interface DragPreview {
    data class Seek(val text: String) : DragPreview
    /** [fraction] is 0..1. */
    data class Brightness(val fraction: Float) : DragPreview
    data class Volume(val fraction: Float) : DragPreview
    /** Pinch zoom; 1 is none. */
    data class Zoom(val factor: Float) : DragPreview
}

/**
 * Sideways seeks; up or down changes brightness on the left half ([downX] is where the finger landed) and volume
 * on the right. Diagonal movement stays undecided, so a sloppy tap or drag changes nothing.
 */
internal fun dragKind(downX: Float, dx: Float, dy: Float, width: Int, slop: Int): DragKind? = when {
    abs(dx) > slop * 2 && abs(dx) > abs(dy) * 2 -> DragKind.Seek
    abs(dy) > slop * 2 && abs(dy) > abs(dx) * 2 -> if (downX < width / 2f) DragKind.Brightness else DragKind.Volume
    else -> null
}

/** Moves a 0..1 level by [dy] pixels (up is negative and raises it); [range] pixels cover the whole scale. */
internal fun dragLevel(level: Float, dy: Float, range: Float): Float = (level - dy / range.coerceAtLeast(1f)).coerceIn(0f, 1f)

/**
 * One-finger drags across the picture: seek, brightness or volume, whichever [dragKind] says, until the finger
 * lifts. Seeking covers two minutes (or the whole video when shorter) over the full width and happens on release;
 * brightness and volume follow the finger. A second finger landing before the drag has a direction makes it a pinch,
 * which zooms and moves the picture until every finger lifts. Taps are left to the player view, so the controls still toggle.
 */
internal class PlayerDrag(
    private val player: Player,
    private val slop: Int,
    private val brightness: WindowBrightness?,
    private val volume: MediaVolume,
    private val picture: VideoPicture,
    private val onPreview: (DragPreview?) -> Unit,
) {
    private var pointer = 0
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var verticalAllowed = true
    private var kind: DragKind? = null
    private var ended = false
    private var seekStart = 0L
    private var seekTarget = 0L
    private var level = 0f

    /** Two fingers are (or were, until all lift) on the picture. */
    private var pinching = false
    /** The fingers moved enough to mean it; a two-finger tap changes nothing. */
    private var pinchStarted = false
    private var pinchX = 0f
    private var pinchY = 0f
    private var pinchSpan = 0f

    /** True when the event belongs to a drag and must not reach the player view. */
    fun onTouch(v: View, e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) pinching = false
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && kind == null && !pinching) {
            pinching = true
            pinchStarted = false
            release(v)
        }
        if (pinching) { onPinch(e); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointer = e.getPointerId(0)
                downX = e.x
                downY = e.y
                kind = null
                ended = false
                verticalAllowed = !inSystemEdge(v, e.y)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = e.findPointerIndex(pointer)
                if (ended || index < 0) return kind != null
                val x = e.getX(index)
                val y = e.getY(index)
                if (kind == null) {
                    kind = dragKind(downX, x - downX, y - downY, v.width, slop)?.takeIf(::canStart)
                    if (kind == null) return false
                    begin(v, y)
                }
                follow(v, x, y)
            }
            // The dragging finger lifted while another stays down: the drag is over, the rest is ignored.
            MotionEvent.ACTION_POINTER_UP -> if (kind != null && e.getPointerId(e.actionIndex) == pointer) end(commit = true)
            MotionEvent.ACTION_UP -> end(commit = true)
            MotionEvent.ACTION_CANCEL -> end(commit = false)
        }
        return kind != null
    }

    private fun canStart(k: DragKind) = when (k) {
        DragKind.Seek -> player.isCurrentMediaItemSeekable && player.duration != C.TIME_UNSET
        DragKind.Brightness -> verticalAllowed && brightness != null
        DragKind.Volume -> verticalAllowed && !volume.isFixed
    }

    private fun begin(v: View, y: Float) {
        release(v)
        lastY = y
        when (kind) {
            DragKind.Seek -> { seekStart = player.currentPosition; seekTarget = seekStart }
            DragKind.Brightness -> level = brightness?.current() ?: 0f
            DragKind.Volume -> level = volume.current()
            null -> Unit
        }
    }

    /** The view saw the finger land; it won't see it lift, so drop its pressed state and long-press timer. */
    private fun release(v: View) {
        v.cancelLongPress()
        v.isPressed = false
        v.parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun onPinch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> measure(e, skip = -1)
            // Measured from the fingers that stay, so the picture doesn't jump when one of three lifts.
            MotionEvent.ACTION_POINTER_UP -> measure(e, skip = e.actionIndex)
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount < 2) return
                val x = pinchX
                val y = pinchY
                val span = pinchSpan
                if (!pinchStarted) {
                    val (nx, ny, nspan) = fingers(e, skip = -1)
                    if (hypot(nx - x, ny - y) < slop && abs(nspan - span) < slop) return
                    pinchStarted = true
                    measure(e, skip = -1)
                    return
                }
                measure(e, skip = -1)
                val ratio = if (span > 0f && pinchSpan > 0f) pinchSpan / span else 1f
                picture.zoomBy(ratio, x, y, pinchX - x, pinchY - y)
                onPreview(DragPreview.Zoom(picture.zoom))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pinchStarted) picture.settle()
                onPreview(null)
            }
        }
    }

    private fun measure(e: MotionEvent, skip: Int) {
        val (x, y, span) = fingers(e, skip)
        pinchX = x
        pinchY = y
        pinchSpan = span
    }

    /** Middle of the first two fingers and the distance between them, leaving out the one at index [skip]. */
    private fun fingers(e: MotionEvent, skip: Int): Triple<Float, Float, Float> {
        val left = (0 until e.pointerCount).filter { it != skip }
        val a = left.first()
        val b = left.getOrElse(1) { a }
        return Triple((e.getX(a) + e.getX(b)) / 2, (e.getY(a) + e.getY(b)) / 2, hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b)))
    }

    private fun follow(v: View, x: Float, y: Float) {
        if (kind == DragKind.Seek) {
            val duration = player.duration
            if (duration == C.TIME_UNSET) return
            val span = min(duration, 120_000L).coerceAtLeast(1L)
            seekTarget = (seekStart + ((x - downX) / v.width.coerceAtLeast(1) * span).toLong()).coerceIn(0L, duration)
            val delta = (seekTarget - seekStart) / 1000
            onPreview(DragPreview.Seek("${if (delta < 0) "−" else "+"}${clock(abs(delta) * 1000)}\n${clock(seekTarget)} / ${clock(duration)}"))
            return
        }
        // The short side of the picture, so the same finger travel does the same in both orientations. Moving step
        // by step means turning back at the top or bottom of the scale responds at once.
        level = dragLevel(level, y - lastY, min(v.width, v.height) * 0.8f)
        lastY = y
        if (kind == DragKind.Brightness) {
            brightness?.let { onPreview(DragPreview.Brightness(it.set(level))) }
        } else {
            onPreview(DragPreview.Volume(volume.set(level)))
        }
    }

    private fun end(commit: Boolean) {
        if (kind == null || ended) return
        ended = true
        onPreview(null)
        if (commit && kind == DragKind.Seek) player.seekTo(seekTarget)
    }

    /** Drags from the very top or bottom open the notification shade or go home; they aren't meant for the player. */
    private fun inSystemEdge(v: View, y: Float): Boolean {
        val insets = ViewCompat.getRootWindowInsets(v)
            ?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.mandatorySystemGestures())
            ?: return false
        return y < insets.top || y > v.height - insets.bottom
    }

    private fun clock(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = total % 3600 / 60
        val sec = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}

/** Brightness of this window only: needs no permission and leaves the phone's own setting alone. */
internal class WindowBrightness(private val window: Window) {
    private val original = window.attributes.screenBrightness

    fun current(): Float {
        val own = window.attributes.screenBrightness
        if (own >= 0f) return own
        // The window follows the system; its setting is the closest known starting point.
        val system = Settings.System.getInt(window.context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        return (system / 255f).coerceIn(MIN, 1f)
    }

    /** Applies [level] and returns what was applied: never quite 0, which turns the screen off on some phones. */
    fun set(level: Float): Float = level.coerceIn(MIN, 1f).also(::apply)

    /** Back to what the window had before the player opened. */
    fun restore() = apply(original)

    private fun apply(value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    private companion object {
        const val MIN = 0.01f
    }
}

/** The phone's media volume, the one the volume keys change during playback. */
internal class MediaVolume(context: Context) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val lowest = if (Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(AudioManager.STREAM_MUSIC) else 0
    private val highest = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    val isFixed: Boolean get() = audio.isVolumeFixed || highest <= lowest

    fun current(): Float = fraction(audio.getStreamVolume(AudioManager.STREAM_MUSIC))

    /** Moves to the step nearest [level] and returns where the phone ended up (it may cap loud volumes). */
    @SuppressLint("WrongConstant") // 0: no flags, so the system's own volume panel stays away.
    fun set(level: Float): Float {
        val step = lowest + (level * (highest - lowest)).roundToInt()
        if (step != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
            } catch (_: SecurityException) {
                // Refused while a Do Not Disturb mode locks the volume; the preview then shows it unchanged.
            }
        }
        return current()
    }

    private fun fraction(step: Int) = ((step - lowest).toFloat() / (highest - lowest).coerceAtLeast(1)).coerceIn(0f, 1f)
}
