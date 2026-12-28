package com.oferhed.crmnew

import android.content.Context
import android.os.PowerManager
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A clock inside the app. Android may be late with an alarm, so while one of the app's services runs (notifications, or reading
 * the screen) short waits are counted here and end on time. The alarms stay as a backup for when the app is closed.
 */
object Clock {
    /** Set by the services, which keep the app alive. */
    @Volatile var listener = false
    @Volatile var reader = false
    private val timer by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "clock").apply { isDaemon = true } } }

    /** Runs [work] off the main thread at that time, when it is at most three minutes away. */
    fun at(c: Context, time: Long, work: (Context) -> Unit) {
        val left = (time - System.currentTimeMillis()).coerceAtLeast(0)
        if (!(listener || reader) || left > 3 * 60_000L) return
        val app = c.applicationContext
        val lock = try { app.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hamoked:clock")?.apply { acquire(left + 60_000L) } } catch (_: Exception) { null }
        fun free() { try { if (lock?.isHeld == true) lock.release() } catch (_: Exception) {} }
        try { timer.schedule({ Thread { try { work(app) } catch (_: Throwable) {} finally { free() } }.start() }, left + 200, TimeUnit.MILLISECONDS) } catch (_: Exception) { free() }
    }

    /** When a try got no answer from the AI: 5, 15 and 60 minutes later, and then after the daily quota starts again. */
    fun again(tries: Int, now: Long = System.currentTimeMillis()): Long =
        if (tries in 1..3) now + longArrayOf(5, 15, 60)[tries - 1] * 60_000L else Ai.nextReset(now) + 3 * 60_000L
}
