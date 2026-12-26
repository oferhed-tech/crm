package com.oferhed.crmnew

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The window to a Google Sheet in the user's own Drive. Every few minutes the app writes its
 * tickets and manager tasks to the sheet, and takes back change requests written in the sheet's
 * "בקשות שינוי" tab (by the user, or by an AI agent the user gave access to the sheet):
 * status, division, department, note, urgent, phone, and for tasks done / priority / a new task.
 * Nothing in the sheet can send a message to anyone.
 */
object SheetSync {
    private fun p(c: Context) = c.getSharedPreferences("crmnew_sheet", Context.MODE_PRIVATE)
    fun url(c: Context) = p(c).getString("url", "") ?: ""
    fun code(c: Context) = p(c).getString("code", "") ?: ""
    fun set(c: Context, url: String, code: String) = p(c).edit().putString("url", url.trim()).putString("code", code.trim()).apply()
    fun on(c: Context) = url(c).startsWith("https://script.google.com/") && code(c).isNotBlank()
    @Volatile var lastNote: String = ""
    @Volatile private var last = 0L

    /** Call often; it syncs at most every 3 minutes (or now when forced). */
    fun maybe(c: Context, force: Boolean = false) {
        if (!on(c)) return
        if (!force && System.currentTimeMillis() - last < 180_000) return
        last = System.currentTimeMillis()
        sync(c)
    }

    fun sync(c: Context): Boolean {
        return try {
            val tickets = Fs.tickets(c) ?: run { lastNote = "אין חיבור ל-Firebase"; return false }
            val tasks = Fs.tasks(c) ?: emptyList()
            val body = JSONObject().put("code", code(c)).put("op", "sync")
                .put("tickets", JSONArray().apply { tickets.forEach { t -> put(JSONObject()
                    .put("id", t.id).put("name", t.name).put("status", Fs.ONE[t.status] ?: t.status)
                    .put("div", t.div).put("dep", t.dep).put("urgent", if (t.urgent) "כן" else "")
                    .put("summary", t.summary).put("last", t.lastText.take(500)).put("updated", Export.local(t.updated))
                    .put("phone", t.phone).put("srcs", t.srcs.joinToString(" ") { Export.srcName(it) }).put("count", t.count)) } })
                .put("tasks", JSONArray().apply { tasks.forEach { k -> put(JSONObject()
                    .put("id", k.id).put("text", k.text).put("prio", Tasks.label(k.prio)).put("due", k.due)
                    .put("done", if (k.done) "כן" else "").put("from", k.from).put("created", Export.local(k.created))) } })
            val r = post(url(c), body.toString())
            if (r == null) { lastNote = "הגיליון לא ענה"; return false }
            val j = JSONObject(r)
            if (!j.optBoolean("ok")) { lastNote = "הגיליון סירב: " + j.optString("error").take(80); return false }
            val changes = j.optJSONArray("changes") ?: JSONArray()
            var done = 0
            for (i in 0 until changes.length()) if (apply(c, changes.getJSONObject(i), tickets, tasks)) done++
            lastNote = "סונכרן עם הגיליון" + (if (changes.length() > 0) ", בוצעו $done מתוך ${changes.length()} בקשות" else "")
            if (changes.length() > 0) { last = 0; Fs.dropIndex() }
            true
        } catch (e: Exception) { lastNote = "הסנכרון לא הצליח"; false }
    }

    /** Google's script answers with a redirect to the result; follow it by hand to keep the POST body. */
    private fun post(url: String, body: String): String? {
        var conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.requestMethod = "POST"; conn.doOutput = true; conn.connectTimeout = 15_000; conn.readTimeout = 60_000
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        var code = conn.responseCode
        var hops = 0
        while (code in 300..399 && hops < 5) {
            val next = conn.getHeaderField("Location") ?: return null
            conn.disconnect()
            conn = java.net.URL(next).openConnection() as java.net.HttpURLConnection
            conn.instanceFollowRedirects = false; conn.connectTimeout = 15_000; conn.readTimeout = 60_000
            code = conn.responseCode; hops++
        }
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        conn.disconnect()
        return if (code in 200..299) text else null
    }

    private fun yes(v: String) = v.trim() in setOf("כן", "true", "TRUE", "1", "v", "✓", "דחוף")

    private fun apply(c: Context, ch: JSONObject, tickets: List<Fs.Ticket>, tasks: List<Fs.Task>): Boolean {
        val who = ch.optString("id").trim()
        val field = ch.optString("field").trim()
        val value = ch.optString("value").trim()
        if (field == "משימה חדשה") {
            if (value.isEmpty()) return false
            return Fs.saveTask(c, Tasks.make(c, value, "hand", ch.optString("by").ifEmpty { "גיליון" }))
        }
        val task = tasks.firstOrNull { it.id == who }
        if (task != null) {
            val nt = when (field) {
                "בוצעה" -> task.copy(done = yes(value))
                "עדיפות" -> task.copy(prio = Tasks.PRIOS.firstOrNull { it.second == value || it.first == value }?.first ?: return false)
                "יעד" -> task.copy(due = value)
                else -> return false
            }
            return Fs.saveTask(c, nt)
        }
        val t = tickets.firstOrNull { it.id == who } ?: tickets.firstOrNull { WaListener.clean(it.name) == WaListener.clean(who) || it.aliases.any { a -> WaListener.clean(a) == WaListener.clean(who) } } ?: return false
        return when (field) {
            "סטטוס" -> {
                val key = Fs.STATUSES.firstOrNull { it.first == value || it.second == value }?.first ?: Fs.ONE.entries.firstOrNull { it.value == value }?.key ?: return false
                Fs.updateTicket(c, t.id, mapOf("status" to key, "note" to "שונה מהגיליון ל\"${Fs.ONE[key]}\""))
            }
            "אגף" -> Fs.updateTicket(c, t.id, mapOf("div" to value, "divManual" to true))
            "מחלקה" -> Fs.updateTicket(c, t.id, mapOf("dep" to value, "divManual" to true))
            "הערה" -> value.isNotEmpty() && Fs.addNote(c, t.id, value)
            "דחוף" -> Fs.updateTicket(c, t.id, mapOf("urgent" to yes(value)))
            "טלפון" -> Fs.updateTicket(c, t.id, mapOf("phone" to value))
            else -> false
        }
    }
}
