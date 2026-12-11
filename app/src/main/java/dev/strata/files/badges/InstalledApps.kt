package dev.strata.files.badges

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Installed-app index and icon cache for folder badges. Reuses the package visibility the app manager
 * already has (QUERY_ALL_PACKAGES plus the manifest `<queries>` fallback); no extra permission.
 *
 * The index is built on the IO dispatcher and kept until [invalidate] is called. There is no
 * lifecycle-process dependency, so the app must call [invalidate] when it returns to the foreground.
 */
object InstalledApps {
    private const val ICON_DP = 40
    private const val ICON_CACHE = 48

    @Volatile private var cached: AppIndex? = null
    private val buildLock = Mutex()
    private val icons = LruCache<String, ImageBitmap>(ICON_CACHE)

    /** Drops the index and icons so the next [index] call rescans (call on resume). */
    fun invalidate() {
        cached = null
        icons.evictAll()
    }

    /** Builds the index on IO on first use; later calls return the cached one. */
    suspend fun index(context: Context): AppIndex {
        cached?.let { return it }
        return buildLock.withLock {
            cached ?: withContext(Dispatchers.IO) { build(context.applicationContext) }.also { cached = it }
        }
    }

    private fun build(context: Context): AppIndex {
        val pm = context.packageManager
        val infos: List<ApplicationInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0)
        }
        val system = infos.filter {
            it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.mapTo(HashSet()) { it.packageName }
        return AppIndex(infos.associate { it.packageName to it.loadLabel(pm).toString() }, system)
    }

    /** The app icon at 40 dp, or null if the package is gone. */
    suspend fun icon(context: Context, pkg: String): ImageBitmap? {
        icons.get(pkg)?.let { return it }
        return withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val px = (ICON_DP * app.resources.displayMetrics.density).toInt().coerceAtLeast(1)
            runCatching { app.packageManager.getApplicationIcon(pkg).toBitmap(px, px).asImageBitmap() }
                .getOrNull()
                ?.also { icons.put(pkg, it) }
        }
    }
}
