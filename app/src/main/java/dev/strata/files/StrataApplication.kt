package dev.strata.files

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import android.os.Build
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.svg.SvgDecoder
import coil3.video.VideoFrameDecoder
import dev.strata.files.archive.ArchiveFileSystem
import dev.strata.files.archive.ArchiveOperations
import dev.strata.files.data.SettingsRepository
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

/** Hand-rolled dependency container; one per process. */
class AppContainer(private val context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val local = LocalFileSystem()
    val archives = ArchiveFileSystem()
    val vfs = Vfs(listOf(local, archives))
    val operations = FileOperations(vfs)
    val archiveOps = ArchiveOperations(vfs)
    val search = FileSearch(vfs)
    val settings = SettingsRepository(context)
    val tasks = TaskManager(context, appScope)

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
        container = AppContainer(this)
        dev.strata.files.util.PathNames.refresh(this)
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

val Context.app: AppContainer get() = (applicationContext as StrataApplication).container
