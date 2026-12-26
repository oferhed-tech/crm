package com.oferhed.crmnew

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Meetings, read from the phone's calendar (Outlook syncs into it). Read-only: nothing in the
 * calendar is ever changed or deleted. A meeting leaves the app 30 minutes after it ends, unless
 * it has an open follow-up. Meetings are not written to the Sheet.
 */
object Meetings {
    data class Cal(val id: Long, val name: String, val account: String, val type: String)
    data class Meeting(val event: Long, val title: String, val begin: Long, val end: Long, val place: String,
                       val people: List<String>, val mails: List<String>, var ticket: String = "", var ticketName: String = "") {
        /** Stable key of this occurrence (a repeating meeting has one per date). */
        val key get() = "mtg:$event:$begin"
    }

    private fun p(c: Context) = c.getSharedPreferences("crmnew_meetings", Context.MODE_PRIVATE)
    fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun calendars(c: Context): List<Cal> {
        if (!allowed(c)) return emptyList()
        val out = ArrayList<Cal>()
        try {
            c.contentResolver.query(CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.ACCOUNT_TYPE),
                null, null, null)?.use { cur ->
                while (cur.moveToNext()) out.add(Cal(cur.getLong(0), cur.getString(1) ?: "", cur.getString(2) ?: "", cur.getString(3) ?: ""))
            }
        } catch (_: Exception) {}
        return out
    }

    fun looksOutlook(k: Cal) = Regex("outlook|exchange|microsoft|office|hotmail|live\\.com", RegexOption.IGNORE_CASE).containsMatchIn(k.type + " " + k.account + " " + k.name)

    /** The calendars the user chose; when none was chosen, the Outlook ones, else all. */
    fun chosen(c: Context): Set<Long> {
        val saved = p(c).getString("cals", null)
        if (saved != null) return saved.split(",").mapNotNull { it.toLongOrNull() }.toSet()
        val all = calendars(c)
        val ol = all.filter { looksOutlook(it) }
        return (if (ol.isNotEmpty()) ol else all).map { it.id }.toSet()
    }
    fun setChosen(c: Context, ids: Set<Long>) = p(c).edit().putString("cals", ids.joinToString(",")).apply()

    private fun people(c: Context, event: Long): Pair<List<String>, List<String>> {
        val names = ArrayList<String>(); val mails = ArrayList<String>()
        try {
            c.contentResolver.query(CalendarContract.Attendees.CONTENT_URI,
                arrayOf(CalendarContract.Attendees.ATTENDEE_NAME, CalendarContract.Attendees.ATTENDEE_EMAIL),
                CalendarContract.Attendees.EVENT_ID + "=?", arrayOf(event.toString()), null)?.use { cur ->
                while (cur.moveToNext()) {
                    cur.getString(0)?.takeIf { it.isNotBlank() }?.let { names.add(it) }
                    cur.getString(1)?.takeIf { it.isNotBlank() }?.let { mails.add(it.lowercase()) }
                }
            }
        } catch (_: Exception) {}
        return names to mails
    }

    /** Meetings from [from] to [to], in the chosen calendars, the earliest first. */
    fun read(c: Context, from: Long, to: Long): List<Meeting> {
        if (!allowed(c)) return emptyList()
        val cals = chosen(c)
        val out = ArrayList<Meeting>()
        try {
            val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(b, from); ContentUris.appendId(b, to)
            c.contentResolver.query(b.build(), arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.EVENT_LOCATION,
                    CalendarContract.Instances.CALENDAR_ID, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.STATUS,
                    CalendarContract.Instances.DESCRIPTION),
                null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cur ->
                while (cur.moveToNext()) {
                    if (cals.isNotEmpty() && cur.getLong(5) !in cals) continue
                    if (cur.getInt(6) == 1) continue // all-day items are not meetings
                    if (cur.getInt(7) == CalendarContract.Instances.STATUS_CANCELED) continue
                    // focus time (Outlook / Viva Insights) is not a meeting: by its title, or a description that names it
                    if (FOCUS.containsMatchIn(cur.getString(1) ?: "") || Regex("viva insights|focus time|זמן מיקוד|זמן התמקדות", RegexOption.IGNORE_CASE).containsMatchIn((cur.getString(8) ?: "").take(2000))) continue
                    val ev = cur.getLong(0)
                    val (names, mails) = people(c, ev)
                    out.add(Meeting(ev, cur.getString(1) ?: "(בלי כותרת)", cur.getLong(2), cur.getLong(3), cur.getString(4) ?: "", names, mails))
                }
            }
        } catch (_: Exception) {}
        return out
    }

    // "זמן התמקדות", "זמן להתמקדות", "Focus time", "Focus", Viva Insights blocks
    private val FOCUS = Regex("התמקדות|זמן מיקוד|זמן ריכוז|focus time|^\\W*focus\\W*$|viva insights", RegexOption.IGNORE_CASE)

    private fun words(s: String) = WaListener.clean(s).split(' ').filter { it.length >= 2 }

    /** Links each meeting to the open ticket of the same person: a guest's name or mail, or the name in the title. */
    fun link(list: List<Meeting>, tickets: List<Fs.Ticket>) {
        val open = tickets.filter { it.status != "closed" && !it.archived }
        for (m in list) {
            val title = WaListener.clean(m.title)
            val guests = m.people.map { WaListener.clean(it) }
            val t = open.firstOrNull { t ->
                val names = (listOf(t.name) + t.aliases).map { WaListener.clean(it) }.filter { it.isNotBlank() }
                names.any { n -> guests.any { g -> g == n || (words(n).size >= 2 && g.contains(n)) } } ||
                    names.any { n -> words(n).size >= 2 && title.contains(n) }
            }
            if (t != null) { m.ticket = t.id; m.ticketName = t.name }
        }
    }

    /** What the tab shows: from now-ish on (two weeks), plus earlier ones that have an open follow-up. */
    fun forTab(c: Context, follow: List<Fs.FollowUp>): List<Meeting> {
        val now = System.currentTimeMillis()
        val keep = follow.filter { !it.done && it.meeting.isNotEmpty() }.map { it.meeting }.toSet()
        val past = if (keep.isEmpty()) emptyList() else read(c, now - 60L * 24 * 3600_000, now).filter { it.key in keep && it.end + 30 * 60_000 < now }
        val soon = read(c, now - 24L * 3600_000, now + 14L * 24 * 3600_000).filter { it.end + 30 * 60_000 >= now }
        return (past + soon).distinctBy { it.key }.sortedBy { it.begin }
    }

    private val DAY = SimpleDateFormat("EEEE dd/MM", Locale("he"))
    private val HM = SimpleDateFormat("HH:mm", Locale.US)
    fun day(m: Meeting): String = DAY.format(Date(m.begin))
    fun time(m: Meeting): String = HM.format(Date(m.begin)) + "–" + HM.format(Date(m.end))
    fun stamp(m: Meeting): String = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date(m.begin))
}
