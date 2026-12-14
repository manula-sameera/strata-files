package dev.strata.files.backup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.strata.files.R
import dev.strata.files.app
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import dev.strata.files.vfs.bestEffort

/**
 * Runs one [BackupJob]. Its input is only the job id: sources, target and credentials are looked up when it runs.
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val c = applicationContext.app
        val id = inputData.getString(KEY_JOB) ?: return Result.failure()
        val job = c.backups.job(id) ?: return Result.failure()
        if (!job.enabled && !inputData.getBoolean(KEY_MANUAL, false)) return Result.success()
        bestEffort { setForeground(foregroundInfo(job, null)) }

        return c.backups.lockFor(id).withLock {
            val started = System.currentTimeMillis()
            val state = c.backups.loadState(id)
            var last = 0L
            try {
                val r = BackupEngine(c.vfs).run(job.sources, job.target, state, job.mode) { p ->
                    val now = System.nanoTime()
                    if (now - last > 1_000_000_000L) {
                        last = now
                        bestEffort { setForegroundAsync(foregroundInfo(job, p.fraction.takeIf { p.bytesTotal > 0 })) }
                    }
                }
                c.backups.saveState(id, state)
                val status = when {
                    r.failures.isEmpty() -> RunStatus.OK
                    r.copied > 0 || r.unchanged > 0 -> RunStatus.PARTIAL
                    else -> RunStatus.FAILED
                }
                val msg = r.failures.firstOrNull()?.let { (k, e) -> "${r.failures.size} failed, e.g. ${k.substringAfterLast('/')}: $e" }
                    ?: listOfNotNull(
                        r.deleted.takeIf { it > 0 }?.let { "$it removed from the target" },
                        r.copiedBack.takeIf { it > 0 }?.let { "$it copied back" },
                    ).joinToString(" · ").ifEmpty { null }
                c.backups.record(BackupRun(id, started, System.currentTimeMillis(), status, r.copied, r.unchanged, r.bytesCopied, msg))
                if (status != RunStatus.OK) notifyFailure(job, msg)
                Result.success()
            } catch (e: CancellationException) {
                c.backups.saveState(id, state)
                c.backups.record(BackupRun(id, started, System.currentTimeMillis(), RunStatus.CANCELLED, 0, 0, 0, "Stopped (constraints no longer met or cancelled)"))
                throw e
            } catch (e: Exception) {
                c.backups.saveState(id, state)
                val msg = e.message ?: e.javaClass.simpleName
                c.backups.record(BackupRun(id, started, System.currentTimeMillis(), RunStatus.FAILED, 0, 0, 0, msg))
                notifyFailure(job, msg)
                // Network errors are often temporary; scheduled runs simply try again next time.
                Result.failure()
            }
        }
    }

    private fun channel(): String {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Auto backup", NotificationManager.IMPORTANCE_LOW))
        return CHANNEL
    }

    private fun foregroundInfo(job: BackupJob, fraction: Float?): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, channel())
            .setSmallIcon(R.drawable.ic_stat_task)
            .setContentTitle("Backing up ${job.name}")
            .setContentText("To ${PathNames.name(job.target)}")
            .setOngoing(true)
            .setProgress(100, ((fraction ?: 0f) * 100).toInt(), fraction == null)
            .build()
        val id = NOTIFICATION_BASE + (job.id.hashCode() and 0xFFFF)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(id, n)
    }

    private fun notifyFailure(job: BackupJob, msg: String?) {
        val n = NotificationCompat.Builder(applicationContext, channel())
            .setSmallIcon(R.drawable.ic_stat_task)
            .setContentTitle("Backup “${job.name}” had problems")
            .setContentText(msg ?: "See the backup log")
            .setAutoCancel(true)
            .build()
        bestEffort { applicationContext.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_BASE - 1 - (job.id.hashCode() and 0xFFFF), n) }
    }

    companion object {
        const val KEY_JOB = "job"
        const val KEY_MANUAL = "manual"
        private const val CHANNEL = "backup"
        private const val NOTIFICATION_BASE = 0x40000
    }
}

/** Puts jobs on WorkManager: a unique periodic request per enabled job, and one-off "Run now" requests. */
object BackupScheduler {
    private fun periodicName(id: String) = "backup-$id"
    private fun nowName(id: String) = "backup-now-$id"

    private fun constraints(job: BackupJob): Constraints {
        val remote = PathNames.isRemote(job.target) || job.sources.any { PathNames.isRemote(it) }
        return Constraints.Builder()
            .setRequiredNetworkType(
                when {
                    job.wifiOnly && remote -> NetworkType.UNMETERED
                    remote -> NetworkType.CONNECTED
                    else -> NetworkType.NOT_REQUIRED
                },
            )
            .setRequiresCharging(job.chargingOnly)
            .setRequiresBatteryNotLow(true)
            .build()
    }

    fun schedule(context: Context, job: BackupJob) {
        val wm = WorkManager.getInstance(context)
        if (!job.enabled) {
            wm.cancelUniqueWork(periodicName(job.id))
            return
        }
        val now = System.currentTimeMillis()
        val (period, delay) = when (job.repeat) {
            Repeat.HOURS_6 -> 6L to 0L
            Repeat.HOURS_12 -> 12L to 0L
            Repeat.DAILY -> 24L to BackupSchedule.delayUntil(now, job.hour, job.minute)
            Repeat.WEEKLY -> 24L * 7 to BackupSchedule.delayUntil(now, job.hour, job.minute, dayOfWeek = job.dayOfWeek)
        }
        val req = PeriodicWorkRequestBuilder<BackupWorker>(period, TimeUnit.HOURS)
            .setConstraints(constraints(job))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(BackupWorker.KEY_JOB to job.id))
            .addTag(TAG)
            .addTag(jobTag(job.id))
            .build()
        wm.enqueueUniquePeriodicWork(periodicName(job.id), ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** Runs now, waiting only for a network when the job needs one. */
    fun runNow(context: Context, job: BackupJob) {
        val remote = PathNames.isRemote(job.target) || job.sources.any { PathNames.isRemote(it) }
        val req = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (remote) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED).build())
            .setInputData(workDataOf(BackupWorker.KEY_JOB to job.id, BackupWorker.KEY_MANUAL to true))
            .addTag(TAG)
            .addTag(jobTag(job.id))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(nowName(job.id), ExistingWorkPolicy.KEEP, req)
    }

    fun cancel(context: Context, id: String) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(periodicName(id))
        wm.cancelUniqueWork(nowName(id))
    }

    /** Tag on every request for [id], so the screen can tell which jobs are running. */
    fun jobTag(id: String) = "backup-job:$id"

    const val TAG = "backup"

    fun describe(job: BackupJob): List<String> = buildList {
        add(
            when (job.repeat) {
                Repeat.DAILY -> "Daily %02d:%02d".format(job.hour, job.minute)
                Repeat.WEEKLY -> "Weekly · ${listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")[(job.dayOfWeek - 1).coerceIn(0, 6)]} %02d:%02d".format(job.hour, job.minute)
                else -> job.repeat.label
            },
        )
        add(if (job.wifiOnly) "Wi-Fi only" else "Any network")
        if (job.chargingOnly) add("While charging")
        add("New and changed files")
    }

    fun sourceLabel(sources: List<VfsPath>): String = when (sources.size) {
        0 -> "No folders"
        1 -> PathNames.name(sources[0])
        else -> "${PathNames.name(sources[0])} +${sources.size - 1}"
    }
}
