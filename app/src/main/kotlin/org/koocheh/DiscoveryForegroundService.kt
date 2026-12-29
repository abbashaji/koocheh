package org.koocheh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.koocheh.model.ScanMode

/**
 * Owns background scanning. The notification text is generic on purpose:
 * no counts, no names, no identifiers.
 */
class DiscoveryForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startPending = false
        // Refused if a permission was revoked in the meantime.
        val foreground = runCatching { startInForeground() }.isSuccess
        // A lock or wipe can arrive between start() and this call.
        if (!foreground || !wanted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val requested = intent?.getStringExtra(EXTRA_MODE)
        val mode = ScanMode.entries.firstOrNull { it.name == requested }
        if (mode != null) {
            // Bluetooth may be off or unavailable; neither may crash the app.
            runCatching {
                ServiceLocator.discoveryService.start(mode)
                ServiceLocator.startAdvertising()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopScanning()
        super.onDestroy()
    }

    private fun stopScanning() {
        ServiceLocator.stopAdvertising()
        runCatching { ServiceLocator.discoveryService.stop() }
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_placeholder)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "background"
        private const val NOTIFICATION_ID = 1
        private const val EXTRA_MODE = "mode"

        @Volatile
        private var wanted = false

        @Volatile
        private var startPending = false

        fun start(context: Context, mode: ScanMode) {
            val intent = Intent(context, DiscoveryForegroundService::class.java)
                .putExtra(EXTRA_MODE, mode.name)
            wanted = true
            startPending = true
            // The system refuses this if the app has left the foreground.
            runCatching { context.startForegroundService(intent) }
                .onFailure { startPending = false }
        }

        fun stop(context: Context) {
            wanted = false
            // Stopping before startForeground() ran would crash; onStartCommand stops itself then.
            if (!startPending) {
                context.stopService(Intent(context, DiscoveryForegroundService::class.java))
            }
        }
    }
}
