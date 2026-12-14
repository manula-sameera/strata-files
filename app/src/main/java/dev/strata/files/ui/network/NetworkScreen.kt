package dev.strata.files.ui.network

import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PhonelinkRing
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.strata.files.app
import dev.strata.files.net.FtpSecurity
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteLocation
import dev.strata.files.network.LanHost
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.VfsPath

/** Network tab (design canvas: "Network"): sharing tools, saved servers and SMB hosts on this Wi-Fi. */
@Composable
fun NetworkScreen(
    onOpen: (VfsPath) -> Unit,
    onFtpServer: () -> Unit,
    onHttpShare: () -> Unit,
    modifier: Modifier = Modifier,
    onTransfer: () -> Unit = {},
    onCloud: () -> Unit = {},
    vm: NetworkViewModel = viewModel(),
) {
    val locations by vm.locations.collectAsStateWithLifecycle()
    val hosts by vm.hosts.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val subnet by vm.subnet.collectAsStateWithLifecycle()
    val scanned by vm.scanned.collectAsStateWithLifecycle()
    var editor by remember { mutableStateOf<EditorRequest?>(null) }
    var deleting by remember { mutableStateOf<RemoteLocation?>(null) }

    val strataPhones by vm.strataPhones.collectAsStateWithLifecycle()
    val pairing by vm.pairing.collectAsStateWithLifecycle()

    // Leaving the tab stops discovery (and its multicast lock).
    DisposableEffect(Unit) {
        vm.startStrataDiscovery()
        onDispose { vm.stopScan(); vm.stopStrataDiscovery() }
    }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Network", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Button(onClick = { editor = EditorRequest(null, null) }) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Text("Add server", Modifier.padding(start = 6.dp))
                }
                IconButton(onClick = { if (scanning) vm.stopScan() else vm.scan() }) {
                    Icon(if (scanning) Icons.Default.Stop else Icons.Default.Refresh, if (scanning) "Stop scanning" else "Scan network")
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ShareTile(Icons.Default.WifiTethering, "FTP server", Modifier.weight(1f), onFtpServer)
                ShareTile(Icons.Default.Link, "Share link", Modifier.weight(1f), onHttpShare)
                ShareTile(Icons.Default.PhonelinkRing, "Send files", Modifier.weight(1f), onTransfer)
            }
        }
        item {
            val cloudAccounts by LocalContext.current.app.cloud.accounts.collectAsStateWithLifecycle()
            Surface(onClick = onCloud, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Icon(Icons.Default.Cloud, null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text("Cloud storage", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (cloudAccounts.isEmpty()) "Google Drive, OneDrive, Dropbox, Box" else cloudAccounts.joinToString(", ") { it.label },
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        item {
            Group("Saved servers", if (locations.isEmpty()) "" else locations.size.toString()) {
                if (locations.isEmpty()) {
                    Text(
                        "No saved servers yet. Add one, or scan for computers and NAS drives on this Wi-Fi.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
                locations.forEach { loc ->
                    LocationRow(
                        loc,
                        onOpen = { onOpen(loc.root) },
                        onEdit = { editor = EditorRequest(loc, null) },
                        onDelete = { deleting = loc },
                    )
                }
            }
        }
        item {
            Group("Strata phones nearby", if (strataPhones.isEmpty()) "" else strataPhones.size.toString()) {
                if (strataPhones.isEmpty()) {
                    Text(
                        "Start the FTP server on another phone running Strata Files, on this Wi-Fi, and it shows up here: no address or password to type.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
                strataPhones.forEach { phone ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(Icons.Default.PhonelinkRing, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(phone.name, style = MaterialTheme.typography.bodyLarge)
                            Text("FTP server · Strata Files", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { vm.pair(phone) { loc -> onOpen(loc.root) } }) { Text("Connect") }
                    }
                }
            }
        }
        item {
            val note = when {
                scanning -> "Scanning ${subnet ?: ""}…"
                hosts.isNotEmpty() -> "${hosts.size} found"
                else -> ""
            }
            Group("On this network", note) {
                if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                if (hosts.isEmpty() && !scanning) {
                    Text(
                        when {
                            !scanned -> "Scan to find Windows PCs and NAS drives (SMB) on this Wi-Fi."
                            subnet == null -> "Connect to Wi-Fi to scan the local network."
                            else -> "Nothing found. Check that file sharing is on, or add the server by address."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
                hosts.forEach { host ->
                    val saved = locations.firstOrNull { it.protocol == Protocol.SMB && (it.host == host.address || it.host.equals(host.name, ignoreCase = true)) }
                    HostRow(host, saved != null) {
                        if (saved != null) onOpen(saved.root) else editor = EditorRequest(null, host)
                    }
                }
            }
        }
    }

    pairing?.let { state -> PairingDialog(state, onMatch = vm::answerPairing, onDismiss = vm::dismissPairing) }

    editor?.let { req ->
        LocationEditor(existing = req.existing, discovered = req.discovered, onDismiss = { editor = null })
    }
    deleting?.let { loc ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Remove “${loc.displayName}”?") },
            text = { Text("The saved password or key is deleted too. Files on the server are not touched.") },
            confirmButton = { TextButton(onClick = { vm.delete(loc.id); deleting = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

private data class EditorRequest(val existing: RemoteLocation?, val discovered: LanHost?)

@Composable
private fun ShareTile(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = modifier.heightIn(min = 72.dp)) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@Composable
private fun Group(title: String, note: String, content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp)) {
                Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(note, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

fun Protocol.icon(): ImageVector = when (this) {
    Protocol.SMB -> Icons.Default.Computer
    Protocol.FTP -> Icons.Default.Dns
    Protocol.SFTP -> Icons.Default.Terminal
    Protocol.WEBDAV -> Icons.Default.Cloud
    Protocol.S3 -> Icons.Default.Inventory2
}

fun RemoteLocation.typeLabel(): String = when {
    protocol == Protocol.FTP && ftpSecurity != FtpSecurity.NONE -> "FTPS"
    else -> protocol.label
}

private fun RemoteLocation.summary(): String = buildString {
    if (username.isNotBlank()) append(username).append('@')
    append(host)
    if (port != 0) append(':').append(port)
    if (path.isNotBlank()) append(" · ").append(path)
}

@Composable
private fun TypeBadge(icon: ImageVector) {
    val tint = LocalTypeTints.current[FileCategory.FOLDER]
    Surface(shape = RoundedCornerShape(10.dp), color = tint.container, modifier = Modifier.size(36.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, tint = tint.content, modifier = Modifier.size(18.dp)) }
    }
}

@Composable
private fun Tag(text: String, highlight: Boolean) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (highlight) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (highlight) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun LocationRow(loc: RemoteLocation, onOpen: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).heightIn(min = 52.dp).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TypeBadge(loc.protocol.icon())
        Column(Modifier.weight(1f)) {
            Text(loc.displayName.ifBlank { loc.host }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(loc.summary(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Tag(loc.typeLabel(), highlight = true)
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Options for ${loc.displayName}") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menu = false; onEdit() })
                DropdownMenuItem(text = { Text("Remove") }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

@Composable
private fun HostRow(host: LanHost, saved: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TypeBadge(Icons.Default.Computer)
        Column(Modifier.weight(1f)) {
            Text(host.name ?: host.address, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("\\\\${host.address} · SMB · ${host.source}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Tag(if (saved) "Saved" else "New", highlight = saved)
    }
}

@Composable
private fun PairingDialog(state: PairingState, onMatch: (Boolean) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when (state) {
                    is PairingState.Failed -> "Couldn't connect"
                    else -> "Connect to ${state.phoneName}"
                },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (state) {
                    is PairingState.Connecting -> { Text("Connecting…"); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    is PairingState.Code -> {
                        Text("Check that ${state.phoneName} shows this code, then allow this phone there.")
                        Text(state.code, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold, letterSpacing = 8.sp,
                            modifier = Modifier.align(Alignment.CenterHorizontally))
                    }
                    is PairingState.Waiting -> { Text("Waiting for ${state.phoneName} to allow this phone…"); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    is PairingState.Failed -> Text(state.message)
                }
            }
        },
        confirmButton = {
            when (state) {
                is PairingState.Code -> TextButton(onClick = { onMatch(true) }) { Text("Codes match") }
                is PairingState.Failed -> TextButton(onClick = onDismiss) { Text("OK") }
                else -> {}
            }
        },
        dismissButton = {
            when (state) {
                is PairingState.Code -> TextButton(onClick = { onMatch(false) }) { Text("Codes differ") }
                is PairingState.Failed -> {}
                else -> TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
