package dev.strata.files.downloads

import android.content.Context
import dev.strata.files.net.download.DownloadState
import dev.strata.files.net.download.Downloader
import dev.strata.files.tasks.TaskKind
import dev.strata.files.tasks.TaskManager
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import dev.strata.files.vfs.bestEffort

enum class DownloadStatus { QUEUED, RUNNING, PAUSED, DONE, FAILED }

data class DownloadItem(
    val id: String,
    val url: String,
    val dir: VfsPath,
    val name: String,
    val status: DownloadStatus,
    val bytesDone: Long = 0,
    val bytesTotal: Long = -1,
    val bytesPerSecond: Long = 0,
    val error: String? = null,
    /** Partial file while unfinished, final file when done. */
    val file: VfsPath? = null,
    val validator: String? = null,
    val taskId: Long? = null,
)

/**
 * Download list with pause/resume. Each running download is a [TaskManager] task (notification, cancel);
 * the list itself is saved to a small JSON file so it survives restarts. Running items become PAUSED on restart.
 */
class DownloadManager(context: Context, private val vfs: Vfs, private val tasks: TaskManager, private val scope: CoroutineScope) {
    private val file = File(context.filesDir, "downloads.json")
    private val downloader = Downloader(vfs)
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    fun add(url: String, dir: VfsPath) {
        Downloader.requireHttp(url.trim())
        val id = UUID.randomUUID().toString()
        val fallback = Downloader.nameFromUrl(url.trim())
        _items.update { listOf(DownloadItem(id, url.trim(), dir, fallback, DownloadStatus.QUEUED)) + it }
        save()
        scope.launch(Dispatchers.IO) {
            val name = downloader.suggestName(url.trim())
            update(id) { it.copy(name = name) }
            start(id)
        }
    }

    fun pause(id: String) {
        get(id)?.taskId?.let { tasks.cancel(it) }
    }

    fun resume(id: String) = start(id)

    /** Removes the entry; an unfinished partial file is deleted, a finished file is kept. */
    fun remove(id: String) {
        val item = get(id) ?: return
        item.taskId?.let { tasks.cancel(it) }
        if (item.status != DownloadStatus.DONE) item.file?.let { p -> bestEffort { vfs.provider(p).delete(p, recursive = false) } }
        _items.update { list -> list.filterNot { it.id == id } }
        save()
    }

    fun clearFinished() {
        _items.update { list -> list.filterNot { it.status == DownloadStatus.DONE } }
        save()
    }

    private fun start(id: String) {
        val item = get(id) ?: return
        if (item.status == DownloadStatus.RUNNING || item.status == DownloadStatus.DONE) return
        update(id) { it.copy(status = DownloadStatus.RUNNING, error = null) }
        val taskId = tasks.start(TaskKind.OTHER, "Downloading ${item.name}") { ctx ->
            val current = get(id)!!
            val previous = current.file?.let { DownloadState(it, current.bytesDone, current.bytesTotal, current.validator, complete = false) }
            var lastTick = System.currentTimeMillis()
            var lastBytes = current.bytesDone
            try {
                val result = downloader.download(current.url, current.dir, current.name, previous) { done, total ->
                    ctx.progress(OperationProgress(current.name, 0, 1, done, total.coerceAtLeast(0)))
                    val now = System.currentTimeMillis()
                    if (now - lastTick >= 500) {
                        val rate = (done - lastBytes) * 1000 / (now - lastTick)
                        lastTick = now
                        lastBytes = done
                        // The partial file's path is known once bytes flow: keep it so pause can resume.
                        val part = current.dir.child(Downloader.sanitize(current.name) + Downloader.PART)
                        update(id) { it.copy(bytesDone = done, bytesTotal = total, bytesPerSecond = rate, file = it.file ?: part) }
                    }
                }
                update(id) {
                    it.copy(status = DownloadStatus.DONE, bytesDone = result.bytesDone, bytesTotal = result.bytesTotal, file = result.file,
                        validator = result.validator, bytesPerSecond = 0, taskId = null, name = result.file.name)
                }
                OperationResult(1, 0, emptyList())
            } catch (e: CancellationException) {
                val partFile = current.dir.child(Downloader.sanitize(current.name) + Downloader.PART)
                val have = runCatching { vfs.provider(partFile).stat(partFile)?.size }.getOrNull() ?: 0L
                update(id) { it.copy(status = DownloadStatus.PAUSED, bytesDone = have, file = partFile, bytesPerSecond = 0, taskId = null) }
                throw e
            } catch (e: Exception) {
                update(id) { it.copy(status = DownloadStatus.FAILED, error = e.message ?: "Download failed", bytesPerSecond = 0, taskId = null) }
                OperationResult(0, 0, listOf(current.dir.child(current.name) to (e.message ?: "failed")))
            } finally {
                save()
            }
        }
        update(id) { it.copy(taskId = taskId) }
    }

    private fun get(id: String) = _items.value.firstOrNull { it.id == id }

    private fun update(id: String, f: (DownloadItem) -> DownloadItem) = _items.update { list -> list.map { if (it.id == id) f(it) else it } }

    @Synchronized
    private fun save() {
        val arr = JSONArray()
        _items.value.forEach { d ->
            arr.put(
                JSONObject()
                    .put("id", d.id).put("url", d.url).put("dir", d.dir.toString()).put("name", d.name)
                    .put("status", d.status.name).put("done", d.bytesDone).put("total", d.bytesTotal)
                    .put("error", d.error).put("file", d.file?.toString()).put("validator", d.validator),
            )
        }
        bestEffort { file.writeText(arr.toString()) }
    }

    private fun load(): List<DownloadItem> = runCatching {
        val arr = JSONArray(file.readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            val status = DownloadStatus.valueOf(o.getString("status")).let {
                if (it == DownloadStatus.RUNNING || it == DownloadStatus.QUEUED) DownloadStatus.PAUSED else it
            }
            DownloadItem(
                id = o.getString("id"), url = o.getString("url"), dir = VfsPath.parse(o.getString("dir")),
                name = o.getString("name"), status = status, bytesDone = o.optLong("done"), bytesTotal = o.optLong("total", -1),
                error = o.optString("error").takeIf { it.isNotEmpty() && it != "null" },
                file = o.optString("file").takeIf { it.isNotEmpty() && it != "null" }?.let(VfsPath::parse),
                validator = o.optString("validator").takeIf { it.isNotEmpty() && it != "null" },
            )
        }
    }.getOrDefault(emptyList())
}
