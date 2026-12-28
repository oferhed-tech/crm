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
 *
 * Gmail directly: when a Gmail box is listed, the same script (running as the user, read-only
 * Gmail access) hands over the new mails of the Primary inbox on every sync. While that works the
 * box shows "מחובר" and its phone notifications are skipped; when it fails or stops, the box goes
 * back to "דרך התראות" by itself and nothing is lost.
 */
object SheetSync {
    private fun p(c: Context) = c.getSharedPreferences("crmnew_sheet", Context.MODE_PRIVATE)
    fun url(c: Context) = p(c).getString("url", "") ?: ""
    fun code(c: Context) = p(c).getString("code", "") ?: ""
    fun set(c: Context, url: String, code: String) = p(c).edit().putString("url", url.trim()).putString("code", code.trim()).apply()
    fun on(c: Context) = url(c).startsWith("https://script.google.com/") && code(c).isNotBlank()
    @Volatile var lastNote: String = ""
    @Volatile private var last = 0L

    // ---------- Gmail read directly ----------

    private const val LIVE = 15 * 60_000L
    fun gmailMe(c: Context) = p(c).getString("gmailMe", "") ?: ""
    fun gmailError(c: Context) = p(c).getString("gmailErr", "") ?: ""
    private fun gmailOkAt(c: Context) = p(c).getLong("gmailOkAt", 0L)
    private fun wantsGmail(c: Context) = Profile.boxes(c).any { it.type == "gmail" }

    /** Is this box read directly right now? Only the account the sheet's script runs as. */
    fun gmailLive(c: Context, b: Profile.Box): Boolean {
        if (b.type != "gmail" || !on(c)) return false
        if (System.currentTimeMillis() - gmailOkAt(c) > LIVE) return false
        val me = gmailMe(c)
        return me.isNotBlank() && (b.address.isBlank() || b.address.equals(me, true))
    }

    /** From the background (notifications): sync when due, or soon after a Gmail notice. Never on the caller's thread. */
    fun bg(c: Context, soon: Boolean = false) {
        if (!on(c)) return
        val gap = if (soon) 20_000L else 180_000L
        if (System.currentTimeMillis() - last < gap) return
        last = System.currentTimeMillis()
        val app = c.applicationContext
        Thread { try { sync(app) } catch (_: Exception) {} }.start()
    }

    private fun seen(c: Context): MutableList<String> = (p(c).getString("seen", "") ?: "").split(',').filter { it.isNotBlank() }.toMutableList()

