package com.oferhed.crmnew

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

/** Manager tasks: what a message from the manager becomes, and its priority. */
object Tasks {
    val PRIOS = listOf("urgent" to "דחוף", "normal" to "רגיל", "later" to "כשיהיה זמן")
    fun label(p: String) = PRIOS.firstOrNull { it.first == p }?.second ?: "רגיל"
    fun next(p: String) = when (p) { "urgent" -> "normal"; "normal" -> "later"; else -> "urgent" }

    private val URGENT = Regex("דחוף|בדחיפות|מיד|עכשיו|היום|asap", RegexOption.IGNORE_CASE)
    private val LATER = Regex("כשיהיה לך זמן|כשתוכל|לא דחוף|בהזדמנות")
    private val DUE = Regex("(עד |ל)?(היום|מחר|מחרתיים|יום [א-ו]['׳]?|יום (ראשון|שני|שלישי|רביעי|חמישי|שישי)|\\d{1,2}[./]\\d{1,2})")

    /** A new task from the manager's words. Gemini suggests the priority; without it, a few words decide. */
    fun make(c: Context, text: String, src: String, from: String): Fs.Task {
        var prio = when { URGENT.containsMatchIn(text) -> "urgent"; LATER.containsMatchIn(text) -> "later"; else -> "normal" }
        var due = DUE.find(text)?.value?.removePrefix("עד ")?.removePrefix("ל")?.trim() ?: ""
        if (Ai.anyKey(c)) Ai.task(c, Filter.mask(text))?.let { (p, d) -> prio = p; if (due.isEmpty()) due = d }
        return Fs.Task(Fs.newId(), text.trim(), prio, due, src, false, Fs.nowTs(), from)
    }

    /** A message from the manager (WhatsApp or mail): saved as a task, never as a ticket. */
    fun fromManager(c: Context, text: String, src: String, from: String) {
        val t = make(c, text, src, from)
        if (Fs.saveTask(c, t) && t.prio == "urgent") Notify.show(c, "משימה דחופה מ$from", t.text, t.id.hashCode())
    }
}

/** The app's own notifications: urgent manager tasks and reminders. */
object Notify {
    const val CH = "crm_main"

    fun channelFor(c: Context) = channel(c)

    private fun channel(c: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(NotificationChannel(CH, "משימות ותזכורות", NotificationManager.IMPORTANCE_HIGH))
    }

    fun show(c: Context, title: String, text: String, id: Int, ticketId: String = "") {
        try {
            channel(c)
            val open = Intent(c, if (ticketId.isEmpty()) MainActivity::class.java else TicketActivity::class.java)
                .putExtra("id", ticketId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(c, CH).setSmallIcon(R.drawable.ic_app).setContentTitle(title).setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(pi).setAutoCancel(true).build()
            c.getSystemService(NotificationManager::class.java)?.notify(id, n)
        } catch (_: Exception) {}
    }

    /** A reminder at a set time, on a ticket (or on its own). */
    fun remind(c: Context, at: Long, title: String, text: String, ticketId: String) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val id = (title + text + at).hashCode()
        val i = Intent(c, ReminderAlarm::class.java).putExtra("title", title).putExtra("text", text).putExtra("id", ticketId).putExtra("n", id)
        val pi = PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    private val HEB_DAYS = listOf("ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת")

    /** "מחר ב-9", "בעוד שעתיים", "ביום שלישי ב-10:30", "היום ב-17". Null when no time is understood. */
    fun parseWhen(words: String, now: Long = System.currentTimeMillis()): Long? {
        val w = words.replace("־", " ").trim()
        if (w.isEmpty()) return null
        val cal = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        Regex("בעוד (\\d+|חצי|שעה|שעתיים|רבע) ?(דקות|דקה|שעות|שעה)?").find(w)?.let { m ->
            val n = m.groupValues[1]; val unit = m.groupValues[2]
            val mins = when {
                n == "שעה" -> 60; n == "שעתיים" -> 120; n == "חצי" -> 30; n == "רבע" -> 15
                unit.startsWith("שע") -> n.toInt() * 60
                else -> n.toInt()
            }
            return now + mins * 60_000L
        }
        var dayShift = -1
        when {
            w.contains("מחרתיים") -> dayShift = 2
            w.contains("מחר") -> dayShift = 1
            w.contains("היום") || w.contains("הערב") -> dayShift = 0
        }
        val dow = HEB_DAYS.indexOfFirst { w.contains("יום $it") }
        if (dow >= 0) {
            val today = cal.get(Calendar.DAY_OF_WEEK) - 1
            dayShift = ((dow - today) + 7) % 7
            if (dayShift == 0) dayShift = 7
        }
        val t = Regex("(\\d{1,2})(:(\\d{2}))?").findAll(w).map { it }.lastOrNull { val h = it.groupValues[1].toInt(); h in 0..23 }
        if (dayShift < 0 && t == null) return null
        if (dayShift < 0) dayShift = 0
        cal.add(Calendar.DAY_OF_MONTH, dayShift)
        var h = t?.groupValues?.get(1)?.toInt() ?: 9
        val mi = t?.groupValues?.get(3)?.toIntOrNull() ?: 0
        if ((w.contains("אחרי הצהריים") || w.contains("בערב") || w.contains("הערב")) && h < 12) h += 12
        cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, mi)
        if (cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_MONTH, 1)
        return cal.timeInMillis
    }
}

class ReminderAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Notify.show(c, i.getStringExtra("title") ?: "תזכורת", i.getStringExtra("text") ?: "", i.getIntExtra("n", 1), i.getStringExtra("id") ?: "")
    }
}
