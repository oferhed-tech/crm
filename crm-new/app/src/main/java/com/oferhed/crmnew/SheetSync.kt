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
 * Gmail access) hands over the new mails of the Primary inbox and the mails the user sent, on every sync.
 * This is the only way for that box: its notifications are just a sign to sync. The phone says up to which mail
 * everything was saved, and the script gives what came since, so a sync that broke in the middle loses nothing.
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

    fun gmailMe(c: Context) = p(c).getString("gmailMe", "") ?: ""
    fun gmailError(c: Context) = p(c).getString("gmailErr", "") ?: ""
    fun gmailOkAt(c: Context) = p(c).getLong("gmailOkAt", 0L)
    private fun wantsGmail(c: Context) = Profile.boxes(c).any { it.type == "gmail" && !MailBoxes.direct(it) }

    /** Is this the box that comes through the sheet? Only the account the script runs as, once it was read there. */
    fun bySheet(c: Context, b: Profile.Box): Boolean {
        if (b.type != "gmail" || MailBoxes.direct(b) || !on(c) || gmailOkAt(c) == 0L) return false
        val me = gmailMe(c)
        return me.isNotBlank() && (b.address.isBlank() || b.address.equals(me, true))
    }

    private val clock = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sheet").apply { isDaemon = true } }
    private val signed = java.util.concurrent.atomic.AtomicBoolean(false)

    /** From the background: sync when due. [soon]: something waits for it (a Gmail notice); a notice right after a sync is kept and not dropped. Never on the caller's thread. */
    fun bg(c: Context, soon: Boolean = false) {
        if (!on(c)) return
        val app = c.applicationContext; val left = last + (if (soon) 20_000L else 180_000L) - System.currentTimeMillis()
        if (!soon) {
            if (left > 0) return
            last = System.currentTimeMillis()
            Thread { try { sync(app) } catch (_: Exception) {} }.start()
        } else if (signed.compareAndSet(false, true)) clock.schedule({ signed.set(false); last = System.currentTimeMillis(); try { sync(app) } catch (_: Exception) {} }, left.coerceAtLeast(0), java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** A Gmail notification came. The mail can be a little late in the mailbox, so when nothing new was there it looks once more. */
    fun mailCame(c: Context) {
        val app = c.applicationContext; val before = p(app).getString("seen", ""); bg(app, soon = true)
        clock.schedule({ if (p(app).getString("seen", "") == before) bg(app, soon = true) }, 80, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun seen(c: Context): MutableList<String> = (p(c).getString("seen", "") ?: "").split(',').filter { it.isNotBlank() }.toMutableList()

    /** New mails the script handed over. The mark moves with each one, after it was saved. False: one could not be saved, and it will come again. */
    private fun takeMails(c: Context, mails: JSONArray, me: String): Boolean {
        val box = Profile.boxes(c).firstOrNull { it.type == "gmail" && !MailBoxes.direct(it) && (it.address.isBlank() || it.address.equals(me, true)) } ?: return true
        val ids = seen(c); var any = false; var all = true
        for (m in (0 until mails.length()).map { mails.getJSONObject(it) }.sortedBy { it.optLong("at") }) {
            val id = m.optString("id"); if (id.isBlank()) continue
            val at = m.optLong("at", System.currentTimeMillis())
            if (id !in ids) {
                val name = WaListener.clean(m.optString("name")).ifBlank { m.optString("mail") }
                val to = m.optJSONArray("to")?.let { a -> (0 until a.length()).map { a.optString(it).lowercase() } } ?: emptyList()
                if (!MailBoxes.take(c, box, MailIn(id, name, m.optString("mail"), to, m.optString("subject").trim(), m.optString("text").trim(), at, m.optBoolean("mine")))) { all = false; break }
                ids.add(id); any = true
            }
            p(c).edit().putString("seen", ids.takeLast(300).joinToString(",")).putLong("mailMark", maxOf(at, p(c).getLong("mailMark", 0))).commit()
        }
        if (any) try { Filter.process(c) } catch (_: Exception) {}
        return all
    }

    /** Up to when everything was saved. The first time after version 58: the last time Gmail was read there; a new user starts from now. */
    private fun mailMark(c: Context): Long {
        val now = System.currentTimeMillis()
        p(c).getLong("mailMark", 0).let { if (it > 0) return it }
        val at = if (gmailOkAt(c) > 0) maxOf(gmailOkAt(c), now - 3 * 24 * 3_600_000L) else now
        p(c).edit().putLong("mailMark", at).commit()
        return at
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
        if (wantsGmail(c) && gmailOkAt(c) > 0) MailBoxes.failed(c, why = why)
        return false
    }

    /** For Settings: when it last worked, and what went wrong since. */
    fun status(c: Context): String {
        if (url(c).isNotBlank() && code(c).isBlank()) return "חסר קוד החיבור. מעתיקים אותו פעם אחת מלשונית \"חיבור\" בגיליון"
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
                .put("mailSince", mailMark(c)).put("mailSeen", JSONArray(seen(c).takeLast(60)))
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
                    p(c).edit().putString("gmailMe", me).putString("gmailErr", "").apply()
                    if (!takeMails(c, j.optJSONArray("mails") ?: JSONArray(), me)) MailBoxes.failed(c, why = "אין כרגע חיבור לפניות")
                    else { p(c).edit().putLong("gmailOkAt", System.currentTimeMillis()).commit(); MailBoxes.worked(c)
                        // more than one page of mails waits there
                        if (j.optBoolean("mailMore")) bg(c, soon = true) }
                } else { val why = j.optString("gmailError").ifBlank { "הגיליון לא קרא את ג'ימייל" }.take(120)
                    p(c).edit().putString("gmailErr", why).apply(); if (gmailOkAt(c) > 0) MailBoxes.failed(c, why = why) }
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

    private fun teach(c: Context, t: Fs.Ticket, place: String) = Ai.learn(c, "dept", t.summary.takeIf { it.isNotBlank() && it != "-" } ?: t.lastText, t.name, place)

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
            // a correction from the sheet teaches the AI like one made in the app
            "אגף" -> Fs.updateTicket(c, t.id, mapOf("div" to value, "divManual" to true)).also { if (it && value != t.div) teach(c, t, value) }
            "מחלקה" -> Fs.updateTicket(c, t.id, mapOf("dep" to value, "divManual" to true)).also { if (it && value != t.dep) teach(c, t, value) }
            "הערה" -> value.isNotEmpty() && Fs.addNote(c, t.id, value)
            "דחוף" -> Fs.updateTicket(c, t.id, mapOf("urgent" to yes(value)))
            "טלפון" -> Fs.updateTicket(c, t.id, mapOf("phone" to value))
            else -> false
        }
    }
}