    /** New mails the script handed over: the same path as a mail notification (family, manager, filter). */
    private fun takeMails(c: Context, mails: JSONArray, me: String) {
        if (mails.length() == 0) return
        val box = Profile.boxes(c).firstOrNull { it.type == "gmail" && (it.address.isBlank() || it.address.equals(me, true)) } ?: return
        val ids = seen(c)
        var any = false
        for (i in 0 until mails.length()) {
            val m = mails.getJSONObject(i)
            val id = m.optString("id"); if (id.isBlank() || id in ids) continue
            ids.add(id); any = true
            val name = WaListener.clean(m.optString("name")).ifBlank { m.optString("mail") }
            val mail = m.optString("mail")
            val subject = m.optString("subject").trim()
            val text = (if (subject.isNotEmpty()) subject + "\n" else "") + m.optString("text").trim()
            val at = m.optLong("at", System.currentTimeMillis())
            if (text.isBlank() || Filter.isFamily(c, name)) continue
            if (Profile.isManager(c, name, mail)) { Tasks.fromManager(c, text, "mail", name, at); continue }
            Filter.incoming(c, name, "מייל: " + text.take(3000), Profile.GMAIL, at)
            MailLog.note(c, "ג'ימייל מ-$name: נקלט דרך הגיליון")
        }
        p(c).edit().putString("seen", ids.takeLast(300).joinToString(",")).apply()
        if (any) { WaListener.lastSeen = "מייל ישיר מ-${box.address.ifBlank { "ג'ימייל" }}"; try { Filter.process(c) } catch (_: Exception) {} }
    }

    /** Why manager tasks could not go to Google Tasks at the last sync ("" = fine). */
    fun gtasksErr(c: Context): String = p(c).getString("gtasksErr", "") ?: ""

    /** When the sheet last took a full copy of the tickets (0 = never). */
    fun okAt(c: Context): Long = p(c).getLong("sheetOkAt", 0)

    /** Changes with every sync that worked. */
    fun syncedAt(c: Context): Long = p(c).getLong("sheetOkAt", 0)

    /** Call often; it syncs at most every 3 minutes (or now when forced). */
    fun maybe(c: Context, force: Boolean = false) {
        if (!on(c)) return
        if (!force && System.currentTimeMillis() - last < 180_000) return
        last = System.currentTimeMillis()
        sync(c)
    }

    /** A sync that did not work, in words the user can act on. */
    private class Fail(val why: String) : Exception(why)
    private fun failed(c: Context, why: String): Boolean {
        lastNote = "הסנכרון לגיליון לא הצליח: $why"
        p(c).edit().putString("failWhy", why).putLong("failAt", System.currentTimeMillis()).apply()
        return false
    }

    /** For Settings: when it last worked, and what went wrong since. */
    fun status(c: Context): String {
        if (!on(c)) return "אין עדיין חיבור לגיליון"
        fun time(at: Long) = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date(at))
        val ok = okAt(c); val why = p(c).getString("failWhy", "") ?: ""
        return (if (ok > 0) "סונכרן בהצלחה לאחרונה: ${time(ok)}" else "עוד לא סונכרן בהצלחה") +
            (if (why.isNotEmpty()) "\nהניסיון האחרון (${time(p(c).getLong("failAt", 0))}) לא הצליח: $why" else "")
    }

