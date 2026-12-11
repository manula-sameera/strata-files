package dev.strata.files.ui.network

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.net.TrustKind

/** Asks whether to trust a server's SSH host key or certificate seen for the first time. */
@Composable
fun TrustDialog() {
    val prompter = LocalContext.current.app.trustPrompter
    val pending by prompter.pending.collectAsStateWithLifecycle()
    val request = pending?.request ?: return
    AlertDialog(
        onDismissRequest = { prompter.answer(false) },
        icon = { Icon(Icons.Default.GppMaybe, null) },
        title = { Text("Trust this server?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "First connection to ${request.locationName} (${request.host}:${request.port}). " +
                        if (request.kind == TrustKind.SSH_HOST_KEY) {
                            "Check that this ${request.detail} host key fingerprint matches the server's before trusting it."
                        } else {
                            "Its certificate is not signed by an authority this phone trusts (common for home NAS drives). " +
                                "Check the fingerprint on the server before trusting it."
                        },
                )
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Text(request.fingerprint, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(8.dp))
                }
                if (request.kind == TrustKind.TLS_CERTIFICATE) {
                    Text(request.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("If it changes later, Strata Files will refuse to connect.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { prompter.answer(true) }) { Text("Trust") } },
        dismissButton = { TextButton(onClick = { prompter.answer(false) }) { Text("Cancel") } },
    )
}
