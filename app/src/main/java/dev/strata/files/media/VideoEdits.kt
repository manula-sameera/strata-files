package dev.strata.files.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What to do to a video. Times in milliseconds; [endMs] null = to the end. */
data class VideoEdit(
    val startMs: Long = 0,
    val endMs: Long? = null,
    val rotationDegrees: Int = 0,
    val speed: Float = 1f,
    val removeAudio: Boolean = false,
)

/**
 * Writes an edited copy of a local video with Media3 Transformer. The original is never changed; a failed or
 * cancelled export deletes the half-written output.
 */
object VideoEdits {
    @OptIn(UnstableApi::class)
    suspend fun export(context: Context, input: File, output: File, edit: VideoEdit, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.Main) { // Transformer must be driven from a thread with a Looper.
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(edit.startMs)
                .apply { edit.endMs?.let { setEndPositionMs(it) } }
                .build()
            val item = MediaItem.Builder().setUri(Uri.fromFile(input)).setClippingConfiguration(clipping).build()
            val videoEffects = if (edit.rotationDegrees % 360 != 0) {
                listOf(ScaleAndRotateTransformation.Builder().setRotationDegrees(edit.rotationDegrees.toFloat()).build())
            } else {
                emptyList()
            }
            val edited = EditedMediaItem.Builder(item)
                .setRemoveAudio(edit.removeAudio)
                .setEffects(Effects(emptyList(), videoEffects))
                .apply { if (edit.speed != 1f) setSpeed(ConstantSpeed(edit.speed)) }
                .build()

            suspendCancellableCoroutine { cont ->
                val transformer = Transformer.Builder(context)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (cont.isActive) cont.resume(output)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            output.delete()
                            if (cont.isActive) cont.resumeWithException(IllegalStateException("Couldn't save the video: ${exportException.message}", exportException))
                        }
                    })
                    .build()
                transformer.start(edited, output.absolutePath)
                val progress = ProgressHolder()
                val poller = kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                    while (isActive && cont.isActive) {
                        if (transformer.getProgress(progress) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(progress.progress / 100f)
                        delay(250)
                    }
                }
                cont.invokeOnCancellation {
                    poller.cancel()
                    kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                        transformer.cancel()
                        output.delete()
                    }
                }
            }
        }

    /** "trip.mp4" -> "trip-edit.mp4", or "trip-edit (1).mp4" when taken. */
    fun outputFor(input: File): File {
        val stem = input.nameWithoutExtension
        var candidate = File(input.parentFile, "$stem-edit.mp4")
        var i = 1
        while (candidate.exists()) candidate = File(input.parentFile, "$stem-edit (${i++}).mp4")
        return candidate
    }
}

@OptIn(UnstableApi::class)
private class ConstantSpeed(private val speed: Float) : SpeedProvider {
    override fun getSpeed(timeUs: Long): Float = speed
    override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
}
