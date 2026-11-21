package app.aaps.wear.sleep

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import app.aaps.wear.comm.DataLayerListenerServiceWear

/**
 * Wakes the watch periodically to re-send the sleep state. Uses an idle-capable alarm because
 * in-process timers don't advance while the watch is asleep, which delayed keep-alives by hours.
 */
open class KeepAliveAlarm(private val ctx: Context) {

    open fun schedule(delayMillis: Long) {
        ctx.getSystemService(AlarmManager::class.java)
            ?.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMillis, pendingIntent())
    }

    open fun cancel() {
        ctx.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent())
    }

    private fun pendingIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, Receiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    class Receiver : BroadcastReceiver() {

        override fun onReceive(context: Context, intent: Intent) {
            // Keep the CPU awake long enough for the service to send the message to the phone
            context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AAPS:SleepKeepAlive")
                ?.acquire(WAKE_LOCK_MILLIS)
            try {
                context.startService(Intent(context, DataLayerListenerServiceWear::class.java).setAction(DataLayerListenerServiceWear.INTENT_SLEEP_KEEP_ALIVE))
            } catch (_: IllegalStateException) {
                // Service not allowed to start in background (not running); keep-alives resume when it restarts
            }
        }
    }

    companion object {

        private const val WAKE_LOCK_MILLIS = 30_000L
    }
}
