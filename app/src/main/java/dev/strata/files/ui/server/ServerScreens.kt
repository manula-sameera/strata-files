package dev.strata.files.ui.server

import androidx.compose.ui.unit.sp
import androidx.compose.material3.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.TextButton
import dev.strata.files.ui.components.QrCode
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.server.RunningServer
import dev.strata.files.server.ServerKind
import dev.strata.files.server.ServerPrefs
import dev.strata.files.ui.browser.BrowseMode
import dev.strata.files.ui.browser.FolderBrowser
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
import java.io.File

/** FTP server (design canvas: "Remote manager"). */
@Composable
fun FtpServerScreen(onBack: () -> Unit) = ServerScreen(ServerKind.FTP, onBack)

/** Read-only browser link to one folder, for devices without an app. */
@Composable
fun HttpShareScreen(onBack: () -> Unit) = ServerScreen(ServerKind.HTTP, onBack)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerScreen(kind: ServerKind, onBack: () -> Unit) {
    val context = LocalContext.current
    val servers = context.app.servers
    val runningMap by servers.running.collectAsStateWithLifecycle()
    val reasons by servers.stopReason.collectAsStateWithLifecycle()
    val running = runningMap[kind]
    var prefs by remember { mutableStateOf(servers.prefs(kind)) }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun update(p: ServerPrefs) {
        prefs = p
        servers.savePrefs(kind, p)
    }

    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (kind == ServerKind.FTP) "FTP server" else "Share link") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (running != null) {
                RunningCard(running, onStop = { scope.launch(Dispatchers.IO) { servers.stop(kind) } }, onRenew = {
                    scope.launch { error = withContext(Dispatchers.IO) { runCatching { servers.restart(kind) }.exceptionOrNull()?.message } }
                })
                ClientsCard(running)
            } else {
                StoppedCard(
                    kind = kind,
                    reason = reasons[kind],
                    canStart = prefs.root != null,
                    onStart = {
                        scope.launch { error = withContext(Dispatchers.IO) { runCatching { servers.start(kind) }.exceptionOrNull()?.message } }
                    },
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }

            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    SettingRow(
                        "Shared folder",
                        if (kind == ServerKind.FTP) "Clients see only this folder" else "The link shows only this folder",
                        enabled = running == null,
                        onClick = { picking = true },
                    ) {
                        Text(prefs.root?.let { File(it).name.ifEmpty { it } } ?: "Choose", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                    if (kind == ServerKind.FTP) {
                        SettingRow(
                            "Read-only",
                            if (prefs.writable) "Clients can upload, rename and delete in the shared folder" else "Clients can download, not change anything",
                            enabled = running == null,
                            onClick = { update(prefs.copy(writable = !prefs.writable)) },
                        ) {
                            Switch(checked = !prefs.writable, onCheckedChange = { update(prefs.copy(writable = !it)) }, enabled = running == null)
                        }
                    } else {
                        SettingRow("Read-only", "Browsers can view and download; uploads are not offered", enabled = false) {
                            Switch(checked = true, onCheckedChange = null, enabled = false)
                        }
                    }
                    SettingRow("Stop after idle", "Nobody connected for this long", enabled = running == null) {}
                    Row(Modifier.padding(start = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(5, 10, 30).forEach { m ->
                            FilterChip(
                                selected = prefs.idleMinutes == m,
                                onClick = { update(prefs.copy(idleMinutes = m)) },
                                enabled = running == null,
                                label = { Text("$m min") },
                            )
                        }
                    }
                    SettingRow(if (kind == ServerKind.FTP) "Anonymous access" else "Open without the link", "Not offered", enabled = false) {
                        Switch(checked = false, onCheckedChange = null, enabled = false)
                    }
                }
            }
            Text(
                "Off until you start it. Listens on Wi-Fi or this phone's hotspot only, never on mobile data, and stops " +
                    "when that network changes, after the idle time, or from the notification.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }

    if (picking) {
        Dialog(onDismissRequest = { picking = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                FolderBrowser(
                    title = "Folder to share",
                    mode = BrowseMode.Folder,
                    confirmLabel = "Share this folder",
                    onCancel = { picking = false },
                    onConfirm = { folder, _ ->
                        if (folder.scheme == VfsPath.SCHEME_FILE) update(prefs.copy(root = folder.path)) else error = "Choose a folder on this phone"
                        picking = false
                    },
                )
            }
        }
    }
}

/**
 * Another phone asking for this phone's FTP login. Hosted at the root (like the trust dialog) so it shows over
 * any screen; with the app in the background, [ServerService] posts a notification that opens it.
 */
@Composable
fun FtpPairingDialog() {
    val pairing = LocalContext.current.app.servers.pairing
    val request by pairing.request.collectAsStateWithLifecycle()
    request?.let { r ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Allow ${r.peerName}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("It wants to connect to this phone's FTP server. Allow it only if it shows the same code:")
                    Text(r.code, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold, letterSpacing = 8.sp,
                        modifier = Modifier.align(Alignment.CenterHorizontally))
                }
            },
            confirmButton = { TextButton(onClick = { pairing.answer(true) }) { Text("Codes match, allow") } },
            dismissButton = { TextButton(onClick = { pairing.answer(false) }) { Text("Deny") } },
        )
    }
}

