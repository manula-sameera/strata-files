package dev.strata.files.ui.explorer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.strata.files.media.Ringtones
import dev.strata.files.vfs.VfsEntry
import kotlinx.coroutines.launch
import java.io.File

/** Picks ringtone, notification or alarm for a local audio file; asks for the settings access first if needed. */
@Composable
fun RingtoneDialog(entry: VfsEntry, onDone: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf(Ringtones.Kind.RINGTONE) }
    var allowed by remember { mutableStateOf(Ringtones.canChange(context)) }
    // Coming back from Settings: check again.
    LifecycleResumeEffect(Unit) {
        allowed = Ringtones.canChange(context)
        onPauseOrDispose {}
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Use “${entry.name.substringBeforeLast('.')}” as") },
        text = {
            Column {
                Ringtones.Kind.entries.forEach { k ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = kind == k, role = Role.RadioButton, onClick = { kind = k }).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = kind == k, onClick = null)
                        Text(k.label, Modifier.padding(start = 12.dp))
                    }
                }
                if (!allowed) {
                    Text(
                        "Android asks you once to let Strata Files modify system settings. Turn it on, then come back.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        },
        confirmButton = {
            if (allowed) {
                TextButton(onClick = {
                    scope.launch {
                        val r = runCatching { Ringtones.set(context, File(entry.path.path), kind) }
                        onDone(r.fold({ "${kind.label} changed" }, { it.message ?: "Couldn't change the sound" }))
                    }
                }) { Text("Set") }
            } else {
                TextButton(onClick = { context.startActivity(Ringtones.permissionIntent(context)) }) { Text("Open settings") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
