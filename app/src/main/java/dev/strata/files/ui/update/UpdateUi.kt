package dev.strata.files.ui.update

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.net.update.AppRelease
import dev.strata.files.update.UpdateState

/** Pill shown on Home when a newer release exists: tap for the notes, Update to download and install. */
@Composable
fun UpdateBanner(modifier: Modifier = Modifier) {
    val updater = LocalContext.current.app.updater
    val state by updater.state.collectAsStateWithLifecycle()
    var showNotes by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val release = state.available ?: return
    Surface(
            onClick = { showNotes = true },
            shape = CircleShape,
            color = cs.primaryContainer,
            contentColor = cs.onPrimaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.update_new), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    status(state, release), style = MaterialTheme.typography.bodySmall,
                    color = if (state.error != null) cs.error else cs.onPrimaryContainer.copy(alpha = 0.78f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            UpdateAction(state, release)
        }
    }
    if (showNotes) NotesDialog(release, onDismiss = { showNotes = false })
}

/** The "Updates" rows of Settings: automatic check, check now, and the new version when there is one. */
@Composable
fun UpdateSettings(autoCheck: Boolean, onAutoCheck: (Boolean) -> Unit) {
    val updater = LocalContext.current.app.updater
    val state by updater.state.collectAsStateWithLifecycle()
    var showNotes by remember { mutableStateOf(false) }
    ListItem(
        modifier = Modifier.clickable { onAutoCheck(!autoCheck) },
        headlineContent = { Text(stringResource(R.string.update_auto)) },
        supportingContent = { Text(stringResource(R.string.update_auto_body)) },
        trailingContent = { androidx.compose.material3.Switch(checked = autoCheck, onCheckedChange = onAutoCheck) },
    )
    val release = state.available
    ListItem(
        modifier = Modifier.clickable(enabled = !state.checking && state.progress == null) {
            if (release != null) showNotes = true else updater.check()
        },
        leadingContent = { Icon(Icons.Default.SystemUpdate, null) },
        headlineContent = {
            Text(if (release != null) stringResource(R.string.update_available, release.version) else stringResource(R.string.update_check))
        },
        supportingContent = {
            val text = when {
                state.checking -> stringResource(R.string.update_checking)
                release != null -> status(state, release)
                state.error != null -> state.error!!
                state.upToDate -> stringResource(R.string.update_up_to_date)
                else -> stringResource(R.string.update_installed, updater.installedVersion)
            }
            Text(text, color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        },
        trailingContent = when {
            state.checking -> ({ CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp) })
            release != null -> ({ UpdateAction(state, release) })
            else -> null
        },
    )
    if (showNotes && release != null) NotesDialog(release, onDismiss = { showNotes = false })
}

@Composable
private fun status(state: UpdateState, release: AppRelease): String {
    val p = state.progress
    return when {
        p != null -> stringResource(R.string.update_downloading, (p * 100).toInt())
        state.error != null -> state.error
        state.ready != null -> stringResource(R.string.update_ready)
        else -> "v${release.version}"
    }
}

/** Progress ring while downloading, else the Update (or Install, once downloaded) button. */
@Composable
private fun UpdateAction(state: UpdateState, release: AppRelease) {
    val updater = LocalContext.current.app.updater
    val p = state.progress
    if (p != null) {
        Box(Modifier.padding(end = 12.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(progress = { p }, modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
        }
    } else {
        Button(
            onClick = { updater.install(release) },
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
        ) {
            Text(stringResource(if (state.ready != null) R.string.update_install else R.string.update_action), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun NotesDialog(release: AppRelease, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val updater = context.app.updater
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.SystemUpdate, null) },
        title = { Text(stringResource(R.string.update_available, release.version)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (release.notes.isNotEmpty()) Text(release.notes, style = MaterialTheme.typography.bodyMedium)
                if (release.page.startsWith("https://")) {
                    TextButton(
                        onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, release.page.toUri())) }
                        },
                        contentPadding = PaddingValues(0.dp),
                    ) { Text(stringResource(R.string.update_release_page)) }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onDismiss(); updater.install(release) }, shape = CircleShape) {
                Text(stringResource(R.string.update_action))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.update_close)) } },
    )
}
