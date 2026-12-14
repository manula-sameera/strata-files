package dev.strata.files

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import android.os.Build
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.svg.SvgDecoder
import coil3.video.VideoFrameDecoder
import dev.strata.files.analysis.StorageAnalysis
import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.archive.ArchiveOperations
import dev.strata.files.data.SettingsRepository
import dev.strata.files.net.Protocol
import dev.strata.files.net.RemoteFileSystem
import dev.strata.files.net.ftp.FtpFileSystem
import dev.strata.files.net.sftp.SftpFileSystem
import dev.strata.files.net.smb.SmbFileSystem
import dev.strata.files.net.webdav.WebDavFileSystem
import dev.strata.files.network.LanDiscovery
import dev.strata.files.network.LocationStore
import dev.strata.files.network.TrustPrompter
import dev.strata.files.server.ServerManager
import dev.strata.files.storage.StorageRoots
import dev.strata.files.tasks.TaskManager
import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.FileSearch
import dev.strata.files.vfs.RecycleBin
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import dev.strata.files.server.keepTilesInStep
import dev.strata.files.root.LibsuShell
import dev.strata.files.root.RootAccess
import dev.strata.files.root.RootFileSystem

/** Hand-rolled dependency container; one per process. */
class AppContainer(private val context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val local = LocalFileSystem()
    val archives = ArchiveFileSystem()

    /** Mirrors the Settings switch; root paths fail with a short message while it is off. */
    @Volatile var rootEnabled = false
        private set
    val rootFs = RootFileSystem { if (rootEnabled) rootShell else null }
    private val rootShell = LibsuShell()

    /** Saved servers; changing one drops its pooled connections so new settings take effect. */
    val locations = LocationStore(context) { id -> remotes.forEach { it.disconnect(id) } }
    /** Host key / certificate questions from the network backends, answered by a dialog in [StrataRoot]. */
    val trustPrompter = TrustPrompter()
    val remotes: List<RemoteFileSystem> = listOf(
        SmbFileSystem(locations, trustPrompter),
        FtpFileSystem(locations, trustPrompter),
        SftpFileSystem(locations, trustPrompter),
        WebDavFileSystem(locations, trustPrompter),
        dev.strata.files.net.s3.S3FileSystem(locations, trustPrompter, java.io.File(context.cacheDir, "s3-upload")),
    )
    val cloud = dev.strata.files.cloud.CloudAccounts(context)
    val cloudFs = dev.strata.files.net.cloud.CloudFileSystem({ id -> cloud.api(id) }, java.io.File(context.cacheDir, "cloud-upload"))
    private val baseProviders = listOf(local, archives, rootFs, cloudFs) + remotes
    /** Vaults live in folders on any other backend; a vault can't hold another vault. */
    val vaultFs = dev.strata.files.vault.VaultFileSystem(Vfs(baseProviders))
    val vfs = Vfs(baseProviders + vaultFs)
    val operations = FileOperations(vfs)
    val archiveOps = ArchiveOperations(vfs)
    val search = FileSearch(vfs)
    val settings = SettingsRepository(context)
    /** True while any of the app's screens is started (visible), so notifications can stay out of the way. */
    val appVisible = MutableStateFlow(false)

    init {
        appScope.launch { settings.settings.collect { rootEnabled = it.rootEnabled } }
    }
    val tasks = TaskManager(context, appScope)
    val lock = dev.strata.files.security.AppLock(context, appVisible, appScope)
    val labels = dev.strata.files.data.LabelStore(context, appScope)
    val vaults = dev.strata.files.vault.VaultManager(context, vfs, vaultFs, appScope, appVisible, lock.locked)
    val lan = LanDiscovery(context)
    val analysis = StorageAnalysis(vfs, tasks, appScope)
    val backups = dev.strata.files.backup.BackupStore(context)
    val gestures = dev.strata.files.gestures.GestureStore(context)
    /** Random per-install id that tells phones running Strata apart on Wi-Fi. */
    val identity = dev.strata.files.data.PhoneIdentity(context)
    val servers = ServerManager(context, appScope, identity)
    val downloads = dev.strata.files.downloads.DownloadManager(context, vfs, tasks, appScope)
    val streams = dev.strata.files.media.MediaStreams(vfs)
    val cast = dev.strata.files.cast.CastManager(context, vfs, appScope)
    val transfer = dev.strata.files.transfer.TransferManager(context, vfs, tasks, appScope, identity)
    val updater = dev.strata.files.update.AppUpdater(context, tasks, settings, appScope)

    init {
        // Tiles and widgets follow what happens in the app: servers started or stopped, space used, bookmarks.
        servers.keepTilesInStep(context, appScope)
        appScope.launch { tasks.finished.collect { dev.strata.files.widgets.StorageWidget.refresh(context) } }
        appScope.launch {
            settings.settings.map { it.bookmarks }.distinctUntilChanged().drop(1).collect { dev.strata.files.widgets.FoldersWidget.refresh(context) }
        }
    }

    fun remote(protocol: Protocol): RemoteFileSystem = remotes.first { it.protocol == protocol }

    /** Recycle bin on the volume holding [path], or null if the path is not on a known volume. */
    fun recycleBinFor(path: VfsPath): RecycleBin? {
        if (path.scheme != VfsPath.SCHEME_FILE) return null
        val root = StorageRoots.rootOf(context, path) ?: return null
        return RecycleBin(local, root.path.child(".strata").child("trash"))
    }

    fun allRecycleBins(): List<RecycleBin> =
        StorageRoots.list(context).map { RecycleBin(local, it.path.child(".strata").child("trash")) }
}

class StrataApplication : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Android's built-in "BC" provider lacks algorithms SFTP needs; swap in the full one.
        SftpFileSystem.installFullBouncyCastle()
        RootAccess.init()
        container = AppContainer(this)
        registerActivityLifecycleCallbacks(VisibilityTracker(container.appVisible))
        dev.strata.files.util.PathNames.refresh(this)
        dev.strata.files.util.PathNames.cloudName = { id -> container.cloud.label(id) }
        dev.strata.files.util.PathNames.locationName = { id -> container.locations.location(id)?.displayName }
        dev.strata.files.util.PathNames.vaultName = { id -> container.vaults.vault(id)?.name }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(VideoFrameDecoder.Factory())
                add(SvgDecoder.Factory())
                // AnimatedImageDecoder needs API 28; older devices use the GIF-only decoder.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) add(AnimatedImageDecoder.Factory()) else add(GifDecoder.Factory())
            }
            .build()
}

/** Counts started activities into [visible]. */
private class VisibilityTracker(private val visible: MutableStateFlow<Boolean>) : Application.ActivityLifecycleCallbacks {
    private var started = 0
    override fun onActivityStarted(activity: Activity) { started++; visible.value = true }
    override fun onActivityStopped(activity: Activity) { started = (started - 1).coerceAtLeast(0); visible.value = started > 0 }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

val Context.app: AppContainer get() = (applicationContext as StrataApplication).container
