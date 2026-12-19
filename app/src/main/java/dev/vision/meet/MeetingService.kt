package dev.vision.meet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MeetingService : Service() {
    companion object {
        private const val CHANNEL = "active-meeting"
        private const val NOTIFICATION = 100
        private const val STOP = "dev.vision.meet.STOP"

        fun begin(context: Context, id: String) {
            context.startForegroundService(Intent(context, MeetingService::class.java).putExtra("id", id))
        }

        private fun stopIntent(context: Context, id: String) =
            Intent(context, MeetingService::class.java).setAction(STOP).putExtra("id", id)

        fun end(context: Context, id: String) {
            context.startService(stopIntent(context, id))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controller get() = (application as MinutesApplication).controller
    private val stop = CompletableDeferred<Unit>()
    private var running: Job? = null
    private var activeId: String? = null
    private val notifications get() = getSystemService(NotificationManager::class.java)!!

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Active meeting", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun notification(id: String, recording: Boolean): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_status)
            .setContentTitle(if (recording) "Recording on this phone" else "Preparing notes on this phone")
            .setContentText("Tap to return to Minutes")
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (recording) {
            val action = PendingIntent.getService(this, 1, stopIntent(this, id), flags)
            builder.addAction(R.drawable.ic_status, "Stop recording", action)
        }
        return builder.build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra("id")
        if (intent?.action == STOP) {
            if (activeId != null && id == activeId) stop.complete(Unit)
            if (activeId == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (running != null) return START_NOT_STICKY
        val session = controller.state.value.current?.meeting
        if (id == null || session == null || session.id != id || session.stage != Stage.RECORDING) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION, notification(id, true),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (_: Exception) {
            controller.startFailed()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        activeId = id
        running = scope.launch(start = CoroutineStart.DEFAULT) {
            val guard = getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Minutes:meeting")
            try {
                guard?.acquire(35 * 60_000L)
                MeetingRun(applicationContext, controller).process(session, stop = stop) {
                    runCatching { notifications.notify(NOTIFICATION, notification(id, false)) }
                }
            } finally {
                if (guard?.isHeld == true) guard.release()
                activeId = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stop.complete(Unit)
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
