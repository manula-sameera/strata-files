package dev.strata.files.backup

import android.content.Context
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class Repeat(val label: String) { HOURS_6("Every 6 hours"), HOURS_12("Every 12 hours"), DAILY("Daily"), WEEKLY("Weekly") }

/**
 * A folder backup. Paths are VFS URIs; a network target carries only the saved location's id, so credentials are
 * read from [dev.strata.files.network.LocationStore] when the job runs and never stored here or in WorkManager.
 */
data class BackupJob(
    val id: String,
    val name: String,
    val sources: List<VfsPath>,
    val target: VfsPath,
    val repeat: Repeat = Repeat.DAILY,
    val hour: Int = 2,
    val minute: Int = 0,
    /** ISO day for weekly jobs: 1 = Monday ... 7 = Sunday. */
    val dayOfWeek: Int = 7,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val enabled: Boolean = true,
    /** Copy (default), mirror or two-way; see [dev.strata.files.backup.BackupMode]. */
    val mode: BackupMode = BackupMode.COPY,
)

enum class RunStatus { OK, PARTIAL, FAILED, CANCELLED }

data class BackupRun(
    val jobId: String,
    val startedAt: Long,
    val finishedAt: Long,
    val status: RunStatus,
    val copied: Int,
    val unchanged: Int,
    val bytes: Long,
    val message: String?,
)

/** Jobs, run history (last [HISTORY] per job) and per-job copy state, as files in the app's private storage. */
class BackupStore(context: Context) {
    private val dir = File(context.filesDir, "backup").apply { mkdirs() }
    private val jobsFile = File(dir, "jobs.json")
    private val historyFile = File(dir, "history.json")
    private val lock = Any()
    private val running = HashMap<String, Mutex>()

    private val _jobs = MutableStateFlow(loadJobs())
    val jobs: StateFlow<List<BackupJob>> = _jobs.asStateFlow()
    private val _history = MutableStateFlow(loadHistory())
    val history: StateFlow<List<BackupRun>> = _history.asStateFlow()

    fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)

    fun job(id: String): BackupJob? = _jobs.value.firstOrNull { it.id == id }

    fun save(job: BackupJob) = synchronized(lock) {
        val list = _jobs.value
        _jobs.value = if (list.any { it.id == job.id }) list.map { if (it.id == job.id) job else it } else list + job
        jobsFile.writeText(JSONArray(_jobs.value.map { it.toJson() }).toString())
    }

    fun delete(id: String) = synchronized(lock) {
        _jobs.value = _jobs.value.filterNot { it.id == id }
        jobsFile.writeText(JSONArray(_jobs.value.map { it.toJson() }).toString())
        _history.value = _history.value.filterNot { it.jobId == id }
        historyFile.writeText(JSONArray(_history.value.map { it.toJson() }).toString())
        stateFile(id).delete()
    }

    fun record(run: BackupRun) = synchronized(lock) {
        val others = _history.value.filterNot { it.jobId == run.jobId }
        val mine = (listOf(run) + _history.value.filter { it.jobId == run.jobId }).take(HISTORY)
        _history.value = (mine + others).sortedByDescending { it.startedAt }
        historyFile.writeText(JSONArray(_history.value.map { it.toJson() }).toString())
    }

    fun lastRun(id: String): BackupRun? = _history.value.firstOrNull { it.jobId == id }

    /** One run per job at a time (a scheduled run and "Run now" can overlap). */
    fun lockFor(id: String): Mutex = synchronized(running) { running.getOrPut(id) { Mutex() } }

    fun loadState(id: String): MutableMap<String, FileState> =
        stateFile(id).takeIf { it.exists() }?.let { BackupState.decode(it.readText()) } ?: HashMap()

    fun saveState(id: String, state: Map<String, FileState>) {
        val f = stateFile(id)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(BackupState.encode(state))
        tmp.renameTo(f)
    }

    private fun stateFile(id: String) = File(dir, "state-$id.txt")

    private fun loadJobs(): List<BackupJob> = runCatching {
        if (!jobsFile.exists()) return emptyList()
        val a = JSONArray(jobsFile.readText())
        (0 until a.length()).mapNotNull { runCatching { a.getJSONObject(it).toJob() }.getOrNull() }
    }.getOrDefault(emptyList())

    private fun loadHistory(): List<BackupRun> = runCatching {
        if (!historyFile.exists()) return emptyList()
        val a = JSONArray(historyFile.readText())
        (0 until a.length()).mapNotNull { runCatching { a.getJSONObject(it).toRun() }.getOrNull() }
    }.getOrDefault(emptyList())

    private fun BackupJob.toJson() = JSONObject()
        .put("id", id).put("name", name)
        .put("sources", JSONArray(sources.map { it.toString() }))
        .put("target", target.toString())
        .put("repeat", repeat.name).put("hour", hour).put("minute", minute).put("day", dayOfWeek)
        .put("wifi", wifiOnly).put("charging", chargingOnly).put("enabled", enabled).put("mode", mode.name)

    private fun JSONObject.toJob(): BackupJob {
        val s = getJSONArray("sources")
        return BackupJob(
            id = getString("id"),
            name = getString("name"),
            sources = (0 until s.length()).map { VfsPath.parse(s.getString(it)) },
            target = VfsPath.parse(getString("target")),
            repeat = runCatching { Repeat.valueOf(getString("repeat")) }.getOrDefault(Repeat.DAILY),
            hour = optInt("hour", 2), minute = optInt("minute", 0), dayOfWeek = optInt("day", 7),
            wifiOnly = optBoolean("wifi", true), chargingOnly = optBoolean("charging", false), enabled = optBoolean("enabled", true),
            mode = runCatching { BackupMode.valueOf(optString("mode", "COPY")) }.getOrDefault(BackupMode.COPY),
        )
    }

    private fun BackupRun.toJson() = JSONObject()
        .put("job", jobId).put("start", startedAt).put("end", finishedAt).put("status", status.name)
        .put("copied", copied).put("unchanged", unchanged).put("bytes", bytes).put("message", message ?: JSONObject.NULL)

    private fun JSONObject.toRun() = BackupRun(
        jobId = getString("job"), startedAt = getLong("start"), finishedAt = getLong("end"),
        status = RunStatus.valueOf(getString("status")), copied = getInt("copied"), unchanged = getInt("unchanged"),
        bytes = getLong("bytes"), message = if (isNull("message")) null else getString("message"),
    )

    companion object {
        const val HISTORY = 20
    }
}
