package dev.strata.files.ui.lock

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.security.AppLock
import dev.strata.files.security.AppLockConfig

/**
 * Shows [content] only while the app is unlocked. When locked the content leaves the composition (so no dialog or
 * screen of it can show over the lock), keeping what it saved with rememberSaveable for when it comes back.
 * [picker] screens opened by other apps skip the lock when the user chose not to lock them.
 */
@Composable
fun AppLockGate(picker: Boolean = false, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val lock = context.app.lock
    val config by lock.config.collectAsStateWithLifecycle()
    val locked by lock.locked.collectAsStateWithLifecycle()
    val gated = !picker || config.lockPickers
    SecureWindow(config.enabled && config.hideInRecents)
    val holder = rememberSaveableStateHolder()
    if (gated && locked) {
        LockScreen(lock)
    } else {
        holder.SaveableStateProvider("content") { content() }
    }
}

/** Keeps the app's content out of the recent apps screen. */
@Composable
private fun SecureWindow(on: Boolean) {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity, on) {
        if (Build.VERSION.SDK_INT >= 33) {
            // Hides the recents thumbnail without blocking screenshots.
            activity.setRecentsScreenshotEnabled(!on)
        } else if (on) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose { }
    }
}

@Composable
private fun LockScreen(lock: AppLock) {
    val activity = LocalContext.current.findActivity()
    var error by remember { mutableStateOf<String?>(null) }
    val authenticate = rememberAuthenticator(lock) { ok, message -> if (ok) lock.unlock() else error = message }
    // Ask each time the app comes to the front; after a cancel only the button asks again, until the app leaves.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (!lock.authenticating && error == null) authenticate("Unlock Strata Files")
                Lifecycle.Event.ON_STOP -> if (!lock.authenticating) error = null
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    BackHandler { activity?.moveTaskToBack(true) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
            Text("Strata Files is locked", style = MaterialTheme.typography.headlineSmall)
            Text(
                error ?: "Unlock with your fingerprint, face or screen lock.",
                style = MaterialTheme.typography.bodyMedium,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 300.dp),
            )
            Button(onClick = { error = null; authenticate("Unlock Strata Files") }) { Text("Unlock") }
        }
    }
}

/**
 * Asks for the phone's screen lock: the biometric prompt with a PIN/pattern/password fallback on Android 10+,
 * the system's confirm-credential screen before that. Calls [onResult] with false and a short message on failure.
 */
@Composable
fun rememberAuthenticator(lock: AppLock, onResult: (Boolean, String?) -> Unit): (String) -> Unit {
    val context = LocalContext.current
    val result by rememberUpdatedState(onResult)
    val keyguard = remember(context) { context.getSystemService(KeyguardManager::class.java) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        lock.authenticating = false
        result(r.resultCode == Activity.RESULT_OK, if (r.resultCode == Activity.RESULT_OK) null else "Not unlocked")
    }
    return remember(context, launcher) {
        { title: String ->
            when {
                keyguard?.isDeviceSecure != true -> {
                    // Without a screen lock nothing can be checked; the lock is off until one is set.
                    lock.update { it.copy(enabled = false) }
                    result(true, null)
                }
                Build.VERSION.SDK_INT >= 29 -> {
                    val builder = BiometricPrompt.Builder(context).setTitle(title)
                    if (Build.VERSION.SDK_INT >= 30) {
                        builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    } else {
                        @Suppress("DEPRECATION")
                        builder.setDeviceCredentialAllowed(true)
                    }
                    lock.authenticating = true
                    builder.build().authenticate(CancellationSignal(), context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            lock.authenticating = false
                            result(true, null)
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            lock.authenticating = false
                            result(false, errString.toString())
                        }
                    })
                }
                else -> {
                    @Suppress("DEPRECATION")
                    val intent = keyguard.createConfirmDeviceCredentialIntent(title, null)
                    if (intent == null) {
                        result(true, null)
                    } else {
                        lock.authenticating = true
                        launcher.launch(intent)
                    }
                }
            }
        }
    }
}

/** Settings › App lock (design canvas: "App lock"). Turning the lock on or off asks for the screen lock first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppLockScreen(onBack: () -> Unit) {
    val lock = LocalContext.current.app.lock
    val config by lock.config.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<Boolean?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val authenticate = rememberAuthenticator(lock) { ok, message ->
        val want = pending
        pending = null
        if (ok && want != null) { lock.update { it.copy(enabled = want) }; lock.unlock(); error = null } else if (!ok) error = message
    }
    val canLock = remember { lock.canLock() }
    fun toggle(on: Boolean) {
        pending = on
        authenticate(if (on) "Confirm it's you to turn on App lock" else "Confirm it's you to turn off App lock")
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("App lock") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = canLock) { toggle(!config.enabled) }.padding(20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.onPrimary)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Lock Strata Files", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(
                            if (canLock) "Fingerprint, face or your screen lock" else "Set a screen lock in Android settings first",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Switch(checked = config.enabled, enabled = canLock, onCheckedChange = ::toggle)
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Lock again after", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    AppLockConfig.DELAYS.forEachIndexed { i, d ->
                        SegmentedButton(
                            selected = config.delaySeconds == d,
                            onClick = { lock.update { it.copy(delaySeconds = d) } },
                            shape = SegmentedButtonDefaults.itemShape(i, AppLockConfig.DELAYS.size),
                            enabled = config.enabled,
                        ) { Text(delayLabel(d)) }
                    }
                }
            }

            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column {
                    Option(
                        "Hide content in recent apps",
                        if (Build.VERSION.SDK_INT >= 33) "Shows a blank preview instead of your files" else "Also blocks screenshots in Strata",
                        config.hideInRecents, config.enabled,
                    ) { v -> lock.update { it.copy(hideInRecents = v) } }
                    Option("Lock pickers and Save to", "Other apps opening Strata ask too", config.lockPickers, config.enabled) { v ->
                        lock.update { it.copy(lockPickers = v) }
                    }
                }
            }
            Text(
                "Strata never sees or stores your fingerprint, face or PIN: Android checks them.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Option(title: String, body: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(body) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) },
    )
}

private fun delayLabel(seconds: Int) = when {
    seconds == 0 -> "At once"
    seconds < 60 -> "$seconds s"
    else -> "${seconds / 60} min"
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
