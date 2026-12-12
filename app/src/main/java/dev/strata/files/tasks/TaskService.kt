package dev.strata.files.tasks

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.strata.files.MainActivity
import dev.strata.files.R
import dev.strata.files.app
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Foreground service that exists only while [TaskManager] has running tasks. */
class TaskService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.tasks_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            app.tasks.cancel(intent.getLongExtra(EXTRA_ID, -1))
            return START_NOT_STICKY
        }
        // Must call startForeground promptly after startForegroundService.
        startInForeground(buildNotification(app.tasks.tasks.value.filter { it.active }))
        if (!started) {
            started = true
            scope.launch {
                // StateFlow hands a slow collector only the latest list; the pause after each post keeps us under
                // Android's ~5 notification updates a second (above that it drops them and the bar freezes).
                app.tasks.tasks.collect { list ->
                    val running = list.filter { it.active }
                    if (running.isEmpty()) {
                        ServiceCompat.stopForeground(this@TaskService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(running))
                        delay(NOTIFY_INTERVAL_MS)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startInForeground(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
    }

    private fun buildNotification(running: List<TaskInfo>): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SHOW_TASKS, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_task)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val first = running.firstOrNull()
        if (first == null) {
            b.setContentTitle(getString(R.string.tasks_preparing))
        } else {
            val p = first.progress
            b.setContentTitle(if (running.size > 1) "${first.title} (+${running.size - 1})" else first.title)
            b.setContentText(
                if (p.bytesTotal > 0) {
                    "${Formatter.formatShortFileSize(this, p.bytesDone)} / ${Formatter.formatShortFileSize(this, p.bytesTotal)}"
                } else {
                    p.currentName
                },
            )
            b.setProgress(1000, (p.fraction * 1000).toInt(), p.bytesTotal == 0L && p.filesTotal == 0)
            val cancel = PendingIntent.getService(
                this, first.id.toInt(),
                Intent(this, TaskService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, first.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, getString(R.string.cancel), cancel)
        }
        return b.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "tasks"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_CANCEL = "dev.strata.files.CANCEL_TASK"
        private const val EXTRA_ID = "id"
    }
}

private const val NOTIFY_INTERVAL_MS = 400L