    /** [whole]: reads every ticket again first (the user pressed "סנכרון עכשיו"). */
    @Synchronized fun sync(c: Context, whole: Boolean = false): Boolean {
        return try {
            val started = System.currentTimeMillis()
            val tickets = Fs.tickets(c, whole) ?: return failed(c, "אין כרגע חיבור לפניות ב-Firebase")
            val taskList = Fs.tasks(c); val tasks = taskList ?: emptyList()
            // Google Tasks: every task of the "משימות" tab. Not sent when one of the lists could not be read.
            val follow = Fs.followUps(c)
            val gone = goneIds(c)
            val gmail = wantsGmail(c)
            val body = JSONObject().put("code", code(c)).put("op", "sync").put("gmail", gmail)
                .put("tickets", JSONArray().apply { tickets.forEach { t -> put(JSONObject()
                    .put("id", t.id).put("name", t.name).put("status", Fs.ONE[t.status] ?: t.status)
                    .put("div", t.div).put("dep", t.dep).put("urgent", if (t.urgent) "כן" else "")
                    .put("summary", t.summary).put("last", t.lastText.take(500)).put("updated", Export.local(t.updated))
                    .put("phone", t.phone).put("srcs", t.srcs.joinToString(" ") { Export.srcName(it) }).put("count", t.count)
                    .put("archived", if (t.archived) "כן" else "").put("reason", t.closeReason)) } })
                .put("tasks", JSONArray().apply { tasks.forEach { k -> put(JSONObject()
                    .put("id", k.id).put("text", k.text).put("prio", Tasks.label(k.prio)).put("due", k.due)
                    .put("done", if (k.done) "כן" else "").put("from", k.from).put("created", Export.local(k.created))
                    .put("dueAt", dueAt(Tasks.dueDay(k)))) } })
                .put("gtasks", true)
            if (taskList != null && follow != null) body.put("gt", gtItems(taskList, follow)).put("gtGone", JSONArray(gone))
            val r = post(url(c), body.toString())
            val j = try { JSONObject(r) } catch (_: Exception) {
                throw Fail(if (r.trimStart().startsWith("<")) "גוגל החזיר דף ולא תשובה מהסקריפט. בדרך כלל צריך לאשר שוב את הסקריפט, או שהכתובת של ה-Web app ישנה" else "הסקריפט ענה תשובה לא מובנת") }
            if (!j.optBoolean("ok")) throw Fail("הסקריפט סירב: " + j.optString("error").take(80))
            if (gmail) {
                val me = j.optString("gmail")
                if (me.isNotBlank()) {
                    p(c).edit().putString("gmailMe", me).putLong("gmailOkAt", System.currentTimeMillis()).putString("gmailErr", "").apply()
                    takeMails(c, j.optJSONArray("mails") ?: JSONArray(), me)
                } else p(c).edit().putString("gmailErr", j.optString("gmailError").ifBlank { "הגיליון לא קרא את ג'ימייל" }.take(120)).apply()
            }
            val gtErr = j.optString("gtasksError")
            p(c).edit().putString("gtasksErr", gtErr).putInt("gtVer", j.optInt("gtVersion", 1)).apply()
            if (body.has("gt") && j.optInt("gtVersion", 1) >= 2 && gtErr.isBlank()) {
                p(c).edit().putLong("gtOkAt", System.currentTimeMillis()).putInt("gtLeft", j.optInt("gtLeft")).apply()
                forgetGone(c, gone)
                fromGoogle(c, j.optJSONArray("gtDone") ?: JSONArray())
            }
            val changes = j.optJSONArray("changes") ?: JSONArray()
            var done = 0
            for (i in 0 until changes.length()) if (apply(c, changes.getJSONObject(i), tickets, tasks)) done++
            lastNote = "סונכרן עם הגיליון" + (if (changes.length() > 0) ", בוצעו $done מתוך ${changes.length()} בקשות" else "")
            if (changes.length() > 0) { last = 0; Fs.dropIndex() }
            p(c).edit().putLong("sheetOkAt", started).remove("failWhy").remove("failAt").apply()
            true
        } catch (e: Fail) { failed(c, e.why)
        } catch (e: java.net.SocketTimeoutException) { failed(c, "הסקריפט לא ענה בזמן")
        } catch (e: java.io.IOException) { failed(c, "אין כרגע חיבור לאינטרנט, או שהחיבור נקטע")
        } catch (e: Exception) { failed(c, "תקלה באפליקציה (${e.javaClass.simpleName})") }
    }

    // ---------- Google Tasks (through the sheet's script) ----------

    private fun dueAt(day: Long) = if (day <= 0) "" else java.text.SimpleDateFormat("yyyy-MM-dd'T'00:00:00.000'Z'", java.util.Locale.US).format(java.util.Date(day))

    /** Google Tasks keeps a date and not an hour, so the hour is written in the notes. */
    private fun gtItems(tasks: List<Fs.Task>, follow: List<Fs.FollowUp>) = JSONArray().apply {
        tasks.forEach { k -> put(JSONObject().put("id", k.id).put("text", k.text.take(1000)).put("done", k.done).put("due", dueAt(Tasks.dueDay(k)))
            .put("notes", listOf(if (k.from.isNotBlank() && Tasks.ofManager(k)) "מאת ${k.from}" else "", if (k.prio != "normal") "עדיפות: ${Tasks.label(k.prio)}" else "",
                if (k.due.isNotBlank()) "יעד: ${k.due}" else "").filter { it.isNotEmpty() }.joinToString("\n"))) }
        follow.forEach { f -> put(JSONObject().put("id", f.id).put("text", f.text.take(1000)).put("done", f.done).put("due", dueAt(f.at))
            .put("notes", listOf(if (f.name.isNotBlank()) "פנייה: ${f.name}" else "", if (f.at > 0) "מתי: ${FollowUps.whenText(f.at)}" else "").filter { it.isNotEmpty() }.joinToString("\n"))) }
    }

