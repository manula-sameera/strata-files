package dev.strata.files.ui.apps

import dev.strata.files.R
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.strata.files.ui.components.size
import dev.strata.files.util.FileOpener
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsEntry
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What an .apk file says about itself, read with the package manager without installing it. */
data class ApkInfo(
    val label: String,
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val icon: Drawable?,
    val signer: String?,
    val sha256: String?,
    /** Permission name to whether it is dangerous (runtime) for the user. */
    val permissions: List<Pair<String, Boolean>>,
    val installed: Installed?,
)

/** The installed app with the same package name, and whether its certificate matches the APK's. */
data class Installed(val versionName: String?, val versionCode: Long, val sameSigner: Boolean?)

object ApkReader {
    /** Blocking: call off the main thread. Null when the file isn't an APK Android can read. */
    @Suppress("DEPRECATION")
    fun read(context: Context, file: File): ApkInfo? {
        val pm = context.packageManager
        val flags = PackageManager.GET_PERMISSIONS or
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pi = pm.getPackageArchiveInfo(file.path, flags) ?: return null
        val ai = pi.applicationInfo ?: return null
        // Without these the label and icon can't be loaded from the archive.
        ai.sourceDir = file.path
        ai.publicSourceDir = file.path
        val cert = certificates(pi).firstOrNull()
        val installed = runCatching {
            val other = pm.getPackageInfo(pi.packageName, if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
            val theirs = certificates(other).firstOrNull()
            Installed(other.versionName, versionCode(other), if (cert != null && theirs != null) cert.contentEquals(theirs) else null)
        }.getOrNull()
        val x509 = cert?.let { runCatching { CertificateFactory.getInstance("X.509").generateCertificate(it.inputStream()) as X509Certificate }.getOrNull() }
        return ApkInfo(
            label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(pi.packageName),
            packageName = pi.packageName,
            versionName = pi.versionName,
            versionCode = versionCode(pi),
            minSdk = ai.minSdkVersion,
            targetSdk = ai.targetSdkVersion,
            icon = runCatching { ai.loadIcon(pm) }.getOrNull(),
            signer = x509?.subjectX500Principal?.name,
            sha256 = cert?.let { MessageDigest.getInstance("SHA-256").digest(it).joinToString(":") { b -> "%02X".format(b) } },
            permissions = pi.requestedPermissions.orEmpty().map { name -> name to isDangerous(pm, name) }.sortedBy { (n, d) -> (if (d) "0" else "1") + n },
            installed = installed,
        )
    }

    @Suppress("DEPRECATION")
    private fun certificates(pi: PackageInfo): List<ByteArray> =
        if (Build.VERSION.SDK_INT >= 28) {
            val si = pi.signingInfo ?: return emptyList()
            (if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory)?.map { it.toByteArray() }.orEmpty()
        } else {
            pi.signatures?.map { it.toByteArray() }.orEmpty()
        }

    @Suppress("DEPRECATION")
    private fun versionCode(pi: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()

    private fun isDangerous(pm: PackageManager, name: String): Boolean = runCatching {
        val info = pm.getPermissionInfo(name, 0)
        val base = if (Build.VERSION.SDK_INT >= 28) info.protection else @Suppress("DEPRECATION") (info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE)
        base == PermissionInfo.PROTECTION_DANGEROUS
    }.getOrDefault(false)
}

/** "Android 8.0" for an SDK level, else "SDK n". */
private fun androidVersion(sdk: Int): String = when (sdk) {
    0 -> "unknown"
    in 1..25 -> "SDK $sdk"
    26 -> "8.0"; 27 -> "8.1"; 28 -> "9"; 29 -> "10"; 30 -> "11"; 31 -> "12"; 32 -> "12L"; 33 -> "13"; 34 -> "14"; 35 -> "15"; 36 -> "16"
    else -> "SDK $sdk"
}

/** APK details before installing (design canvas: "APK details"). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApkInspectorScreen(entry: VfsEntry, onBack: () -> Unit, onOpenAsArchive: () -> Unit) {
    val context = LocalContext.current
    val info by produceState<Result<ApkInfo?>?>(null, entry.path) {
        value = withContext(Dispatchers.IO) { runCatching { ApkReader.read(context, File(entry.path.path)) } }
    }
    val colors = MaterialTheme.colorScheme
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("APK details")
                        Text(
                            "${entry.path.parent?.let(PathNames::name).orEmpty()} › ${entry.name}", style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().padding(16.dp, 12.dp)) {
                OutlinedButton(onClick = onOpenAsArchive, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.open_as_archive)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { FileOpener.share(context, listOf(entry.path)) }, modifier = Modifier.weight(1f)) { Text("Share") }
                    Button(onClick = { FileOpener.open(context, entry.path) }, modifier = Modifier.weight(1f)) { Text("Install") }
                }
            }
        },
    ) { padding ->
        val result = info
        val apk = result?.getOrNull()
        when {
            result == null -> Text("Reading…", Modifier.padding(padding).padding(24.dp))
            apk == null -> Text("Android can't read this APK: it may be damaged or a split part.", Modifier.padding(padding).padding(24.dp))
            else -> LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerLowest) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            apk.icon?.let { Image(it.toBitmap(112, 112).asImageBitmap(), null, Modifier.size(56.dp)) }
                            Column {
                                Text(apk.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text("${apk.packageName} · ${apk.versionName ?: "?"} (${apk.versionCode})", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
                apk.installed?.let { inst ->
                    item {
                        val (text, warn) = when {
                            inst.sameSigner == false -> "Installed version ${inst.versionName} is signed with a different certificate. Android will refuse this as an update." to true
                            inst.versionCode > apk.versionCode -> "Installed version ${inst.versionName} is newer. This would be a downgrade." to true
                            inst.versionCode == apk.versionCode -> "This version is already installed." to false
                            else -> "Installed version ${inst.versionName} is signed with the same certificate. This is an update." to false
                        }
                        Surface(shape = RoundedCornerShape(16.dp), color = if (warn) colors.errorContainer else colors.secondaryContainer) {
                            Text(text, Modifier.fillMaxWidth().padding(14.dp, 12.dp), color = if (warn) colors.onErrorContainer else colors.onSecondaryContainer, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                item {
                    Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerLowest) {
                        Column {
                            Fact("Size", context.size(entry.size))
                            Fact("Android", "${androidVersion(apk.minSdk)} and up (SDK ${apk.minSdk}), targets ${apk.targetSdk}")
                            Fact("Signed by", apk.signer ?: "Not signed")
                            apk.sha256?.let { Fact("Certificate SHA-256", it, mono = true) }
                        }
                    }
                }
                item {
                    Text("Permissions · ${apk.permissions.size}", style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
                }
                items(apk.permissions) { (name, dangerous) ->
                    ListItem(
                        supportingContent = { Text(name, style = MaterialTheme.typography.bodySmall) },
                        trailingContent = {
                            Surface(shape = RoundedCornerShape(8.dp), color = if (dangerous) colors.errorContainer else colors.surfaceContainerHigh) {
                                Text(
                                    if (dangerous) "Asks you" else "Normal", Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelMedium, color = if (dangerous) colors.onErrorContainer else colors.onSurfaceVariant,
                                )
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    ) { Text(name.substringAfterLast('.').replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }) }
                }
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String, mono: Boolean = false) {
    ListItem(
        supportingContent = { Text(value, fontFamily = if (mono) FontFamily.Monospace else null, style = MaterialTheme.typography.bodyMedium) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    ) { Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
}
