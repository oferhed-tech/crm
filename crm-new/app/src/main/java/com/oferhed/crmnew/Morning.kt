package com.oferhed.crmnew

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Calendar

/** Every morning: how many are new, stuck, waiting for the resident, and what is set for today. Counted on the phone, without the AI. The notification holds numbers only. */
object Morning {
    private fun p(c: Context) = c.getSharedPreferences("crmnew_morning", Context.MODE_PRIVATE)
    fun on(c: Context) = p(c).getBoolean("on", true)
    fun hour(c: Context) = p(c).getInt("hour", 9)
    fun set(c: Context, on: Boolean, hour: Int) { p(c).edit().putBoolean("on", on).putInt("hour", hour.coerceIn(5, 22)).commit(); arm(c) }

    private fun at(c: Context, now: Long, plus: Int = 0) = Calendar.getInstance().apply { timeInMillis = now; add(Calendar.DAY_OF_YEAR, plus)
        set(Calendar.HOUR_OF_DAY, hour(c)); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    private fun dayOf(at: Long) = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date(at))

    /** Sets the next one. Called whenever the app wakes, since a restart of the phone clears it. */
    fun arm(c: Context, now: Long = System.currentTimeMillis()) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(c, 61, Intent(c, MorningAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (!on(c)) { am.cancel(pi); return }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at(c, now).let { if (it > now) it else at(c, now, 1) }, pi)
    }

    class Brief(val fresh: List<Fs.Ticket>, val stuck: List<Fs.Ticket>, val res: List<Fs.Ticket>, val solved: List<Fs.Ticket>, val follow: List<Fs.FollowUp>, val meetings: List<Meetings.Meeting>, val unclear: Int)

    fun brief(c: Context, now: Long = System.currentTimeMillis()): Brief? {
        val t = (Fs.tickets(c) ?: return null).filter { it.status != "closed" && !it.archived }
        val day = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59) }.timeInMillis
        val fu = Fs.followUps(c) ?: emptyList()
        val meet = try { if (Meetings.allowed(c)) Meetings.forTab(c, emptyList()).filter { it.begin <= day && it.end >= now } else emptyList() } catch (_: Exception) { emptyList() }
        return Brief(t.filter { it.status == "new" }, t.filter { it.stale }, t.filter { it.status == "res" }, t.filter { it.solved }, fu.filter { !it.done && it.at in 1..day }, meet, Filter.unclear(c).count { it.state == "unclear" })
    }

    fun line(b: Brief): String = listOf(
        b.fresh.size to "חדשות", b.stuck.size to "שבוע בלי תזוזה", b.res.size to "מחכות לתושב", b.solved.size to "נראה שהסתיימו", b.unclear to "לא ברור אם הן פנייה",
        b.follow.size to "מטלות להיום", b.meetings.size to "פגישות היום").filter { it.first > 0 }.joinToString(" · ") { "${it.first} ${it.second}" }.ifEmpty { "אין פניות שמחכות לך" }

    /** Shows today's once, from the set hour on and until three hours after it (the phone may wake late). */
    @Synchronized fun check(c: Context, now: Long = System.currentTimeMillis()) {
        if (!on(c) || p(c).getString("last", "") == dayOf(now) || now < at(c, now) || now > at(c, now) + 3 * 3_600_000L) return
        val b = brief(c, now) ?: return
        p(c).edit().putString("last", dayOf(now)).commit()
        Notify.show(c, "סיכום הבוקר", line(b), 5805, action = "morning")
    }

    /** The short screen behind the notification. */
    fun open(a: Activity) {
        Thread { val b = brief(a.applicationContext); a.runOnUiThread { if (!a.isFinishing) show(a, b) } }.start()
    }

    private fun show(a: Activity, b: Brief?) {
        val d = a.resources.displayMetrics.density; fun dp(v: Int) = (v * d).toInt()
        val f = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        var dlg: AlertDialog? = null
        fun line(s: String, bold: Boolean = false, click: (() -> Unit)? = null) = f.addView(TextView(a).apply {
            text = s; textSize = if (bold) 16f else 14.5f; if (bold) typeface = Style.title(); textDirection = View.TEXT_DIRECTION_RTL; setTextColor(if (click != null) Style.T.accent else Style.T.text)
            setPadding(0, dp(if (bold) 12 else 6), 0, dp(if (bold) 2 else 6)); if (click != null) setOnClickListener { dlg?.dismiss(); click() } })
        fun part(title: String, l: List<Fs.Ticket>) { if (l.isEmpty()) return
            line("$title (${l.size})", true)
            for (t in l.sortedBy { it.updated }.take(12)) line(t.name + (t.summary.takeIf { it.isNotBlank() && it != "-" }?.let { ": " + it.take(70) } ?: "")) { a.startActivity(Intent(a, TicketActivity::class.java).putExtra("id", t.id)) }
            if (l.size > 12) line("ועוד ${l.size - 12} ברשימה") }
        if (b == null) line("אין חיבור כרגע. נסה שוב בעוד רגע.") else {
            if (b.follow.isNotEmpty()) { line("מטלות להיום (${b.follow.size})", true); b.follow.forEach { x -> val s = x.text + (if (x.name.isNotBlank()) " · ${x.name}" else "") + " · " + FollowUps.whenText(x.at)
                if (x.ticket.isEmpty()) line(s) else line(s) { a.startActivity(Intent(a, TicketActivity::class.java).putExtra("id", x.ticket)) } } }
            if (b.meetings.isNotEmpty()) { line("פגישות היום (${b.meetings.size})", true); b.meetings.forEach { line(Meetings.time(it) + " · " + it.title) } }
            part("חדשות", b.fresh); part("שבוע בלי תזוזה", b.stuck); part("מחכות לתושב", b.res); part("נראה שהסתיימו", b.solved)
            if (b.unclear > 0) line("${b.unclear} הודעות שלא ברור אם הן פנייה, מחכות בכפתור \"לא ברור\"", true)
            if (f.childCount == 0) line("אין פניות שמחכות לך.")
        }
        dlg = AlertDialog.Builder(a, Style.dialogTheme()).setTitle("סיכום הבוקר").setView(ScrollView(a).apply { addView(f) }).setPositiveButton("סגירה", null).show()
    }
}

class MorningAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext; Morning.arm(app)
        val r = goAsync()
        val work = Thread { try { if (Fs.signedIn(app)) Morning.check(app) } catch (_: Exception) {} }
        Thread { work.start(); work.join(50_000); try { r.finish() } catch (_: Exception) {} }.start()
    }
}
