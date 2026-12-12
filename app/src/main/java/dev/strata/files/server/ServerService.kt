package dev.strata.files.server

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.strata.files.MainActivity
import dev.strata.files.R
import dev.strata.files.app
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Foreground service that lives exactly as long as a server runs: it shows the ongoing notification
 * (with Stop) and holds a Wi-Fi lock so transfers don't stall when the screen is off.
 */
class ServerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.servers_channel), NotificationManager.IMPORTANCE_LOW),
        )
        // A phone asking for the FTP login must be seen even with the app in the background: a heads-up alert.
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(PAIRING_CHANNEL, getString(R.string.pairing_channel), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            app.servers.stopAll()
        }
        if (intent?.action == ACTION_DENY_PAIRING) app.servers.pairing.answer(false)
        val running = app.servers.running.value.values.toList()
        startInForeground(buildNotification(running))
        if (running.isEmpty()) {
            finish()
            return START_NOT_STICKY
        }
        acquireWifiLock()
        if (!started) {
            started = true
            scope.launch {
                app.servers.running.collectLatest { map ->
                    if (map.isEmpty()) {
                        finish()
                    } else {
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(map.values.toList()))
                    }
                }
            }
            scope.launch {
                // While the app is on screen its Allow dialog asks; the notification is only for the background.
                combine(app.servers.pairing.request, app.appVisible) { r, visible -> r.takeUnless { visible } }.collect { r ->
                    val nm = getSystemService(NotificationManager::class.java)
                    if (r == null) nm.cancel(PAIRING_NOTIFICATION_ID) else nm.notify(PAIRING_NOTIFICATION_ID, pairingNotification(r.peerName))
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startInForeground(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
    }

    @SuppressLint("WakelockTimeout") // released when the last server stops
    private fun acquireWifiLock() {
        if (wifiLock != null) return
        val wm = applicationContext.getSystemService(WifiManager::class.java) ?: return
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm.createWifiLock(mode, "strata-server").apply { setReferenceCounted(false); acquire() }
    }

    private fun buildNotification(running: List<RunningServer>): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, ServerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = when (running.size) {
            0 -> getString(R.string.servers_stopping)
            1 -> "${running[0].kind.label} is running"
            else -> "FTP server and share link are running"
        }
        // The password and token are not shown in the notification (lock screen); only the address.
        val text = running.joinToString(" · ") { if (it.kind == ServerKind.FTP) it.address else "Share link on ${it.networkLabel}" }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_task)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop), stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /** "Allow X to connect?": tapping opens the app, where the root screen shows the code to compare. */
    private fun pairingNotification(peerName: String): Notification {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val deny = PendingIntent.getService(this, 3, Intent(this, ServerService::class.java).setAction(ACTION_DENY_PAIRING), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, PAIRING_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_task)
            .setContentTitle(getString(R.string.pairing_notification_title, peerName))
            .setContentText(getString(R.string.pairing_notification_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.pairing_deny), deny)
            .build()
    }

    override fun onDestroy() {
        getSystemService(NotificationManager::class.java).cancel(PAIRING_NOTIFICATION_ID)
        wifiLock?.release()
        wifiLock = null
        scope.cancel()
        // If the system removes the service, the servers must not keep running unseen.
        app.servers.stopAll()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "servers"
        private const val NOTIFICATION_ID = 1002
        private const val ACTION_STOP = "dev.strata.files.STOP_SERVERS"
        private const val ACTION_DENY_PAIRING = "dev.strata.files.DENY_PAIRING"
        private const val PAIRING_CHANNEL = "pairing"
        private const val PAIRING_NOTIFICATION_ID = 1003
    }
}
