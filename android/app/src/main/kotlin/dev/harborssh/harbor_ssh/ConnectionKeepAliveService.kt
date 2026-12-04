package dev.harborssh.harbor_ssh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Foreground service that keeps the process running while SSH sessions are
 * open. Without it Android freezes the app shortly after it leaves the screen;
 * keepalives stop and servers drop the sessions. The service holds no
 * connection state itself: Dart owns the sessions and drives [update].
 */
class ConnectionKeepAliveService : Service() {
    companion object {
        private const val CHANNEL_ID = "ssh_connections"
        private const val NOTIFICATION_ID = 4901
        private const val ACTION_DISCONNECT = "dev.harborssh.keepalive.DISCONNECT"
        private const val EXTRA_COUNT = "count"

        @Volatile private var running: ConnectionKeepAliveService? = null

        /** Set by the activity while its Flutter engine can receive calls. */
        var onDisconnectAll: (() -> Unit)? = null

        /** Shows or updates the notification, or stops the service for zero. */
        fun update(context: Context, count: Int) {
            if (count <= 0) {
                context.stopService(Intent(context, ConnectionKeepAliveService::class.java))
                return
            }
            // A running service is updated in place: starting it again from the
            // background is not allowed on Android 12 and later.
            running?.let {
                it.startInForeground(count)
                return
            }
            ContextCompat.startForegroundService(
                context,
                Intent(context, ConnectionKeepAliveService::class.java)
                    .putExtra(EXTRA_COUNT, count),
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            onDisconnectAll?.invoke() ?: stopSelf()
        } else {
            startInForeground(intent?.getIntExtra(EXTRA_COUNT, 1) ?: 1)
        }
        // The sessions live in the Flutter engine; a restarted service would
        // keep nothing alive.
        return START_NOT_STICKY
    }

    /** Removing the task destroys the Flutter engine and its sessions. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    private fun startInForeground(count: Int) {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(count),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            },
        )
    }

    private fun notification(count: Int): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "SSH 连接", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "后台保持 SSH 连接和端口转发" },
            )
        }
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            immutable,
        )
        val disconnect = PendingIntent.getService(
            this,
            1,
            Intent(this, ConnectionKeepAliveService::class.java).setAction(ACTION_DISCONNECT),
            immutable,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_connection)
            .setContentTitle("Harbor SSH")
            .setContentText("$count 个 SSH 连接保持中")
            .setContentIntent(open)
            .addAction(0, "全部断开", disconnect)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
