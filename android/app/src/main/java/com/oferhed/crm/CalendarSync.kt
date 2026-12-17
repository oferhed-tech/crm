package com.oferhed.crm

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Replaces the MacroDroid "אאוט לוק" macro: reads meetings of the chosen phone calendar(s)
 * (the work Outlook calendar synced to Android) for the coming week and sends each new or moved
 * meeting to the CRM, in the same shape the macro used:
 * {"kind":"meeting","title":"...","date":"dd/MM/yyyy","time":"HH:mm","location":"..."}
 */
object CalendarSync {
    private const val PREFS = "crm_config"
    private const val DAYS_AHEAD = 8
    private val SKIP = listOf("זמן להתמקדות", "focus time")

    fun hasPermission(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun selected(c: Context): Set<Long> =
        (c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("calIds", "") ?: "")
            .split(",").mapNotNull { it.trim().toLongOrNull() }.toSet()

    fun setSelected(c: Context, ids: Set<Long>) =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("calIds", ids.joinToString(",")).apply()

    /** all calendars on the phone: id -> "name (account)" */
    fun calendars(c: Context): List<Pair<Long, String>> {
        if (!hasPermission(c)) return emptyList()
        val out = mutableListOf<Pair<Long, String>>()
        c.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.ACCOUNT_NAME),
            null, null, null
        )?.use { cur ->
            while (cur.moveToNext()) out.add(cur.getLong(0) to "${cur.getString(1) ?: ""} (${cur.getString(2) ?: ""})")
        }
        return out
    }

    /** send new / moved meetings of the coming week. Safe to call often. */
    fun sync(c: Context) {
        try {
            val cals = selected(c)
            val intake = Config.intake(c)
            if (cals.isEmpty() || intake.isBlank() || !hasPermission(c) || !Config.intakeOn(c)) return
            val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val sent = (prefs.getStringSet("calSent", emptySet()) ?: emptySet()).toMutableSet()
            // forget meetings that already passed
            sent.removeAll { (it.substringAfter('@').toLongOrNull() ?: 0L) < now - 86_400_000L }

            val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(b, now)
            ContentUris.appendId(b, now + DAYS_AHEAD * 86_400_000L)
            val tz = TimeZone.getTimeZone("Asia/Jerusalem")
            val dFmt = SimpleDateFormat("dd/MM/yyyy", Locale.US).apply { timeZone = tz }
            val tFmt = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = tz }

            c.contentResolver.query(
                b.build(),
                arrayOf(
                    CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN, CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.CALENDAR_ID,
                    CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.STATUS
                ),
                null, null, CalendarContract.Instances.BEGIN + " ASC"
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val calId = cur.getLong(4)
                    if (calId !in cals) continue
                    if (cur.getInt(5) == 1) continue // all-day
                    if (cur.getInt(6) == CalendarContract.Events.STATUS_CANCELED) continue
                    val title = (cur.getString(2) ?: "").trim()
                    if (title.isEmpty() || SKIP.any { title.lowercase().contains(it) }) continue
                    val begin = cur.getLong(1)
                    val key = "${cur.getLong(0)}@$begin"
                    if (key in sent) continue
                    val location = cur.getString(3) ?: ""
                    val eventId = Net.eventId("meeting", key, title, location)
                    val body = JSONObject()
                        .put("kind", "meeting")
                        .put("title", title)
                        .put("date", dFmt.format(Date(begin)))
                        .put("time", tFmt.format(Date(begin)))
                        .put("location", location)
                        .put("calendarEventId", cur.getLong(0))
                        .put("startsAt", begin)
                        .toString()
                    // Mark as sent only after the event is persisted in the outbox.
                    // If queueing fails, the next sync will try again.
                    if (Net.postJson(c, intake, body, eventId)) sent.add(key)
                }
            }
            prefs.edit().putStringSet("calSent", sent).putLong("calLast", now).apply()
        } catch (_: Exception) {
        }
    }
}
