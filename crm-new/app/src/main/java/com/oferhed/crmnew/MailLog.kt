package com.oferhed.crmnew

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The last mail the app saw, and what it did with it: for the line in Settings. */
object MailLog {
    private fun p(c: Context) = c.getSharedPreferences("crmnew_maillog", Context.MODE_PRIVATE)
    fun note(c: Context, what: String) {
        p(c).edit().putString("last", SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date()) + " · " + what.take(160)).apply()
    }
    fun last(c: Context): String = p(c).getString("last", "") ?: ""

    /** The last mail-app notifications as they arrived, before any check (newest first, up to 4). */
    fun raw(c: Context, what: String) {
        val stamp = SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date())
        val old = (p(c).getString("raw", "") ?: "").split("\n").filter { it.isNotBlank() }
        p(c).edit().putString("raw", (listOf("$stamp · $what") + old).take(4).joinToString("\n")).apply()
    }
    fun rawLines(c: Context): String = p(c).getString("raw", "") ?: ""
}
