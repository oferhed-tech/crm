package com.oferhed.crmnew

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What became of the last WhatsApp messages, for the list in Settings. On the phone only, names without the messages' words. */
object WaLog {
    private const val KEEP = 25
    private const val SAME = 12 * 3_600_000L
    private fun p(c: Context) = c.getSharedPreferences("crmnew_walog", Context.MODE_PRIVATE)
    private fun load(c: Context, key: String) = try { JSONArray(p(c).getString(key, "[]")) } catch (_: Exception) { JSONArray() }

    /** One line for each person: a newer note takes the place of the last one. */
    fun note(c: Context, sender: String, what: String) = add(c, "list", sender, what)
    /** The same for the chats and mails that were read from the screen. */
    fun read(c: Context, name: String, what: String) = add(c, "read", name, what)

    @Synchronized private fun add(c: Context, key: String, sender: String, what: String) {
        val now = System.currentTimeMillis()
        val old = load(c, key)
        val out = JSONArray().put(JSONObject().put("at", now).put("who", sender.take(60)).put("what", what.take(140)))
        for (i in 0 until old.length()) {
            val o = old.getJSONObject(i)
            if (out.length() >= KEEP) break
            if (o.optString("who") == sender.take(60) && now - o.optLong("at") < SAME) continue
            out.put(o)
        }
        p(c).edit().putString(key, out.toString()).apply()
    }

    fun lines(c: Context, key: String = "list"): List<String> {
        val f = SimpleDateFormat("dd/MM HH:mm", Locale.US)
        val a = load(c, key)
        return (0 until a.length()).map { a.getJSONObject(it) }.map { f.format(Date(it.optLong("at"))) + " · " + it.optString("who") + ": " + it.optString("what") }
    }
}
