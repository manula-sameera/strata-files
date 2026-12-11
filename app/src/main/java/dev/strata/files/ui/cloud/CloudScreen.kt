package dev.strata.files.ui.cloud

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.cloud.CloudAccount
import dev.strata.files.cloud.OAuthConfig
import dev.strata.files.net.cloud.CloudFileSystem
import dev.strata.files.net.cloud.CloudProvider
import dev.strata.files.ui.components.size
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Connected cloud drives and sign-in (design canvas: "Cloud storage accounts"). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CloudScreen(onBack: () -> Unit, onOpen: (VfsPath) -> Unit) {
    val context = LocalContext.current
    val store = context.app.cloud
    val accounts by store.accounts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<CloudProvider?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<CloudAccount?>(null) }
    var disconnecting by remember { mutableStateOf<CloudAccount?>(null) }

    val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val provider = pending ?: return@rememberLauncherForActivityResult
        pending = null
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK || data == null) { message = "Sign-in was cancelled"; return@rememberLauncherForActivityResult }
        scope.launch {
            runCatching { store.completeSignIn(provider, data) }
                .onSuccess { a -> message = "${a.label} connected"; withContext(Dispatchers.IO) { store.refreshQuota(a.id) } }
                .onFailure { message = it.message ?: "Sign-in failed" }
        }
    }

    LaunchedEffect(accounts.map { it.id }) {
        withContext(Dispatchers.IO) { accounts.filter { it.quota == null }.forEach { store.refreshQuota(it.id) } }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cloud storage") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (accounts.isNotEmpty()) {
                Text("Connected", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        accounts.forEach { a ->
                            AccountRow(a, onOpen = { onOpen(CloudFileSystem.root(a.id)) }, onRename = { renaming = a }, onDisconnect = { disconnecting = a })
                        }
                    }
                }
            }
            Text("Add an account", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), maxItemsInEachRow = 2) {
                CloudProvider.entries.forEach { p ->
                    val available = OAuthConfig.of(p).available
                    Surface(
                        onClick = {
                            runCatching { store.signInIntent(p) }
                                .onSuccess { pending = p; signIn.launch(it) }
                                .onFailure { message = it.message }
                        },
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.weight(1f).height(88.dp).alpha(if (available) 1f else 0.5f),
                    ) {
                        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.Center) {
                            Text(p.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(if (available) "Sign in with ${p.label.substringBefore(' ')}" else "Not set up in this build", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 4.dp)) }
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Default.Lock, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Sign-in happens in your browser. Strata Files never sees your password; it stores only an access token, encrypted on this device.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    renaming?.let { a ->
        var text by remember(a) { mutableStateOf(a.label) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { store.rename(a.id, text); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    disconnecting?.let { a ->
        AlertDialog(
            onDismissRequest = { disconnecting = null },
            title = { Text("Disconnect ${a.label}?") },
            text = { Text("The sign-in is removed from this phone. Your files stay in the cloud. To revoke access completely, remove Strata Files in your ${a.provider.label} account settings.") },
            confirmButton = { TextButton(onClick = { store.disconnect(a.id); disconnecting = null }) { Text("Disconnect") } },
            dismissButton = { TextButton(onClick = { disconnecting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AccountRow(a: CloudAccount, onOpen: () -> Unit, onRename: () -> Unit, onDisconnect: () -> Unit) {
    val context = LocalContext.current
    val tint = LocalTypeTints.current[FileCategory.FOLDER]
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(tint.container), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Cloud, null, tint = tint.content)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(a.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            val q = a.quota
            Text(
                if (q != null && q.total > 0) "${a.provider.label} · ${context.size(q.used)} of ${context.size(q.total)}" else a.provider.label,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (q != null && q.total > 0) {
                LinearProgressIndicator(progress = { (q.used.toFloat() / q.total).coerceIn(0f, 1f) }, modifier = Modifier.width(180.dp).padding(top = 6.dp))
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Account options") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Open") }, onClick = { menu = false; onOpen() })
                DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
                DropdownMenuItem(text = { Text("Disconnect") }, onClick = { menu = false; onDisconnect() })
            }
        }
    }
}
