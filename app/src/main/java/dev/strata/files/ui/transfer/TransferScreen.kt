package dev.strata.files.ui.transfer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.storage.StorageRoots
import dev.strata.files.ui.components.size
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsPath

/**
 * Send files to, or receive from, another phone running Strata Files on the same Wi-Fi
 * (design canvas: "Send files + pairing").
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferScreen(items: List<VfsPath>, onBack: () -> Unit, onPickFiles: () -> Unit, onMakeLink: () -> Unit) {
    val context = LocalContext.current
    val tm = context.app.transfer
    val peers by tm.peers.collectAsStateWithLifecycle()
    val prompt by tm.prompt.collectAsStateWithLifecycle()
    val receiving by tm.receiving.collectAsStateWithLifecycle()
    val status by tm.status.collectAsStateWithLifecycle()
    var sendMode by rememberSaveable { mutableStateOf(items.isNotEmpty()) }
    val inbox = remember { StorageRoots.standardFolders().first().second }

    // Discovery and receiving live only while this screen is open.
    DisposableEffect(sendMode) {
        if (sendMode) tm.startDiscovery() else tm.startReceiving(inbox)
        onDispose { if (sendMode) tm.stopDiscovery() else tm.stopReceiving() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (sendMode) "Send files" else "Receive files") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(selected = sendMode, onClick = { sendMode = true }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("Send") }
                SegmentedButton(selected = !sendMode, onClick = { sendMode = false }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("Receive") }
            }

            if (sendMode) {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (items.isEmpty()) "No files chosen" else "${items.size} item${if (items.size == 1) "" else "s"}", style = MaterialTheme.typography.titleSmall)
                            Text(items.joinToString(", ") { it.name }.ifEmpty { "Select files in Browse, then More › Send to device" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = onPickFiles) { Text(if (items.isEmpty()) "Choose" else "Change") }
                    }
                }
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            Text("Nearby receivers", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                            Text("Looking on this Wi-Fi…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (peers.isEmpty()) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
                            Text(
                                "On the other phone, open Strata Files › Network › Send files › Receive.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        peers.forEach { p ->
                            Row(
                                Modifier.fillMaxWidth().clickable(enabled = items.isNotEmpty()) { tm.send(p, items) }.padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.PhoneAndroid, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(p.name, style = MaterialTheme.typography.titleSmall)
                                    Text("Strata Files · same Wi-Fi", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(if (items.isEmpty()) "" else "Send", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            } else {
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (receiving) "Visible to nearby phones as “${tm.deviceName}”" else "Not visible", style = MaterialTheme.typography.titleSmall)
                        Text("Files are saved to ${PathNames.name(inbox)}. Receiving stops when you leave this screen or after 5 minutes without a sender.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (receiving) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }

            prompt?.let { p ->
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Pair with ${p.peerName}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(
                            "Check that the same code shows on both phones. Files go straight between devices on this Wi-Fi, encrypted.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        p.offer?.let { o ->
                            Text("${o.files.size} file${if (o.files.size == 1) "" else "s"} · ${context.size(o.totalBytes)}: ${o.files.take(3).joinToString(", ") { it.path.substringAfterLast('/') }}${if (o.files.size > 3) "…" else ""}",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Row(Modifier.fillMaxWidth().semantics { contentDescription = "Pairing code ${p.code.toList().joinToString(" ")}" }, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                            p.code.forEach { c ->
                                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface) {
                                    Text(c.toString(), Modifier.padding(horizontal = 16.dp, vertical = 10.dp), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            OutlinedButton(onClick = { tm.answer(false) }) { Text("Codes differ") }
                            Button(onClick = { tm.answer(true) }) { Text(if (p.offer != null) "Codes match, receive" else "Codes match, send") }
                        }
                    }
                }
            }

            status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp)) }

            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("No app on the other device? Share a browser link instead.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = onMakeLink) { Text("Make link") }
            }
        }
    }
}
