package dev.strata.files.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.core.content.pm.PackageInfoCompat
import dev.strata.files.BuildConfig
import dev.strata.files.R
import dev.strata.files.data.SettingsRepository
import dev.strata.files.net.update.AppRelease
import dev.strata.files.net.update.ReleaseUpdates
import dev.strata.files.tasks.TaskKind
import dev.strata.files.tasks.TaskManager
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.VfsException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** What the updater knows right now; screens draw from it. */
data class UpdateState(
    val checking: Boolean = false,
    /** A newer release, or null when there is none or nobody has looked yet. */
    val available: AppRelease? = null,
    /** Looked, and the installed version is the newest. */
    val upToDate: Boolean = false,
    /** Short message for the last failed check or download. */
    val error: String? = null,
    /** 0..1 while the APK downloads, else null. */
    val progress: Float? = null,
    /** A downloaded and verified APK waiting for the system installer. */
    val ready: File? = null,
)

/**
 * Self-update from the GitHub releases of [BuildConfig.UPDATE_REPO]: looks for a newer release, downloads its APK
 * through [TaskManager] (progress and cancel in the Tasks sheet), checks that it is this app, signed with the same
 * key and of a higher version code, then opens the system installer. Android itself also refuses an update signed
 * with another key, so this check only spares a useless download prompt.
 *
 * The repository must be public: GitHub does not show a private repository's releases without signing in, and the
 * updater then simply finds nothing.
 */
class AppUpdater(
    private val context: Context,
    private val tasks: TaskManager,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private val releases = ReleaseUpdates(BuildConfig.UPDATE_REPO)
    private val dir = File(context.cacheDir, "updates")
    private val autoChecked = AtomicBoolean(false)

    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** The installed version, e.g. `0.3.0`. */
    val installedVersion: String get() = BuildConfig.VERSION_NAME.substringBefore('-')

    init {
        // An APK left from an earlier update is either installed now or stale.
        scope.launch(Dispatchers.IO) { dir.deleteRecursively() }
    }

    /** Checks once per app start, unless the user turned automatic checks off. Failures stay quiet. */
    fun autoCheck() {
        if (!autoChecked.compareAndSet(false, true)) return
        scope.launch {
            if (settings.settings.first().autoUpdateCheck) check(quiet = true)
        }
    }

    /** Asks GitHub for the newest release; [quiet] keeps a failure from showing an error. */
    fun check(quiet: Boolean = false) {
        if (_state.value.checking || _state.value.progress != null) return
        _state.update { it.copy(checking = true, error = null, upToDate = false) }
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) { releases.newerThan(installedVersion) }
                _state.update { it.copy(checking = false, available = found, upToDate = found == null) }
            } catch (e: Exception) {
                val message = (e as? VfsException)?.message ?: context.getString(R.string.update_check_failed)
                _state.update { it.copy(checking = false, error = if (quiet) null else message) }
            }
        }
    }

    /**
     * Downloads and installs [release]. Without the "install unknown apps" permission, opens that setting first
     * and returns; the user taps Update again after allowing it.
     */
    fun install(release: AppRelease) {
        val current = _state.value
        if (current.progress != null) return
        current.ready?.takeIf { it.isFile }?.let { if (openInstaller(it)) return }
        if (!context.packageManager.canRequestPackageInstalls()) {
            _state.update { it.copy(error = context.getString(R.string.update_allow_installs)) }
            val _ = runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return
        }
        _state.update { it.copy(error = null, progress = 0f, ready = null) }
        tasks.start(TaskKind.OTHER, context.getString(R.string.update_task_title, release.version)) { ctx ->
            try {
                dir.deleteRecursively()
                val target = File(dir, "strata-files-${release.version}.apk")
                var shown = -1
                releases.download(release, target) { done, total ->
                    ctx.progress(OperationProgress(release.apkName, 0, 1, done, total))
                    val percent = if (total > 0) (done * 100 / total).toInt() else 0
                    if (percent != shown) {
                        shown = percent
                        _state.update { it.copy(progress = percent / 100f) }
                    }
                }
                try {
                    verify(target)
                } catch (e: Exception) {
                    target.delete()
                    throw e
                }
                _state.update { it.copy(progress = null, ready = target) }
                withContext(Dispatchers.Main) { openInstaller(target) }
                OperationResult(1, 0, emptyList())
            } catch (e: Throwable) {
                val message = (e as? VfsException)?.message
                _state.update { it.copy(progress = null, error = message) }
                throw e
            }
        }
    }

    /** Hands [apk] to the system installer; false when no installer could be opened (e.g. from the background). */
    private fun openInstaller(apk: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.isSuccess

    /** Same package, higher version code, signed by the same key (or a rotation of it). */
    @Suppress("DEPRECATION")
    private fun verify(apk: File) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags) ?: throw VfsException(context.getString(R.string.update_bad_apk))
        val installed = pm.getPackageInfo(context.packageName, flags)
        if (archive.packageName != installed.packageName) throw VfsException(context.getString(R.string.update_bad_apk))
        if (PackageInfoCompat.getLongVersionCode(archive) <= PackageInfoCompat.getLongVersionCode(installed)) {
            throw VfsException(context.getString(R.string.update_not_newer))
        }
        val sameKey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val next = archive.signingInfo
            val current = installed.signingInfo
            if (next == null || current == null) {
                false
            } else {
                val nextSigners = next.apkContentsSigners.toSet()
                val currentSigners = current.apkContentsSigners.toSet()
                nextSigners == currentSigners ||
                    (!next.hasMultipleSigners() && !current.hasMultipleSigners() &&
                        next.signingCertificateHistory.orEmpty().toSet().containsAll(currentSigners))
            }
        } else {
            archive.signatures.orEmpty().toSet() == installed.signatures.orEmpty().toSet()
        }
        if (!sameKey) throw VfsException(context.getString(R.string.update_other_key))
    }
}
