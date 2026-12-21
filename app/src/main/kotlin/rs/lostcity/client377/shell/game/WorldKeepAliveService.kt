package rs.lostcity.client377.shell.game

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Foreground service that keeps the process at service importance while a
 * world session is live (v1.1.4, docs/android-bugs.md #44).
 *
 * Android 12+ freezes cached processes and Doze restricts their network, so
 * a backgrounded game socket dies within seconds and the engine kicks the
 * session after its read timeout. An ongoing notification makes the app
 * non-cached and network-exempt: the world loop keeps reading packets while
 * the UI is hidden, and the server never sees a stall.
 *
 * The service owns no game state — [GameEngine] starts/stops it with the
 * world session and only while the "Stay connected in background" setting is
 * on. Tapping the notification reopens the game.
 */
class WorldKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promote()
        // Not sticky: if the system ever re-creates us without a session to
        // back, the engine has no way to notice — start fresh on next login.
        return START_NOT_STICKY
    }

    private fun promote() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "World session", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while connected to a Lost City world"
                setShowBadge(false)
            },
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val note = Notification.Builder(this, CHANNEL)
            .setSmallIcon(rs.lostcity.client377.shell.R.drawable.ic_lc_connected)
            .setContentTitle("Lost City 377")
            .setContentText("Keeping the world connection alive")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, note)
        }
    }

    companion object {
        private const val CHANNEL = "world_session"
        private const val NOTIF_ID = 377
    }
}
