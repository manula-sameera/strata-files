package dev.strata.files.ui.viewer

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.RangeSliderState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import dev.strata.files.app
import dev.strata.files.media.VideoEdit
import dev.strata.files.media.VideoEdits
import dev.strata.files.tasks.TaskKind
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.VfsEntry
import kotlinx.coroutines.delay
import java.io.File

private val rotations = listOf(0, 90, 180, 270)
private val speeds = listOf(0.5f, 1f, 1.5f, 2f, 4f)

/** Trim, rotate, change speed and drop sound; saves a copy (design canvas: "Video trim, rotate, speed"). */
@OptIn(UnstableApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VideoEditScreen(video: VfsEntry, onBack: () -> Unit) {
    val context = LocalContext.current
    val input = remember(video) { File(video.path.path) }
    var durationMs by remember { mutableLongStateOf(0L) }
    val rangeState = remember { RangeSliderState(0f, 1f) }
    val range = rangeState.startValue..rangeState.endValue
    var rotation by remember { mutableIntStateOf(0) }
    var speed by remember { mutableFloatStateOf(1f) }
    var mute by remember { mutableStateOf(false) }

    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(input)))
            prepare()
        }
    }
    DisposableEffect(Unit) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && durationMs == 0L) durationMs = player.duration.coerceAtLeast(0)
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l); player.release() }
    }
    // Keep the preview inside the trim window.
    LaunchedEffect(range, durationMs) {
        if (durationMs <= 0) return@LaunchedEffect
        player.seekTo((range.start * durationMs).toLong())
        while (true) {
            if (player.currentPosition > range.endInclusive * durationMs) {
                player.pause(); player.seekTo((range.start * durationMs).toLong())
            }
            delay(200)
        }
    }

    val startMs = (range.start * durationMs).toLong()
    val endMs = (range.endInclusive * durationMs).toLong()

    Scaffold(
        containerColor = Color(0xFF111318),
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, "Close") } },
                title = { Text("Edit video") },
                actions = {
                    Button(
                        enabled = durationMs > 0,
                        onClick = {
                            val output = VideoEdits.outputFor(input)
                            val edit = VideoEdit(startMs, endMs.takeIf { range.endInclusive < 1f }, rotation, speed, mute)
                            context.app.tasks.start(TaskKind.OTHER, "Saving ${output.name}") { ctx ->
                                VideoEdits.export(context.applicationContext, input, output, edit) { f ->
                                    ctx.progress(OperationProgress(output.name, (f * 1000).toInt(), 1000))
                                }
                                OperationResult(1, 0, emptyList())
                            }
                            onBack()
                        },
                        modifier = Modifier.padding(end = 8.dp),
                    ) { Text("Save copy") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(20.dp)).background(Color.Black)) {
                AndroidView(factory = { PlayerView(it).apply { this.player = player } }, modifier = Modifier.fillMaxSize())
            }
            Row(Modifier.fillMaxWidth()) {
                Text("Start ${fmt(startMs)}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                Text("Length ${fmt(endMs - startMs)}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                Text("End ${fmt(endMs)}", style = MaterialTheme.typography.labelMedium)
            }
            RangeSlider(
                state = rangeState,
                onValueChange = { rangeState.startValue = it.start; rangeState.endValue = it.endInclusive },
                enabled = durationMs > 0,
            )

            Text("Rotate", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rotations.forEach { r -> FilterChip(selected = rotation == r, onClick = { rotation = r }, label = { Text("$r°") }) }
            }
            Text("Speed", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                speeds.forEach { s -> FilterChip(selected = speed == s, onClick = { speed = s }, label = { Text(if (s % 1f == 0f) "${s.toInt()}×" else "$s×") }) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Remove sound", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(checked = mute, onCheckedChange = { mute = it })
            }
            Text(
                "Saves as ${VideoEdits.outputFor(input).name} next to the original. The original is not changed.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp),
            )
        }
    }
}

private fun fmt(ms: Long): String {
    val s = ms / 1000
    val tenths = (ms % 1000) / 100
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d.%d".format(s / 60, s % 60, tenths)
}
