package com.oferhed.crmnew

import android.app.Activity
import android.content.Context
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * "תזכורת אוטומטית" of a department: a ticket that is with it longer than its days gives the user a notification.
 * A tap opens WhatsApp to the contact with the words ready. The user presses Send; the app never sends.
 */
object DeptRemind {
    private const val DAY = 86_400_000L
    private const val EVERY = 30 * 60_000L
    private const val AT_ONCE = 3
    private fun p(c: Context) = c.getSharedPreferences("crmnew_dept", Context.MODE_PRIVATE)
    private fun norm(x: String) = WaListener.clean(x).replace("״", "\"").replace("׳", "'").removePrefix("אגף ").trim()

    /** The department the ticket was sent to: the one saved at the transfer, or by the name on the ticket. */
    fun deptOf(t: Fs.Ticket, all: List<Fs.Dept>): Fs.Dept? {
        all.firstOrNull { t.deptId.isNotEmpty() && it.id == t.deptId }?.let { return it }
        val div = all.firstOrNull { t.div.isNotBlank() && it.parent.isEmpty() && norm(it.name) == norm(t.div) }
        if (t.dep.isBlank()) return div
        val same = all.filter { norm(it.name) == norm(t.dep) }
        return same.firstOrNull { div != null && it.parent == div.id } ?: same.firstOrNull() ?: div
    }

    fun since(t: Fs.Ticket): Long = if (t.deptAt > 0) t.deptAt else Archive.millis(t.updated)

    /** Is a reminder due now? [told]: when the last one was shown for this ticket (0 = never). */
    fun due(t: Fs.Ticket, d: Fs.Dept?, told: Long, now: Long): Boolean {
        if (t.status != "dept" || t.archived || d == null || !d.auto) return false
        val from = maxOf(since(t), told)
        return from > 0 && now - from >= d.days.coerceAtLeast(1) * DAY
    }

    /** Between 8:00 and 20:00 (Friday until 14:00), not on Saturday. */
    fun goodHour(cal: Calendar): Boolean {
        val h = cal.get(Calendar.HOUR_OF_DAY)
        return when (cal.get(Calendar.DAY_OF_WEEK)) { Calendar.SATURDAY -> false; Calendar.FRIDAY -> h in 8..13; else -> h in 8..19 }
    }

    /** Off the main thread. At most every half hour, and after it showed something, not for three hours. */
    @Synchronized fun check(c: Context, tickets: List<Fs.Ticket>? = null) {
        val now = System.currentTimeMillis()
        if (now < p(c).getLong("next", 0) || !goodHour(Calendar.getInstance())) return
        val list = (tickets ?: Fs.tickets(c) ?: return).filter { it.status == "dept" && !it.archived }
        val depts = if (list.isEmpty()) emptyList() else Fs.depts(c) ?: return
        val due = list.map { it to deptOf(it, depts) }.filter { (t, d) -> due(t, d, p(c).getLong("r_${t.id}", 0), now) }.sortedBy { since(it.first) }
        val e = p(c).edit().putLong("next", now + if (due.isEmpty()) EVERY else 3 * 3_600_000L)
        for ((t, d) in due.take(AT_ONCE)) {
            val days = ((now - since(t)) / DAY).toInt()
            Notify.show(c, "${d!!.name}: אין עדכון כבר ${if (days == 1) "יום" else "$days ימים"}",
                "הפנייה של ${t.name}: ${t.summary.takeIf { it.isNotBlank() && it != "-" } ?: t.lastText.take(80)}\nלחיצה פותחת תזכורת מוכנה בוואטסאפ. שום דבר לא נשלח בלי שתלחץ שלח.",
                ("dept" + t.id).hashCode(), t.id, "remind")
            e.putLong("r_${t.id}", now)
        }
        // what is no longer with a department is forgotten
        val live = list.map { "r_" + it.id }.toSet()
        p(c).all.keys.filter { it.startsWith("r_") && it !in live }.forEach { e.remove(it) }
        e.apply()
    }

    /** The tap on the notification: WhatsApp opens to the contact with the reminder typed in. */
    fun open(a: Activity, t: Fs.Ticket, done: () -> Unit) {
        if (t.status != "dept") { Toast.makeText(a, "הפנייה כבר לא אצל המחלקה", Toast.LENGTH_LONG).show(); return }
        Thread {
            val d = deptOf(t, Fs.depts(a) ?: emptyList())
            val first = d?.contacts?.firstOrNull { it.second.isNotBlank() }
            val who = if (t.deptPhone.isNotBlank()) t.deptWho else first?.first ?: ""
            val phone = t.deptPhone.ifBlank { first?.second ?: "" }
            val name = d?.name ?: t.deptName.ifBlank { t.dep.ifBlank { t.div } }
            val text = "שלום" + (if (who.isBlank()) "" else " $who") + ", תזכורת לגבי פנייה שהועברה אליכם ב-" + SimpleDateFormat("dd/MM", Locale.US).format(Date(since(t))) + ": " +
                (t.summary.takeIf { it.isNotBlank() && it != "-" } ?: t.lastText.take(300)) + "\nאשמח לעדכון. תודה"
            a.runOnUiThread {
                if (phone.isBlank()) { Toast.makeText(a, "אין איש קשר עם טלפון ב$name. מוסיפים במחלקות שבשלוש הנקודות.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                Wa.open(a, phone, text, business = true)
                Thread { Fs.addNote(a.applicationContext, t.id, "נפתחה תזכורת בוואטסאפ ל$name" + (if (who.isBlank()) "" else " ($who)")); a.runOnUiThread { done() } }.start()
            }
        }.start()
    }
}
