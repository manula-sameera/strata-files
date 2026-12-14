package dev.strata.files.ui.vault

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.crypto.WrongPasswordException
import dev.strata.files.storage.StorageAccess
import dev.strata.files.ui.browser.BrowseMode
import dev.strata.files.ui.browser.FolderBrowser
import dev.strata.files.util.PathNames
import dev.strata.files.vault.VaultInfo
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface VaultDialog {
    data class Unlock(val vault: VaultInfo, val openAfter: Boolean) : VaultDialog
    data class Create(val parent: VfsPath) : VaultDialog
    data class Add(val folder: VfsPath) : VaultDialog
    data class Password(val vault: VaultInfo) : VaultDialog
    data class Pick(val forCreate: Boolean) : VaultDialog
}

/** Tools › Vaults (design canvas: "Vaults + unlock"). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultsScreen(onBack: () -> Unit, onOpen: (VfsPath) -> Unit) {
    val c = LocalContext.current.app
    val manager = c.vaults
    val vaults by manager.vaults.collectAsStateWithLifecycle()
    val open by manager.open.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<VaultDialog?>(null) }
    val savedServers by c.locations.locations.collectAsStateWithLifecycle()
    val primary = VfsPath.local(StorageAccess.primaryStoragePath())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Vaults") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (open.isNotEmpty()) TextButton(onClick = manager::lockAll) { Text("Lock all") } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (vaults.isEmpty()) item {
                Text(
                    "A vault is a folder whose file names and contents are encrypted with a password. Put one on this phone, an SD card, a server or a cloud drive; while it is unlocked you browse it like any folder.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(vaults, key = { it.id }) { v ->
                VaultRow(
                    v, unlocked = v.id in open,
                    onOpen = { if (v.id in open) onOpen(v.path) else dialog = VaultDialog.Unlock(v, openAfter = true) },
                    onToggle = { if (v.id in open) manager.lock(v.id) else dialog = VaultDialog.Unlock(v, openAfter = false) },
                    onPassword = { dialog = VaultDialog.Password(v) },
                    onRemove = { manager.remove(v.id) },
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { dialog = VaultDialog.Pick(forCreate = true) }) { Text("New vault") }
                    OutlinedButton(onClick = { dialog = VaultDialog.Pick(forCreate = false) }) { Text("Add existing") }
                }
            }
            item {
                Text(
                    "Vaults lock when the app lock locks and after 5 minutes in the background. If you forget the password, the files can't be recovered.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is VaultDialog.Pick -> Dialog(onDismissRequest = { dialog = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                FolderBrowser(
                    title = if (d.forCreate) "Where to keep the vault" else "Choose the vault's folder",
                    mode = BrowseMode.Folder,
                    confirmLabel = if (d.forCreate) "Here" else "This is the vault",
                    start = primary,
                    quickFolders = savedServers.map { it.root },
                    onCancel = { dialog = null },
                    onConfirm = { folder, _ -> dialog = if (d.forCreate) VaultDialog.Create(folder) else VaultDialog.Add(folder) },
                )
            }
        }
        is VaultDialog.Unlock -> PasswordDialog(
            title = "Unlock “${d.vault.name}”",
            note = "Names and contents stay encrypted in the folder. Strata forgets the key when you lock the vault or the app locks.",
            confirm = "Unlock",
            onDismiss = { dialog = null },
            action = { pw -> manager.unlock(d.vault.id, pw); d.vault.path.takeIf { d.openAfter } },
            onDone = { it?.let(onOpen) },
        )
        is VaultDialog.Add -> PasswordDialog(
            title = "Add “${d.folder.name}”",
            note = "Enter the vault's password to add it.",
            confirm = "Add",
            onDismiss = { dialog = null },
            action = { pw -> manager.add(d.folder, pw).path },
            onDone = { it?.let(onOpen) },
        )
        is VaultDialog.Create -> CreateDialog(d.parent, onDismiss = { dialog = null }, create = { name, pw -> manager.create(name, d.parent, pw).path }, onDone = onOpen)
        is VaultDialog.Password -> ChangePasswordDialog(d.vault, onDismiss = { dialog = null })
    }
}

@Composable
private fun VaultRow(v: VaultInfo, unlocked: Boolean, onOpen: () -> Unit, onToggle: () -> Unit, onPassword: () -> Unit, onRemove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Surface(onClick = onOpen, shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerLowest) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).background(if (unlocked) colors.tertiaryContainer else colors.primaryContainer, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (unlocked) Icons.Default.LockOpen else Icons.Default.Lock, null, tint = if (unlocked) colors.onTertiaryContainer else colors.onPrimaryContainer)
            }
            Column(Modifier.weight(1f)) {
                Text(v.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${v.root.parent?.let(PathNames::name) ?: PathNames.name(v.root)} · ${if (unlocked) "open" else "locked"}",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (unlocked) OutlinedButton(onClick = onToggle) { Text("Lock") } else FilledTonalButton(onClick = onToggle) { Text("Unlock") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(text = { Text("Change password") }, onClick = { menu = false; onPassword() })
                    DropdownMenuItem(text = { Text("Remove from list") }, onClick = { menu = false; onRemove() })
                }
            }
        }
    }
}

/** Asks for a password and runs [action] with it off the main thread; a wrong password keeps the dialog open. */
@Composable
private fun PasswordDialog(title: String, note: String, confirm: String, onDismiss: () -> Unit, action: (CharArray) -> VfsPath?, onDone: (VfsPath?) -> Unit) {
    val state = remember { TextFieldState() }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedSecureTextField(state, label = { Text("Password") }, isError = error != null, supportingText = error?.let { { Text(it) } })
                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && state.text.isNotEmpty(), onClick = {
                val pw = state.text.toString().toCharArray()
                busy = true
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { action(pw) } }
                    busy = false
                    r.onSuccess { state.clearText(); onDismiss(); onDone(it) }
                        .onFailure { error = if (it is WrongPasswordException) "Wrong password" else it.message ?: "Couldn't open the vault" }
                }
            }) { Text(if (busy) "Checking…" else confirm) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CreateDialog(parent: VfsPath, onDismiss: () -> Unit, create: (String, CharArray) -> VfsPath, onDone: (VfsPath) -> Unit) {
    var name by remember { mutableStateOf("Private") }
    val pw = remember { TextFieldState() }
    val again = remember { TextFieldState() }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val tooShort = pw.text.length in 1 until MIN_PASSWORD
    val mismatch = again.text.isNotEmpty() && again.text.toString() != pw.text.toString()
    val ok = name.isNotBlank() && pw.text.length >= MIN_PASSWORD && again.text.toString() == pw.text.toString()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("New vault") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name") }, singleLine = true, supportingText = { Text("In ${PathNames.name(parent)} as “${name.trim()}.vault”") })
                OutlinedSecureTextField(pw, label = { Text("Password") }, isError = tooShort, supportingText = if (tooShort) ({ Text("At least $MIN_PASSWORD characters") }) else null)
                OutlinedSecureTextField(again, label = { Text("Repeat password") }, isError = mismatch, supportingText = if (mismatch) ({ Text("Passwords don't match") }) else null)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Text("There is no way to recover a forgotten password.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(enabled = ok && !busy, onClick = {
                val chars = pw.text.toString().toCharArray()
                busy = true
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { create(name, chars) } }
                    busy = false
                    r.onSuccess { pw.clearText(); again.clearText(); onDismiss(); onDone(it) }.onFailure { error = it.message ?: "Couldn't create the vault" }
                }
            }) { Text(if (busy) "Creating…" else "Create") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ChangePasswordDialog(v: VaultInfo, onDismiss: () -> Unit) {
    val manager = LocalContext.current.app.vaults
    val old = remember { TextFieldState() }
    val new = remember { TextFieldState() }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Change password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedSecureTextField(old, label = { Text("Current password") })
                OutlinedSecureTextField(new, label = { Text("New password") }, supportingText = { Text("At least $MIN_PASSWORD characters") })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && old.text.isNotEmpty() && new.text.length >= MIN_PASSWORD, onClick = {
                val o = old.text.toString().toCharArray()
                val n = new.text.toString().toCharArray()
                busy = true
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { manager.changePassword(v.id, o, n) } }
                    busy = false
                    r.onSuccess { old.clearText(); new.clearText(); onDismiss() }
                        .onFailure { error = if (it is WrongPasswordException) "Wrong current password" else it.message ?: "Couldn't change it" }
                }
            }) { Text("Change") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } },
    )
}

private const val MIN_PASSWORD = 8
