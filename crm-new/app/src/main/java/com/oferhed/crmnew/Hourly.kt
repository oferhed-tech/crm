package com.oferhed.crmnew

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Once an hour, also when the app is closed and nothing arrives: what waits on the phone is sent, what waits for the
 * filter is judged, departments that did not answer are noticed, and the sheet is synced if an hour passed without it.
 */
object Hourly {
    const val HOUR = 3_600_000L
    private fun intent(c: Context) = Intent(c, HourlyAlarm::class.java)

    /** Sets the next run, unless one is already set (a phone restart clears it, so this is called whenever the app wakes). */
    fun arm(c: Context, again: Boolean = false) {
        try {
            val p = c.getSharedPreferences("crmnew_hourly", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val next = p.getLong("next", 0)
            val set = PendingIntent.getBroadcast(c, 58, intent(c), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE) != null
            if (!again && set && next in now..(now + HOUR)) return
            val am = c.getSystemService(AlarmManager::class.java) ?: return
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, now + HOUR,
                PendingIntent.getBroadcast(c, 58, intent(c), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            p.edit().putLong("next", now + HOUR).apply()
        } catch (_: Exception) {}
    }

    /** Each part stands alone: one that fails does not stop the next. */
    fun run(c: Context) {
        if (!Fs.signedIn(c)) return
        try { Fs.flush(c) } catch (_: Exception) {}
        try { Filter.process(c) } catch (_: Exception) {}
        try { Tasks.flush(c) } catch (_: Exception) {}
        try { DeptRemind.check(c) } catch (_: Exception) {}
        try { if (SheetSync.on(c) && System.currentTimeMillis() - SheetSync.okAt(c) > HOUR - 5 * 60_000L) SheetSync.sync(c) } catch (_: Exception) {}
    }
}

class HourlyAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext
        Hourly.arm(app, again = true)
        val r = goAsync()
        val work = Thread { try { Hourly.run(app) } catch (_: Exception) {} }
        work.start()
        // the phone must hear back within a minute, also when the sheet is slow
        Thread { try { work.join(50_000) } catch (_: Exception) {} finally { r.finish() } }.start()
    }
}