@Composable
private fun RunningCard(server: RunningServer, onStop: () -> Unit, onRenew: () -> Unit) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    val minutes = ((now - server.startedAt) / 60_000).toInt()
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(24.dp), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).padding(0.dp)) { Surface(shape = CircleShape, color = colors.primary, modifier = Modifier.size(10.dp)) {} }
                Text(
                    "Running on ${server.networkLabel} · ${if (minutes < 1) "started just now" else "started $minutes min ago"}",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            Column {
                Text(if (server.kind == ServerKind.FTP) "Address (same Wi-Fi only)" else "Open in a browser on the same Wi-Fi", style = MaterialTheme.typography.labelMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(server.address, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    IconButton(onClick = { copy(context, "Address", server.address, sensitive = server.kind == ServerKind.HTTP) }) { Icon(Icons.Default.ContentCopy, "Copy address") }
                    if (server.kind == ServerKind.HTTP) {
                        IconButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, server.address)
                            context.startActivity(Intent.createChooser(send, null))
                        }) { Icon(Icons.Default.Share, "Share link") }
                    }
                }
            }
            var showQr by remember { mutableStateOf(false) }
            if (showQr) {
                // FTP: user and address only; the password is typed, never put in the code.
                val qrText = if (server.kind == ServerKind.FTP) server.address.replaceFirst("ftp://", "ftp://${server.user.orEmpty()}@") else server.address
                QrCode(qrText, "QR code of the address", Modifier.align(Alignment.CenterHorizontally))
            }
            TextButton(onClick = { showQr = !showQr }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Icon(Icons.Default.QrCode2, null, Modifier.size(18.dp))
                Text(if (showQr) "  Hide QR code" else "  Show QR code")
            }
            if (server.kind == ServerKind.FTP) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Credential("User", server.user.orEmpty(), Modifier.weight(1f))
                    Credential("Session password", server.password.orEmpty(), Modifier.weight(1.4f)) {
                        copy(context, "Password", server.password.orEmpty(), sensitive = true)
                    }
                }
                Text(
                    "Phones running Strata on this Wi-Fi can connect from Network › Strata phones nearby, after you allow them here.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Password and port are new every session. ${if (server.writable) "Clients can change files in “${server.rootName}”." else "Read-only: “${server.rootName}”."}",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text("The link is the key: anyone on this Wi-Fi who has it can download from “${server.rootName}”. It changes every session.", style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStop, colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError), modifier = Modifier.weight(1f)) {
                    Text("Stop")
                }
                OutlinedButton(onClick = onRenew) { Text(if (server.kind == ServerKind.FTP) "New password" else "New link") }
            }
        }
    }
}

@Composable
private fun Credential(label: String, value: String, modifier: Modifier, onCopy: (() -> Unit)? = null) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f), modifier = modifier) {
        Row(Modifier.padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium)
                Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            }
            if (onCopy != null) IconButton(onClick = onCopy) { Icon(Icons.Default.ContentCopy, "Copy $label", Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun ClientsCard(server: RunningServer) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text("Connected now", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 4.dp))
            val lines = if (server.kind == ServerKind.FTP) server.clients else List(server.busy) { "Download in progress" }
            if (lines.isEmpty()) {
                Text("No one yet", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, bottom = 10.dp))
            }
            lines.forEach { line ->
                Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.Devices, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text(line, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun StoppedCard(kind: ServerKind, reason: String?, canStart: Boolean, onStart: () -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Off", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                if (kind == ServerKind.FTP) {
                    "Lets a computer on the same Wi-Fi open a folder on this phone with any FTP client or file manager. " +
                        "You get a new password every time you start it."
                } else {
                    "Makes a private link that shows one folder in any browser on the same Wi-Fi, for downloading. " +
                        "Nothing can be uploaded or changed."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Button(onClick = onStart, enabled = canStart) { Text(if (canStart) "Start" else "Choose a folder to start") }
        }
    }
}

@Composable
private fun SettingRow(title: String, body: String, enabled: Boolean, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit) {
    val m = if (onClick != null && enabled) Modifier.clickable(onClick = onClick) else Modifier
    Row(
        m.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

private fun copy(context: Context, label: String, text: String, sensitive: Boolean) {
    val clip = ClipData.newPlainText(label, text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        // Keeps the value out of the clipboard preview.
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}