    /** What was ticked or unticked in Google Tasks. The lists are read again, so an edit made meanwhile is not written over. */
    private fun fromGoogle(c: Context, a: JSONArray) {
        if (a.length() == 0) return
        val tasks = Fs.tasks(c) ?: return; val follow = Fs.followUps(c) ?: return
        for (i in 0 until a.length()) {
            val id = a.getJSONObject(i).optString("id"); val d = a.getJSONObject(i).optBoolean("done")
            tasks.firstOrNull { it.id == id }?.let { if (it.done != d) Fs.saveTask(c, it.copy(done = d)) }
            follow.firstOrNull { it.id == id }?.let { if (it.done != d) FollowUps.setDone(c, it, d) }
        }
    }

    /** A task the user deleted in the app: only the copy the app itself made in Google Tasks is taken off. */
    private val goneLock = Any()
    private fun setGone(c: Context, f: (List<String>) -> List<String>) = synchronized(goneLock) { p(c).edit().putString("gone", f(goneIds(c)).takeLast(300).joinToString(",")).apply() }
    private fun goneIds(c: Context) = (p(c).getString("gone", "") ?: "").split(',').filter { it.isNotBlank() }
    fun gone(c: Context, id: String) { setGone(c) { it + id }; bg(c, true) }
    private fun forgetGone(c: Context, ids: List<String>) = setGone(c) { it - ids.toSet() }

    /** The line under the tasks: whether they reach Google Tasks, and if not, what to do. */
    fun gtLine(c: Context): Pair<Boolean, String> {
        if (!on(c)) return true to ""
        val err = gtasksErr(c); val at = p(c).getLong("gtOkAt", 0); val left = p(c).getInt("gtLeft", 0)
        return when {
            err.isNotBlank() -> false to "Google Tasks לא מחובר. בעורך הסקריפט של הגיליון מריצים פעם אחת את allowGoogleTasks ומאשרים."
            p(c).getInt("gtVer", 1) < 2 -> false to "סנכרון מלא עם Google Tasks יתחיל אחרי הדבקת הסקריפט המעודכן בגיליון."
            at == 0L -> true to "עוד לא סונכרן עם Google Tasks"
            else -> true to "✓ מסונכרן עם Google Tasks · " + java.text.SimpleDateFormat(if (System.currentTimeMillis() - at < 12 * 3_600_000L) "HH:mm" else "dd/MM HH:mm", java.util.Locale.US).format(java.util.Date(at)) +
                (if (left > 0) " · עוד $left בדרך" else "")
        }
    }

    /** Google's script answers with a redirect to the result; follow it by hand to keep the POST body. */
    private fun post(url: String, body: String): String {
        var conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.requestMethod = "POST"; conn.doOutput = true; conn.connectTimeout = 15_000; conn.readTimeout = 60_000
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        var code = conn.responseCode
        var hops = 0
        while (code in 300..399 && hops < 5) {
            val next = conn.getHeaderField("Location") ?: throw Fail("גוגל הפנה לכתובת לא ידועה")
            conn.disconnect()
            conn = java.net.URL(next).openConnection() as java.net.HttpURLConnection
            conn.instanceFollowRedirects = false; conn.connectTimeout = 15_000; conn.readTimeout = 60_000
            code = conn.responseCode; hops++
        }
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        conn.disconnect()
        return if (code in 200..299 && text != null) text else throw Fail(when (code) {
            401, 403 -> "גוגל לא נותן גישה לסקריפט (קוד $code). צריך לפרסם אותו עם גישה ל\"כל אחד\", או לאשר אותו שוב"
            404 -> "הכתובת של ה-Web app לא קיימת (קוד 404). כדאי להעתיק אותה שוב מהסקריפט"
            429 -> "גוגל מגביל כרגע את מספר הסנכרונים (קוד 429). ינסה שוב לבד"
            else -> if (code >= 500) "תקלה זמנית אצל גוגל (קוד $code). ינסה שוב לבד" else "גוגל החזיר קוד $code"
        })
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
