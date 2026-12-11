package dev.strata.files.apps

import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import dev.strata.files.storage.StorageAccess
import dev.strata.files.vfs.OperationProgress
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class AppInfo(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val isSystem: Boolean,
    /** Base APK first, then split APKs. */
    val apks: List<File>,
    /** APK files only; [totalBytes] adds data and cache when usage access is granted. */
    val apkBytes: Long,
    val totalBytes: Long?,
    val installedAt: Long,
    val updatedAt: Long,
    val lastUsed: Long?,
    val launchable: Boolean,
) {
    val hasSplits: Boolean get() = apks.size > 1
    val sizeBytes: Long get() = totalBytes ?: apkBytes
    /** File name a backup gets: label and version, .apks when there are split APKs. */
    val backupName: String
        get() = "${label.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()}_${versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")}" +
            if (hasSplits) ".apks" else ".apk"
}

/**
 * Installed apps through PackageManager. Listing every app needs QUERY_ALL_PACKAGES (see docs/SECURITY.md);
 * sizes beyond the APK files and last-used times need the user to grant usage access.
 */
object Apps {
    fun backupDir(): File = File(StorageAccess.primaryStoragePath(), "Strata/App backups")

    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun usageAccessIntent(): Intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)

    /** Blocking: loads labels and sizes for every installed package. */
    fun list(context: Context): List<AppInfo> {
        val pm = context.packageManager
        val packages: List<PackageInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }
        val usage = hasUsageAccess(context)
        val stats = if (usage) context.getSystemService(StorageStatsManager::class.java) else null
        val lastUsed: Map<String, Long> = if (usage) {
            val now = System.currentTimeMillis()
            runCatching {
                context.getSystemService(UsageStatsManager::class.java)
                    .queryAndAggregateUsageStats(now - 180L * 24 * 3600 * 1000, now)
                    .mapValues { it.value.lastTimeUsed }
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
        return packages.mapNotNull { p ->
            val ai = p.applicationInfo ?: return@mapNotNull null
            val apks = listOfNotNull(ai.sourceDir) + ai.splitSourceDirs.orEmpty()
            val files = apks.map(::File)
            val total = stats?.let { s ->
                runCatching { s.queryStatsForPackage(ai.storageUuid, p.packageName, Process.myUserHandle()) }
                    .getOrNull()?.let { it.appBytes + it.dataBytes + it.cacheBytes }
            }
            AppInfo(
                packageName = p.packageName,
                label = ai.loadLabel(pm).toString(),
                versionName = p.versionName ?: "",
                versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong(),
                isSystem = ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                apks = files,
                apkBytes = files.sumOf { it.length() },
                totalBytes = total,
                installedAt = p.firstInstallTime,
                updatedAt = p.lastUpdateTime,
                lastUsed = lastUsed[p.packageName]?.takeIf { it > 0 },
                launchable = pm.getLaunchIntentForPackage(p.packageName) != null,
            )
        }
    }

    /**
     * Writes the app's APK to [dir]: a plain .apk, or for apps with split APKs a .apks zip holding
     * `base.apk` and every `split_*.apk` (the layout split-APK installers read). Returns the file.
     */
    suspend fun backup(app: AppInfo, dir: File, onProgress: (OperationProgress) -> Unit): File {
        dir.mkdirs()
        val target = File(dir, app.backupName)
        val tmp = File(dir, ".${app.backupName}.part")
        val total = app.apkBytes
        var done = 0L
        suspend fun pump(input: InputStream, out: java.io.OutputStream) {
            val buf = ByteArray(64 * 1024)
            input.use {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = it.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    onProgress(OperationProgress(app.label, 0, 1, done, total))
                }
            }
        }
        try {
            tmp.outputStream().buffered().use { out ->
                if (!app.hasSplits) {
                    pump(app.apks.first().inputStream(), out)
                } else {
                    ZipOutputStream(out).use { zip ->
                        app.apks.forEachIndexed { i, f ->
                            zip.putNextEntry(ZipEntry(if (i == 0) "base.apk" else f.name))
                            pump(f.inputStream(), zip)
                            zip.closeEntry()
                        }
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) throw java.io.IOException("can't write ${target.name}")
        } finally {
            tmp.delete()
        }
        return target
    }

    /** Backed-up .apk / .apks files, newest first. */
    fun backups(): List<File> =
        backupDir().listFiles { f -> f.isFile && (f.name.endsWith(".apk", true) || f.name.endsWith(".apks", true)) }
            ?.sortedByDescending { it.lastModified() }.orEmpty()

    fun uninstall(context: Context, packageName: String) {
        context.startActivity(Intent(Intent.ACTION_DELETE, "package:$packageName".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun openInStore(context: Context, packageName: String) {
        val market = Intent(Intent.ACTION_VIEW, "market://details?id=$packageName".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(market)
        } catch (e: android.content.ActivityNotFoundException) {
            context.startActivity(Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=$packageName".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun openAppInfo(context: Context, packageName: String) {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun launch(context: Context, packageName: String) {
        context.packageManager.getLaunchIntentForPackage(packageName)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /**
     * Installs a .apks backup (base + split APKs) through a PackageInstaller session. The system asks the user
     * to confirm; [InstallResultReceiver] shows that prompt and the result.
     */
    suspend fun installSplits(context: Context, bundle: File, onProgress: (OperationProgress) -> Unit) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = installer.createSession(params)
        val session = installer.openSession(id)
        try {
            ZipFile(bundle).use { zip ->
                val apks = zip.entries().toList().filter { !it.isDirectory && it.name.endsWith(".apk", true) }
                if (apks.isEmpty()) throw dev.strata.files.vfs.VfsException("no APKs in ${bundle.name}")
                val total = apks.sumOf { it.size.coerceAtLeast(0) }
                var done = 0L
                for (e in apks) {
                    session.openWrite(e.name.substringAfterLast('/'), 0, e.size).use { out ->
                        zip.getInputStream(e).use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                onProgress(OperationProgress(bundle.name, 0, 1, done, total))
                            }
                        }
                        session.fsync(out)
                    }
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, id, Intent(context, InstallResultReceiver::class.java), flags)
            session.commit(pending.intentSender)
        } catch (e: Exception) {
            session.abandon()
            throw e
        } finally {
            session.close()
        }
    }
}

/** Receives PackageInstaller results: shows the system confirmation, then a short result message. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Toast.makeText(context, "App installed", Toast.LENGTH_SHORT).show()
            else -> Toast.makeText(
                context,
                "Install failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}
