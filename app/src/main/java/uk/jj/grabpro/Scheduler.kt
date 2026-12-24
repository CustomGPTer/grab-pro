package uk.jj.grabpro

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import java.util.Calendar

/**
 * Wakes Grab Pro when waiting downloads are due: one alarm for whichever comes first, a download set to start
 * at a time, or the start of the "only download between" window. It re-arms itself for the next.
 */
object Scheduler {

    private fun intent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 7, Intent(ctx, AlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** When the next time window opens, or null if the window rule is off or open now. */
    fun nextWindowStart(now: Calendar = Calendar.getInstance()): Long? {
        if (!Prefs.windowOn.value) return null
        val start = Prefs.windowStart.value
        if (Net.inWindow(start, Prefs.windowEnd.value, now.get(Calendar.HOUR_OF_DAY))) return null
        val c = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, start); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 5); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now.timeInMillis) add(Calendar.DAY_OF_YEAR, 1)
        }
        return c.timeInMillis
    }

    /**
     * Sets (or clears) the alarm to match the queue. Call whenever scheduled tasks are added, started or removed.
     * [missed] = also wake up for a download whose set time has already gone by.
     */
    fun arm(ctx: Context, missed: Boolean = false) {
        val alarms = ctx.getSystemService(AlarmManager::class.java) ?: return
        val waiting = DownloadStore.tasks.value.any { it.status == Status.QUEUED }
        val now = System.currentTimeMillis()
        val overdue = missed && DownloadStore.tasks.value.any { it.status == Status.QUEUED && it.startAt in 1..now }
        val at = listOfNotNull(DownloadStore.nextScheduled(), if (waiting) nextWindowStart() else null, if (overdue) now + 60_000 else null).minOrNull()
        try {
            if (at == null) { alarms.cancel(intent(ctx)); return }
            if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms())
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(ctx))
            else
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(ctx))     // may run a few minutes late
        } catch (e: Exception) {
            Log.w(App.TAG, "could not set start-time alarm: ${e.message}")
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        // Whatever is now due starts, and the alarm is armed again for anything still to come.
        Downloads.kick(context)
    }
}

/**
 * Android forgets every alarm when the phone restarts, and may when an app is updated. Sets
 * Grab Pro's again, so a download set to start later still does. One whose time passed while the phone was off
 * starts a minute later.
 */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        Scheduler.arm(context, missed = true)
    }
}
