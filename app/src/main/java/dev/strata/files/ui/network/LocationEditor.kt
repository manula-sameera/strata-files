package dev.strata.files.ui.network

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.strata.files.app
import dev.strata.files.net.FtpSecurity
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteLocation
import dev.strata.files.net.Secret
import dev.strata.files.network.LanHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Protocol choices as the design canvas shows them: FTPS is FTP with TLS. */
private enum class Kind(val label: String, val protocol: Protocol) {
    SMB("SMB", Protocol.SMB), FTP("FTP", Protocol.FTP), FTPS("FTPS", Protocol.FTP), SFTP("SFTP", Protocol.SFTP), WEBDAV("WebDAV", Protocol.WEBDAV), S3("S3", Protocol.S3)
}

private enum class Auth { PASSWORD, KEY, ANONYMOUS }

private sealed interface TestState {
    data object Idle : TestState
    data object Running : TestState
    data class Ok(val pinned: String?) : TestState
    data class Failed(val message: String) : TestState
}

/**
 * Add or edit a saved server (design canvas: "Add server"). Full-screen dialog with "Test connection";
 * host keys and certificates accepted during the test are saved with the location.
 */
@Composable
fun LocationEditor(existing: RemoteLocation?, discovered: LanHost?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val c = context.app
    val scope = rememberCoroutineScope()
    val hasSavedSecret = existing?.let { c.locations.hasSecret(it.id) } ?: false

    var kind by rememberSaveable {
        mutableStateOf(
            when {
                existing == null -> Kind.SMB
                existing.protocol == Protocol.FTP && existing.ftpSecurity != FtpSecurity.NONE -> Kind.FTPS
                else -> Kind.entries.first { it.protocol == existing.protocol }
            },
        )
    }
    var host by rememberSaveable { mutableStateOf(existing?.host ?: discovered?.address ?: "") }
    var port by rememberSaveable { mutableStateOf(existing?.port?.takeIf { it > 0 }?.toString() ?: "") }
    var path by rememberSaveable { mutableStateOf(existing?.path ?: "") }
    var name by rememberSaveable { mutableStateOf(existing?.displayName ?: discovered?.name ?: "") }
    var user by rememberSaveable { mutableStateOf(existing?.username ?: "") }
    var domain by rememberSaveable { mutableStateOf(existing?.domain ?: "") }
    var auth by rememberSaveable { mutableStateOf(if (existing != null && existing.username.isBlank()) Auth.ANONYMOUS else Auth.PASSWORD) }
    // Secrets stay out of saved instance state.
    val passwordState = remember { TextFieldState() }
    val password = passwordState.text.toString()
    var showPassword by remember { mutableStateOf(false) }
    var keyText by remember { mutableStateOf<String?>(null) }
    var keyName by remember { mutableStateOf<String?>(null) }
    val passphraseState = remember { TextFieldState() }
    val passphrase = passphraseState.text.toString()
    var implicitTls by rememberSaveable { mutableStateOf(existing?.ftpSecurity == FtpSecurity.IMPLICIT) }
    var passive by rememberSaveable { mutableStateOf(existing?.ftpPassive ?: true) }
    var encoding by rememberSaveable { mutableStateOf(existing?.ftpEncoding ?: "UTF-8") }
    var https by rememberSaveable { mutableStateOf(existing?.webdavHttps ?: true) }
    var region by rememberSaveable { mutableStateOf(existing?.s3Region ?: "us-east-1") }
    var pathStyle by rememberSaveable { mutableStateOf(existing?.s3PathStyle ?: false) }
    var hostKey by remember { mutableStateOf(existing?.sshHostKey) }
    var certificate by remember { mutableStateOf(existing?.tlsCertificate) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var test by remember { mutableStateOf<TestState>(TestState.Idle) }
    var error by remember { mutableStateOf<String?>(null) }

    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { s ->
                // Keys are a few KB; read at most 64 KB + 1 and refuse anything larger.
                val buf = ByteArray(64 * 1024 + 1)
                var n = 0
                while (n < buf.size) {
                    val r = s.read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
                if (n > 64 * 1024) null else String(buf, 0, n, Charsets.UTF_8)
            }
        }.getOrNull()
        if (text == null || !text.contains("PRIVATE KEY")) {
            error = "That file doesn't look like a private key"
        } else {
            keyText = text
            keyName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur ->
                if (cur.moveToFirst()) cur.getString(0) else null
            } ?: "Private key"
            error = null
        }
    }

    val protocol = kind.protocol
    if (auth == Auth.KEY && kind != Kind.SFTP) auth = Auth.PASSWORD
    if (auth == Auth.ANONYMOUS && (kind == Kind.SFTP || kind == Kind.S3)) auth = Auth.PASSWORD

    fun draft(): RemoteLocation {
        val base = RemoteLocation(
            id = existing?.id ?: c.locations.newId(),
            protocol = protocol,
            displayName = name.trim().ifEmpty { host.trim() },
            host = host.trim(),
            port = port.toIntOrNull() ?: 0,
            path = path.trim(),
            username = if (auth == Auth.ANONYMOUS) "" else user.trim(),
            domain = domain.trim(),
            ftpSecurity = when {
                kind != Kind.FTPS -> FtpSecurity.NONE
                implicitTls -> FtpSecurity.IMPLICIT
                else -> FtpSecurity.EXPLICIT
            },
            ftpPassive = passive,
            ftpEncoding = encoding.trim().ifEmpty { "UTF-8" },
            webdavHttps = https,
            s3Region = region.trim().ifEmpty { "us-east-1" },
            s3PathStyle = pathStyle,
            sshHostKey = hostKey,
            tlsCertificate = certificate,
        )
        // A pinned identity belongs to one host and port: changing either forgets it.
        return if (existing != null && (existing.host != base.host || existing.effectivePort != base.effectivePort || existing.protocol != base.protocol)) {
            base.copy(sshHostKey = null, tlsCertificate = null)
        } else {
            base
        }
    }

    /** Null keeps the saved secret (editing without typing a new one). */
    fun newSecret(): Secret? = when (auth) {
        Auth.ANONYMOUS -> Secret.NONE
        Auth.PASSWORD -> if (password.isEmpty() && hasSavedSecret) null else Secret(password = password.toCharArray())
        Auth.KEY -> when {
            keyText != null -> Secret(privateKey = keyText, passphrase = passphrase.takeIf { it.isNotEmpty() }?.toCharArray())
            hasSavedSecret -> null
            else -> Secret.NONE
        }
    }

    fun validate(): String? = when {
        host.isBlank() -> "Enter the server's address"
        host.contains("://") || host.contains('/') -> "Enter only the server name or IP address, without ftp:// or a path"
        port.isNotEmpty() && port.toIntOrNull() !in 1..65535 -> "Port must be between 1 and 65535"
        kind == Kind.S3 && user.isBlank() -> "Enter the access key ID"
        kind == Kind.S3 && password.isEmpty() && !hasSavedSecret -> "Enter the secret access key"
        auth != Auth.ANONYMOUS && user.isBlank() -> "Enter a user name"
        auth == Auth.KEY && keyText == null && !hasSavedSecret -> "Choose a private key file"
        else -> null
    }

    fun runTest() {
        error = validate() ?: run { test = TestState.Running; null }
        if (error != null) return
        val loc = draft()
        val typed = newSecret()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val secret = typed ?: existing?.let { c.locations.secret(it.id) } ?: Secret.NONE
                    c.remote(protocol).testConnection(loc, secret)
                }
            }
            test = result.fold(
                onSuccess = { tested ->
                    hostKey = tested.sshHostKey
                    certificate = tested.tlsCertificate
                    TestState.Ok(tested.sshHostKey ?: tested.tlsCertificate)
                },
                onFailure = { TestState.Failed(it.message ?: "Connection failed") },
            )
        }
    }

    fun save() {
        error = validate()
        if (error != null) return
        val loc = draft()
        val secret = newSecret()
        scope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { c.locations.save(loc, secret) } }
            saved.onSuccess { onDismiss() }.onFailure { error = "Couldn't save: ${it.message ?: "secure storage is not available"}" }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close") }
                    Text(if (existing == null) "Add server" else "Edit server", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Button(onClick = ::save) { Text("Save") }
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        Kind.entries.forEachIndexed { i, k ->
                            SegmentedButton(
                                selected = kind == k,
                                onClick = { kind = k; test = TestState.Idle },
                                shape = SegmentedButtonDefaults.itemShape(i, Kind.entries.size),
                                icon = {},
                            ) { Text(k.label, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                    if (kind == Kind.S3) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            S3_PRESETS.forEach { pr ->
                                FilterChip(
                                    selected = host == pr.host && region == pr.region,
                                    onClick = { host = pr.host; region = pr.region; pathStyle = pr.pathStyle; port = pr.port; https = pr.https },
                                    label = { Text(pr.label) },
                                )
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(host, { host = it }, label = { Text(if (kind == Kind.S3) "Endpoint" else "Host") }, singleLine = true, modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                        val defaultPort = draft().effectivePort.takeIf { port.isEmpty() }
                        OutlinedTextField(port, { v -> port = v.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
                            placeholder = { defaultPort?.let { Text(it.toString()) } }, modifier = Modifier.width(96.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                    OutlinedTextField(
                        path, { path = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text(when (kind) { Kind.SMB -> "Share (optional)"; Kind.WEBDAV -> "Path"; Kind.S3 -> "Bucket (optional)"; else -> "Remote folder (optional)" }) },
                        supportingText = {
                            Text(
                                when (kind) {
                                    Kind.SMB -> "Leave blank to see all shares, or enter share or share/folder"
                                    Kind.WEBDAV -> "Nextcloud: /remote.php/dav/files/USERNAME"
                                    Kind.S3 -> "bucket or bucket/folder; blank shows every bucket"
                                    else -> "Leave blank to start in your home folder"
                                },
                            )
                        },
                    )
                    if (kind == Kind.S3) {
                        OutlinedTextField(region, { region = it.trim() }, label = { Text("Region") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            supportingText = { Text("us-east-1 for most servers; auto for Cloudflare R2") })
                    }
                    OutlinedTextField(name, { name = it }, label = { Text("Display name") }, singleLine = true, placeholder = { Text(host.ifBlank { "My server" }) }, modifier = Modifier.fillMaxWidth())

                    if (kind != Kind.S3) Text("Sign in with", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val auths = if (kind == Kind.S3) emptyList() else buildList {
                        add(Auth.PASSWORD to "Password")
                        if (kind == Kind.SFTP) add(Auth.KEY to "Key file")
                        if (kind != Kind.SFTP) add(Auth.ANONYMOUS to if (kind == Kind.SMB) "Guest" else "Anonymous")
                    }
                    if (auths.isNotEmpty()) SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        auths.forEachIndexed { i, (a, label) ->
                            SegmentedButton(selected = auth == a, onClick = { auth = a }, shape = SegmentedButtonDefaults.itemShape(i, auths.size), icon = {}) { Text(label) }
                        }
                    }
                    if (auth != Auth.ANONYMOUS) {
                        OutlinedTextField(user, { user = it }, label = { Text(if (kind == Kind.S3) "Access key ID" else "User name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    if (auth == Auth.PASSWORD) {
                        OutlinedSecureTextField(
                            passwordState, label = { Text(if (kind == Kind.S3) "Secret access key" else "Password") }, modifier = Modifier.fillMaxWidth(),
                            placeholder = { if (hasSavedSecret) Text("Saved · leave blank to keep") },
                            textObfuscationMode = if (showPassword) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                            trailingIcon = {
                                IconButton(onClick = { showPassword = !showPassword }) {
                                    Icon(if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility, if (showPassword) "Hide password" else "Show password")
                                }
                            },
                            supportingText = { Text("Stored encrypted with a key in the Android Keystore") },
                        )
                    }
                    if (auth == Auth.KEY) {
                        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Default.Key, null, tint = MaterialTheme.colorScheme.primary)
                                Column(Modifier.weight(1f)) {
                                    Text(keyName ?: if (hasSavedSecret) "Saved key" else "No key chosen", style = MaterialTheme.typography.bodyLarge)
                                    Text("OpenSSH or PEM private key · stored encrypted", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = { keyPicker.launch(arrayOf("*/*")) }) { Text(if (keyName == null && !hasSavedSecret) "Choose" else "Change") }
                            }
                        }
                        OutlinedSecureTextField(passphraseState, label = { Text("Key passphrase (if any)") }, modifier = Modifier.fillMaxWidth())
                    }
                    if (kind == Kind.WEBDAV && !https && auth == Auth.PASSWORD) {
                        Text("Without HTTPS the password is sent unencrypted.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (kind == Kind.S3 && !https) {
                        Text("Without HTTPS your files travel unencrypted. The secret key itself is never sent: it only signs requests.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (kind == Kind.FTP && auth == Auth.PASSWORD) {
                        Text("Plain FTP sends the password unencrypted. Use FTPS or SFTP if the server supports it.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }

                    TestCard(test, onTest = ::runTest)
                    PinnedIdentity(protocol, hostKey, certificate, onForget = { hostKey = null; certificate = null; test = TestState.Idle })

                    TextButton(onClick = { advanced = !advanced }) {
                        Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
                        Text("Advanced", Modifier.padding(start = 8.dp))
                    }
                    if (advanced) {
                        when (kind) {
                            Kind.SMB -> OutlinedTextField(domain, { domain = it }, label = { Text("Domain or workgroup (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Kind.FTP, Kind.FTPS -> {
                                if (kind == Kind.FTPS) SwitchRow("Implicit TLS", "Older servers on port 990. Off means explicit TLS (AUTH TLS).", implicitTls) { implicitTls = it }
                                SwitchRow("Passive mode", "Works through most routers and firewalls", passive) { passive = it }
                                OutlinedTextField(encoding, { encoding = it }, label = { Text("File name encoding") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            }
                            Kind.WEBDAV -> SwitchRow("HTTPS", "Encrypted connection (recommended)", https) { https = it }
                            Kind.S3 -> {
                                SwitchRow("HTTPS", "Encrypted connection (recommended)", https) { https = it }
                                SwitchRow("Path-style addresses", "For MinIO and most self-hosted servers", pathStyle) { pathStyle = it }
                            }
                            Kind.SFTP -> Text("SFTP has no further settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
    }
}

@Composable
private fun TestCard(state: TestState, onTest: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = when (state) {
        is TestState.Failed -> MaterialTheme.colorScheme.errorContainer
        is TestState.Ok -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (state) {
                TestState.Idle -> Text("Check the settings before saving.", style = MaterialTheme.typography.bodyMedium)
                TestState.Running -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Connecting…", style = MaterialTheme.typography.bodyMedium)
                }
                is TestState.Ok -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(18.dp))
                    Text("Test passed: signed in and listed the folder", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
                is TestState.Failed -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
                    Text(state.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            OutlinedButton(onClick = onTest, enabled = state != TestState.Running) {
                Text(if (state == TestState.Idle) "Test connection" else "Test again")
            }
        }
    }
}

@Composable
private fun PinnedIdentity(protocol: Protocol, hostKey: String?, certificate: String?, onForget: () -> Unit) {
    val (label, value) = when {
        protocol == Protocol.SFTP && hostKey != null -> "Trusted host key" to hostKey
        protocol != Protocol.SFTP && protocol != Protocol.SMB && certificate != null -> "Trusted certificate (SHA-256)" to certificate
        else -> return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(8.dp))
        }
        TextButton(onClick = onForget) { Text("Forget it (ask again on next connection)") }
    }
}

@Composable
private fun SwitchRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

/** One-tap settings for common S3 providers; capitalised parts of the endpoint are for the user to fill in. */
private data class S3Preset(val label: String, val host: String, val region: String, val pathStyle: Boolean, val port: String = "", val https: Boolean = true)

private val S3_PRESETS = listOf(
    S3Preset("AWS", "s3.us-east-1.amazonaws.com", "us-east-1", pathStyle = false),
    S3Preset("Cloudflare R2", "ACCOUNT_ID.r2.cloudflarestorage.com", "auto", pathStyle = true),
    S3Preset("Backblaze B2", "s3.us-west-004.backblazeb2.com", "us-west-004", pathStyle = false),
    S3Preset("Wasabi", "s3.wasabisys.com", "us-east-1", pathStyle = false),
    S3Preset("MinIO", "", "us-east-1", pathStyle = true, port = "9000", https = false),
)
