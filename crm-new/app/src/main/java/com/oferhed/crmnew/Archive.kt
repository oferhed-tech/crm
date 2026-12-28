package com.oferhed.crmnew

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * The archive. A closed ticket whose reopen window has ended, or one the user moved there, is
 * hidden from the main list. Nothing is ever deleted: the ticket stays in Firebase and in the
 * Sheet's "ארכיון" tab. A ticket leaves the main list only after the Sheet took a copy of it,
 * when a Sheet is connected.
 */
object Archive {
    const val MONTHS_SHOWN = 6

    fun millis(iso: String): Long = try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US); f.timeZone = TimeZone.getTimeZone("UTC")
        f.parse(iso.take(19))!!.time
    } catch (e: Exception) { 0 }

    /** The Sheet has this ticket as it is now (or there is no Sheet to wait for). */
    private fun inSheet(c: Context, t: Fs.Ticket): Boolean =
        !SheetSync.on(c) || SheetSync.okAt(c) > millis(t.updated)

    /** Moves due tickets to the archive. Returns how many moved. */
    fun step(c: Context, list: List<Fs.Ticket>): Int {
        val days = Filter.reopenDays(c)
        var n = 0
        for (t in list) {
            if (t.archived || t.status != "closed") continue
            val due = t.hours() >= days * 24L || askedFor(c, t.id)
            if (!due || !inSheet(c, t)) continue
            if (Fs.updateTicket(c, t.id, mapOf("archived" to true))) { n++; forget(c, t.id) }
        }
        return n
    }

    private fun prefs(c: Context) = c.getSharedPreferences("crmnew_archive", Context.MODE_PRIVATE)
    private fun askedFor(c: Context, id: String) = prefs(c).getBoolean("ask_$id", false)
    private fun forget(c: Context, id: String) = prefs(c).edit().remove("ask_$id").apply()

    /**
     * The user's "העברה לארכיון": closes the ticket if needed, makes sure the Sheet has it, then
     * hides it. Returns a line to show.
     */
    fun moveNow(c: Context, t: Fs.Ticket): String {
        if (t.status != "closed") Fs.updateTicket(c, t.id, mapOf("status" to "closed"))
        prefs(c).edit().putBoolean("ask_${t.id}", true).apply()
        if (SheetSync.on(c)) SheetSync.sync(c)
        val now = Fs.ticket(c, t.id) ?: return "הפנייה סומנה, ותעבור לארכיון בסנכרון הבא"
        return if (inSheet(c, now) && Fs.updateTicket(c, t.id, mapOf("archived" to true))) { forget(c, t.id); "הפנייה עברה לארכיון. היא נשמרת גם בגיליון." }
            else "הפנייה נסגרה, ותעבור לארכיון אחרי שהגיליון ישמור אותה"
    }

    /** Closes a ticket and marks it for the archive; it moves once the Sheet has it. */
    fun queue(c: Context, t: Fs.Ticket, reason: String): Boolean {
        val ok = Fs.updateTicket(c, t.id, mapOf("status" to "closed", "note" to "עברה לארכיון לבד: $reason", "autoArch" to true))
        if (ok) prefs(c).edit().putBoolean("ask_${t.id}", true).apply()
        return ok
    }

    /** Takes a ticket back out of the archive, as "בטיפול" (or as a new ticket). */
    fun restore(c: Context, t: Fs.Ticket, status: String = "work"): Boolean {
        forget(c, t.id)
        protect(c, t.id)
        return Fs.updateTicket(c, t.id, mapOf("archived" to false, "status" to status, "autoArch" to false, "closeReason" to "",
            "note" to "הוחזרה מהארכיון לפניות"))
    }

    /** Tickets the user brought back: the app never moves them to the archive by itself again. */
    fun restored(c: Context): Set<String> = prefs(c).getStringSet("restored", emptySet()) ?: emptySet()

    /** The user opened this ticket himself (✓, by hand, a shared chat): the app never archives it by itself. */
    fun protect(c: Context, id: String) = synchronized(this) {
        val now = restored(c)
        if (id !in now) prefs(c).edit().putStringSet("restored", (now + id).toList().takeLast(4000).toSet()).commit()
        Unit
    }

    /** Open again: an old request to archive it no longer counts. */
    fun reopened(c: Context, id: String) = forget(c, id)

    /** The user looked at a ticket the app archived by itself and agrees: it stays archived and leaves the list. */
    fun keep(c: Context, t: Fs.Ticket) = Fs.updateTicket(c, t.id, mapOf("autoArch" to false))

    /** What the app moved to the archive by itself and the user has not looked at yet. */
    fun autoList(all: List<Fs.Ticket>) = all.filter { it.autoArch && it.status == "closed" }.sortedByDescending { millis(it.updated) }

    /** "2026-12" style key of a ticket's last movement, in local time. */
    fun monthKey(t: Fs.Ticket): String {
        val cal = Calendar.getInstance(); cal.timeInMillis = millis(t.updated)
        return String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    private val MONTHS = arrayOf("ינואר", "פברואר", "מרץ", "אפריל", "מאי", "יוני", "יולי", "אוגוסט", "ספטמבר", "אוקטובר", "נובמבר", "דצמבר")
    fun monthName(key: String): String {
        val y = key.take(4); val m = key.drop(5).toIntOrNull() ?: 1
        return MONTHS[(m - 1).coerceIn(0, 11)] + " " + y
    }

    /** The first day of the month, [months] months back from this one (0 = this month). */
    fun since(months: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.DAY_OF_MONTH, 1); cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        cal.add(Calendar.MONTH, -months)
        return cal.timeInMillis
    }

    /** Archived tickets of the last [MONTHS_SHOWN] months, the newest first. */
    fun shown(all: List<Fs.Ticket>): List<Fs.Ticket> {
        val from = since(MONTHS_SHOWN - 1)
        return all.filter { it.archived && millis(it.updated) >= from }.sortedByDescending { millis(it.updated) }
    }

    fun reason(t: Fs.Ticket) = t.closeReason.ifBlank { "לא צוין" }

    /** The same person: same phone (last 9 digits) or same name. */
    fun samePerson(a: Fs.Ticket, b: Fs.Ticket): Boolean {
        fun nums(t: Fs.Ticket) = (listOf(t.phone, Who.numberIn(t.name)) + t.aliases.map { Who.numberIn(it) }).map { Who.nine(it) }.filter { it.isNotEmpty() }.toSet()
        val pa = nums(a); val pb = nums(b)
        if (pa.any { it in pb }) return true
        // the same name, but two different numbers: two people
        if (pa.isNotEmpty() && pb.isNotEmpty()) return false
        val na = WaListener.clean(a.name); val nb = WaListener.clean(b.name)
        return na.isNotEmpty() && (na == nb || b.aliases.any { WaListener.clean(it) == na } || a.aliases.any { WaListener.clean(it) == nb })
    }
}
