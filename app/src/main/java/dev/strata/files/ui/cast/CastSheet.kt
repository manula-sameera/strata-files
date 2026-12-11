package dev.strata.files.ui.cast

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.net.upnp.TransportState
import dev.strata.files.ui.components.size
import dev.strata.files.vfs.VfsEntry

/**
 * "Play on" sheet (design canvas: "Cast to TV"). With [entry] it lists renderers to cast that file to;
 * the controls of a running cast session show either way.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastSheet(entry: VfsEntry?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val cast = context.app.cast
    val renderers by cast.renderers.collectAsStateWithLifecycle()
    val searching by cast.searching.collectAsStateWithLifecycle()
    val session by cast.session.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { cast.discover() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Play on", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = { cast.discover() }, enabled = !searching) { Text(if (searching) "Searching…" else "Search again") }
            }
            entry?.let { Text("${it.name} · ${context.size(it.size)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }

            if (entry != null) {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
                        if (renderers.isEmpty() && !searching) {
                            Text(
                                "No TVs or speakers found. They need DLNA turned on and the same Wi-Fi as this phone.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                        renderers.forEach { r ->
                            val active = session?.renderer?.id == r.id
                            Row(
                                Modifier.fillMaxWidth().clickable { cast.cast(entry.path, r) }.padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                                        .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest),
                                    contentAlignment = Alignment.Center,
                                ) { Icon(Icons.Default.Tv, null, tint = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant) }
                                Column(Modifier.weight(1f)) {
                                    Text(r.name, style = MaterialTheme.typography.titleSmall)
                                    Text(listOfNotNull(r.manufacturer, r.model).joinToString(" · ").ifEmpty { "DLNA renderer" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            session?.let { s ->
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when (s.state) {
                                    TransportState.PLAYING -> "Playing on ${s.renderer.name}"
                                    TransportState.PAUSED -> "Paused on ${s.renderer.name}"
                                    else -> "Connecting to ${s.renderer.name}…"
                                },
                                style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                            )
                            if (s.position.durationMs > 0) Text("${fmt(s.position.positionMs)} / ${fmt(s.position.durationMs)}", style = MaterialTheme.typography.labelMedium)
                        }
                        if (s.position.durationMs > 0) {
                            LinearProgressIndicator(progress = { (s.position.positionMs.toFloat() / s.position.durationMs).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        }
                        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { cast.seekBy(-10_000) }) { Icon(Icons.Default.Replay10, "Back 10 seconds") }
                            FilledIconButton(onClick = { cast.togglePause() }, modifier = Modifier.size(56.dp)) {
                                Icon(if (s.state == TransportState.PLAYING) Icons.Default.Pause else Icons.Default.PlayArrow, if (s.state == TransportState.PLAYING) "Pause" else "Play")
                            }
                            IconButton(onClick = { cast.stop() }) { Icon(Icons.Default.Stop, "Stop casting") }
                        }
                    }
                }
            }
            Text(
                "The TV streams the file from this phone over Wi-Fi through a one-time link that stops when casting ends.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun fmt(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
