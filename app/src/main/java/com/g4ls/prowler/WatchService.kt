package com.g4ls.prowler

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Alerts from this phone while it is on the same Wi-Fi as the sensor. Off unless turned on in Settings: Telegram works everywhere. */
class WatchService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Link.init(this)
        if (!Link.store.alerts || !Link.paired) { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(QUIET, t("Watching"), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(LOUD, t("Movement"), NotificationManager.IMPORTANCE_HIGH))
        try {
            startForeground(1, watching(t("Looking for the sensor")), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: RuntimeException) { // the system may refuse a start from the background
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) { running = true; scope.launch { watch(nm) } }
        return START_STICKY
    }

    private suspend fun watch(nm: NotificationManager) {
        var shown = ""
        var alerted = false
        while (true) {
            val s = Link.poll()
            // Awake only while the guard is on and the sensor is in reach
            if (s?.armed == true) hold() else release()
            val text = when {
                s == null -> t("Away from the sensor")
                s.snooze > 0 -> t("Alerts are quiet for now")
                s.armed -> t("Guard on")
                else -> t("Guard off")
            }
            if (text != shown) { shown = text; nm.notify(1, watching(text)) }
            if (s != null && s.motion && s.guarding && s.snooze == 0) {
                if (!alerted) { alerted = true; nm.notify(2, alert()) }
            } else if (s != null && !s.motion) alerted = false
            delay(if (s == null) 60_000 else if (s.armed) 2_000 else 15_000)
        }
    }

    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun watching(text: String): Notification = Notification.Builder(this, QUIET)
        .setSmallIcon(R.drawable.ic_stat).setContentTitle(getString(R.string.app_name)).setContentText(text)
        .setContentIntent(open()).setOngoing(true).setColor(RED).build()

    private fun alert(): Notification = Notification.Builder(this, LOUD)
        .setSmallIcon(R.drawable.ic_stat).setContentTitle(t("Movement detected")).setContentText(t("Tap to see it live"))
        .setContentIntent(open()).setAutoCancel(true).setColor(RED).setCategory(Notification.CATEGORY_ALARM)
        .setShowWhen(true).build()

    private fun hold() {
        if (wake?.isHeld == true) return
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "g4ls:prowler").apply { acquire(12 * 3600_000L) }
    }

    private fun release() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    override fun onDestroy() {
        scope.cancel()
        release()
        super.onDestroy()
    }

    companion object {
        private const val QUIET = "watch"
        private const val LOUD = "motion"
        const val RED = 0xFFFF3347.toInt()

        fun follow(c: Context) {
            val i = Intent(c, WatchService::class.java)
            if (Link.store.alerts && Link.paired) try { c.startForegroundService(i) } catch (_: IllegalStateException) {} // refused from the background
            else c.stopService(i)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Link.init(context)
        WatchService.follow(context)
    }
}
