package com.oferhed.crmnew

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Stage 1: talks to the new Firebase project (crm-ofer-new) over plain REST.
 * Security is not the API key (it is public by design) but the Firestore rules,
 * which allow only this phone's anonymous user.
 */
object Fs {
    private const val API_KEY = "AIzaSyBGXNQSJtmD6WegUgV3v1wMOxIlntfwI8A"
    private const val PROJECT = "crm-ofer-new"
    private const val DB = "projects/$PROJECT/databases/(default)/documents"
    private const val BASE = "https://firestore.googleapis.com/v1/$DB"

    @Volatile var lastStatus: String = ""

    private fun prefs(c: Context) = c.getSharedPreferences("crmnew", Context.MODE_PRIVATE)

    fun uid(c: Context): String = prefs(c).getString("uid", "") ?: ""

    class Resp(val code: Int, val body: String)

    fun http(method: String, url: String, body: String?, token: String?, form: Boolean = false): Resp {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15000
        conn.readTimeout = 60000
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty(
                "Content-Type",
                if (form) "application/x-www-form-urlencoded" else "application/json; charset=utf-8"
            )
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        conn.disconnect()
        return Resp(code, text)
    }

    /** A valid ID token for this phone's anonymous user; signs up the first time. */
    @Synchronized
    fun token(c: Context): String? {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val tok = p.getString("idToken", null)
        if (tok != null && now < p.getLong("exp", 0)) return tok
        val refresh = p.getString("refresh", null)
        val r = if (refresh == null) {
            http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$API_KEY",
                JSONObject().put("returnSecureToken", true).toString(), null)
        } else {
            http("POST", "https://securetoken.googleapis.com/v1/token?key=$API_KEY",
                "grant_type=refresh_token&refresh_token=$refresh", null, form = true)
        }
        if (r.code !in 200..299) { lastStatus = "כניסה נכשלה (${r.code})"; return null }
        val j = JSONObject(r.body)
        val id = j.optString("idToken", j.optString("id_token"))
        val rt = j.optString("refreshToken", j.optString("refresh_token"))
        val u = j.optString("localId", j.optString("user_id"))
        val secs = j.optString("expiresIn", j.optString("expires_in", "3600")).toLongOrNull() ?: 3600
        p.edit().putString("idToken", id).putString("refresh", rt).putString("uid", u)
            .putLong("exp", now + (secs - 120) * 1000).apply()
        return id
    }

    fun sha(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)

    private fun ts(ms: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date(ms))
    }

    fun str(v: String) = JSONObject().put("stringValue", v)

    /** Queue a message (kept on the phone until Firebase accepts it), then try to send all. */
    fun add(c: Context, sender: String, text: String, pkg: String, at: Long) {
        val item = JSONObject().put("sender", sender).put("text", text).put("pkg", pkg).put("at", at)
            .put("id", sha("$pkg|$sender|$text|$at"))
        synchronized(this) {
            val arr = JSONArray(prefs(c).getString("queue", "[]"))
            arr.put(item)
            // keep the queue bounded
            val keep = JSONArray()
            val start = if (arr.length() > 300) arr.length() - 300 else 0
            for (i in start until arr.length()) keep.put(arr.get(i))
            prefs(c).edit().putString("queue", keep.toString()).apply()
        }
        flush(c)
    }

    fun pending(c: Context): Int = JSONArray(prefs(c).getString("queue", "[]")).length()

    /** Send queued messages. Each one: a new message document plus its person's ticket, in one write. */
    @Synchronized
    fun flush(c: Context) {
        try {
            val arr = JSONArray(prefs(c).getString("queue", "[]"))
            if (arr.length() == 0) return
            val tok = token(c) ?: return
            val left = JSONArray()
            var sent = 0
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                val code = commit(tok, m)
                when {
                    code in 200..299 -> sent++
                    code == 409 -> {} // already saved earlier
                    else -> left.put(m)
                }
            }
            prefs(c).edit().putString("queue", left.toString()).apply()
            lastStatus = if (left.length() == 0) "נשלח ל-Firebase ($sent)" else "ממתינות ${left.length()} (לא התקבל עדיין)"
        } catch (e: Exception) {
            lastStatus = "אין חיבור כרגע, ההודעות שמורות בטלפון"
        }
    }

    private fun commit(tok: String, m: JSONObject): Int {
        val sender = m.getString("sender")
        val text = m.getString("text")
        val at = m.getLong("at")
        val pkg = m.getString("pkg")
        val source = if (pkg == "com.whatsapp.w4b") "וואטסאפ עסקי" else "וואטסאפ"
        val ticketId = sha(sender)
        val msgFields = JSONObject()
            .put("sender", str(sender)).put("text", str(text)).put("source", str(source))
            .put("ticket", str(ticketId))
            .put("receivedAt", JSONObject().put("timestampValue", ts(at)))
        val ticketFields = JSONObject()
            .put("name", str(sender)).put("lastText", str(text)).put("source", str(source))
            .put("status", str("חדשה"))
            .put("updatedAt", JSONObject().put("timestampValue", ts(at)))
        val writes = JSONArray()
            .put(JSONObject()
                .put("update", JSONObject().put("name", "$DB/messages/${m.getString("id")}").put("fields", msgFields))
                .put("currentDocument", JSONObject().put("exists", false)))
            .put(JSONObject()
                .put("update", JSONObject().put("name", "$DB/tickets/$ticketId").put("fields", ticketFields))
                .put("updateMask", JSONObject().put("fieldPaths",
                    JSONArray().put("name").put("lastText").put("source").put("status").put("updatedAt")))
                .put("updateTransforms", JSONArray().put(JSONObject()
                    .put("fieldPath", "count").put("increment", JSONObject().put("integerValue", "1")))))
        val r = http("POST", "$BASE:commit", JSONObject().put("writes", writes).toString(), tok)
        if (r.code == 403) lastStatus = "Firebase עדיין סגור לטלפון הזה"
        // 409 / FAILED_PRECONDITION: the same message was already saved, drop it
        if (r.code == 409 || (r.code == 400 && r.body.contains("FAILED_PRECONDITION"))) return 409
        return r.code
    }

    data class Ticket(val name: String, val lastText: String, val source: String, val count: Long, val updated: String)

    /** Latest tickets, newest first. Null when Firebase can't be read. */
    fun tickets(c: Context): List<Ticket>? {
        return try {
            val tok = token(c) ?: return null
            val q = JSONObject().put("structuredQuery", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "tickets")))
                .put("orderBy", JSONArray().put(JSONObject()
                    .put("field", JSONObject().put("fieldPath", "updatedAt")).put("direction", "DESCENDING")))
                .put("limit", 50))
            val r = http("POST", "$BASE:runQuery", q.toString(), tok)
            if (r.code == 403) { lastStatus = "Firebase עדיין סגור לטלפון הזה"; return null }
            if (r.code !in 200..299) return null
            val out = mutableListOf<Ticket>()
            val arr = JSONArray(r.body)
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i).optJSONObject("document") ?: continue
                val f = d.getJSONObject("fields")
                fun s(k: String) = f.optJSONObject(k)?.optString("stringValue") ?: ""
                val cnt = f.optJSONObject("count")?.optString("integerValue")?.toLongOrNull() ?: 0
                val up = f.optJSONObject("updatedAt")?.optString("timestampValue") ?: ""
                out.add(Ticket(s("name"), s("lastText"), s("source"), cnt, up))
            }
            out
        } catch (e: Exception) { null }
    }

    // ---------- Stage 2: departments ----------

    data class Dept(
        val id: String, val name: String, val contact: String, val phone: String,
        val days: Int, val auto: Boolean, val order: Int,
        val contacts: List<Pair<String, String>> = if (contact.isBlank() && phone.isBlank()) emptyList() else listOf(contact to phone),
        /** Empty = a division (אגף). Otherwise the id of the division this department sits under. */
        val parent: String = ""
    )

    /** The departments of the current CRM's "מחלקות" tab (without אישי / לא רלוונטי / אחר). */
    val DEFAULT_DEPTS = listOf(
        "חינוך", "תפו\"ס", "ארנונה וגבייה", "חניה ותחבורה", "הנדסה ובנייה", "תשתיות",
        "תברואה וסביבה", "גינון", "רווחה", "פיקוח וביטחון", "תרבות קהילה וספורט",
        "דת ובתי כנסת", "עסקים ורישוי", "מנהל", "לשכה"
    )

    /** Names added to DEFAULT_DEPTS after the first version; added once to an existing list. */
    private val ADDED_V2 = listOf("לשכה")

    /** Divisions (the existing top-level names) and the departments Ofer dictated under them on Dec 26. */
    private val SUB_V3: List<Pair<String, List<String>>> = listOf(
        "חינוך" to listOf("גיל הרך", "יסודי", "על יסודי", "חינוך מיוחד"),
        "תפו\"ס" to listOf("צהרונים"),
        "ארנונה וגבייה" to emptyList()
    )

    private fun deptFields(d: Dept) = JSONObject()
        .put("name", str(d.name)).put("parent", str(d.parent))
        // the first contact stays in contact/phone too, for anything that reads only one
        .put("contact", str(d.contacts.firstOrNull()?.first ?: "")).put("phone", str(d.contacts.firstOrNull()?.second ?: ""))
        .put("contacts", JSONObject().put("arrayValue", JSONObject().put("values", JSONArray().apply {
            d.contacts.forEach { (n, p) -> put(JSONObject().put("mapValue", JSONObject().put("fields", JSONObject().put("name", str(n)).put("phone", str(p))))) }
        })))
        .put("days", JSONObject().put("integerValue", d.days.toString()))
        .put("auto", JSONObject().put("booleanValue", d.auto))
        .put("order", JSONObject().put("integerValue", d.order.toString()))

    fun newId(): String = sha(System.nanoTime().toString() + Math.random())

    /** All departments, sorted. On the very first run the list is filled with the 14 departments. */
    fun depts(c: Context): List<Dept>? {
        return try {
            val tok = token(c) ?: return null
            val r = http("GET", "$BASE/departments?pageSize=200", null, tok)
            if (r.code !in 200..299) return null
            val out = mutableListOf<Dept>()
            val docs = JSONObject(r.body).optJSONArray("documents") ?: JSONArray()
            for (i in 0 until docs.length()) {
                val d = docs.getJSONObject(i)
                val f = d.getJSONObject("fields")
                fun s(k: String) = f.optJSONObject(k)?.optString("stringValue") ?: ""
                fun n(k: String) = f.optJSONObject(k)?.optString("integerValue")?.toIntOrNull() ?: 0
                val list = f.optJSONObject("contacts")?.optJSONObject("arrayValue")?.optJSONArray("values")
                val contacts = if (list != null) (0 until list.length()).mapNotNull { k ->
                    val m = list.getJSONObject(k).optJSONObject("mapValue")?.optJSONObject("fields") ?: return@mapNotNull null
                    (m.optJSONObject("name")?.optString("stringValue") ?: "") to (m.optJSONObject("phone")?.optString("stringValue") ?: "")
                } else if (s("contact").isBlank() && s("phone").isBlank()) emptyList() else listOf(s("contact") to s("phone"))
                out.add(Dept(d.getString("name").substringAfterLast('/'), s("name"), s("contact"), s("phone"),
                    n("days"), f.optJSONObject("auto")?.optBoolean("booleanValue") ?: false, n("order"), contacts, s("parent")))
            }
            if (out.isNotEmpty() && !prefs(c).getBoolean("seededV2", false)) {
                val writes = JSONArray()
                var order = (out.maxOfOrNull { it.order } ?: 0) + 1
                for (name in ADDED_V2) {
                    if (out.any { it.name == name }) continue
                    val d = Dept(newId(), name, "", "", 3, false, order++)
                    writes.put(JSONObject().put("update", JSONObject()
                        .put("name", "$DB/departments/${d.id}").put("fields", deptFields(d))))
                    out.add(d)
                }
                if (writes.length() == 0 || http("POST", "$BASE:commit",
                        JSONObject().put("writes", writes).toString(), tok).code in 200..299)
                    prefs(c).edit().putBoolean("seededV2", true).apply()
            }
            if (out.isNotEmpty() && !prefs(c).getBoolean("seededV3_" + SUB_V3.hashCode(), false)) {
                val writes = JSONArray()
                var order = (out.maxOfOrNull { it.order } ?: 0) + 1
                for ((division, kids) in SUB_V3) {
                    val dv = out.firstOrNull { it.parent.isEmpty() && it.name == division }
                        ?: Dept(newId(), division, "", "", 3, false, order++).also { d ->
                            out.add(d)
                            writes.put(JSONObject().put("update", JSONObject().put("name", "$DB/departments/${d.id}").put("fields", deptFields(d))))
                        }
                    for (k in kids) {
                        if (out.any { it.parent == dv.id && it.name == k }) continue
                        val d = Dept(newId(), k, "", "", 3, false, order++, emptyList(), dv.id)
                        out.add(d)
                        writes.put(JSONObject().put("update", JSONObject().put("name", "$DB/departments/${d.id}").put("fields", deptFields(d))))
                    }
                }
                if (writes.length() == 0 || http("POST", "$BASE:commit",
                        JSONObject().put("writes", writes).toString(), tok).code in 200..299)
                    prefs(c).edit().putBoolean("seededV3_" + SUB_V3.hashCode(), true).apply()
            }
            if (out.isEmpty() && !prefs(c).getBoolean("seeded", false)) {
                val writes = JSONArray()
                DEFAULT_DEPTS.forEachIndexed { i, name ->
                    val d = Dept(newId(), name, "", "", 3, false, i)
                    writes.put(JSONObject().put("update", JSONObject()
                        .put("name", "$DB/departments/${d.id}").put("fields", deptFields(d))))
                    out.add(d)
                }
                val w = http("POST", "$BASE:commit", JSONObject().put("writes", writes).toString(), tok)
                if (w.code !in 200..299) return null
                prefs(c).edit().putBoolean("seeded", true).putBoolean("seededV2", true).apply()
            }
            out.sortedWith(compareBy({ it.order }, { it.name }))
        } catch (e: Exception) { null }
    }

    fun saveDept(c: Context, d: Dept): Boolean = try {
        val tok = token(c)
        tok != null && http("PATCH", "$BASE/departments/${d.id}",
            JSONObject().put("fields", deptFields(d)).toString(), tok).code in 200..299
    } catch (e: Exception) { false }

    fun deleteDept(c: Context, id: String): Boolean = try {
        val tok = token(c)
        tok != null && http("DELETE", "$BASE/departments/$id", null, tok).code in 200..299
    } catch (e: Exception) { false }

    // ---------- Stage 3: a chat shared from WhatsApp ----------

    data class Shared(val sender: String, val text: String, val at: Long)

    /** Names of the latest tickets, for picking who a shared chat belongs to. */
    fun ticketNames(c: Context): List<String> = tickets(c)?.map { it.name }?.distinct() ?: emptyList()

    /**
     * Saves shared messages into the person's ticket (opens one if there is none).
     * A message that was saved before is skipped. Returns how many were new, or -1 on failure.
     */
    @Volatile var lastShareError: String = ""

    fun saveShared(c: Context, person: String, msgs: List<Shared>): Int {
        lastShareError = ""
        return try {
            var tok = token(c) ?: run { lastShareError = lastStatus; return -1 }
            val ticketId = sha(person)
            var added = 0
            // one write per document: drop repeats of the same message
            val seen = HashSet<String>()
            val items = msgs.mapNotNull { m ->
                val id = sha("share|$person|${m.sender}|${m.text}|${m.at}")
                if (seen.add(id)) id to m else null
            }
            // Firestore refuses batchWrite from a phone (rules), so: look up which messages are
            // already saved (batchGet), then save only the new ones in normal commits.
            for (chunk in items.chunked(100)) {
                val names = JSONArray()
                for ((id, _) in chunk) names.put("$DB/messages/$id")
                val getBody = JSONObject().put("documents", names)
                    .put("mask", JSONObject().put("fieldPaths", JSONArray().put("ticket"))).toString()
                var g = http("POST", "$BASE:batchGet", getBody, tok)
                if (g.code == 401 || g.code == 403) {
                    prefs(c).edit().putLong("exp", 0).apply()
                    tok = token(c) ?: run { lastShareError = lastStatus; return -1 }
                    g = http("POST", "$BASE:batchGet", getBody, tok)
                }
                if (g.code !in 200..299) { lastShareError = err(g); return -1 }
                val found = HashSet<String>()
                val arr = JSONArray(g.body)
                for (i in 0 until arr.length()) {
                    arr.getJSONObject(i).optJSONObject("found")?.optString("name")?.let { found.add(it.substringAfterLast('/')) }
                }
                val writes = JSONArray()
                for ((id, m) in chunk) {
                    if (id in found) continue
                    val f = JSONObject()
                        .put("sender", str(m.sender)).put("text", str(m.text.take(20000))).put("source", str("שיתוף מוואטסאפ"))
                        .put("ticket", str(ticketId))
                        .put("receivedAt", JSONObject().put("timestampValue", ts(m.at)))
                    writes.put(JSONObject()
                        .put("update", JSONObject().put("name", "$DB/messages/$id").put("fields", f)))
                }
                if (writes.length() == 0) continue
                val r = http("POST", "$BASE:commit", JSONObject().put("writes", writes).toString(), tok)
                if (r.code !in 200..299) { lastShareError = err(r); return -1 }
                added += writes.length()
            }
            if (items.isNotEmpty()) {
                val last = msgs.maxByOrNull { it.at }!!
                val tf = JSONObject()
                    .put("name", str(person)).put("lastText", str(last.text.take(2000)))
                    .put("updatedAt", JSONObject().put("timestampValue", ts(last.at)))
                val w = JSONObject()
                    .put("update", JSONObject().put("name", "$DB/tickets/$ticketId").put("fields", tf))
                    .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("name").put("lastText").put("updatedAt")))
                    .put("updateTransforms", JSONArray().put(JSONObject()
                        .put("fieldPath", "count").put("increment", JSONObject().put("integerValue", added.toString()))))
                val r = http("POST", "$BASE:commit", JSONObject().put("writes", JSONArray().put(w)).toString(), tok)
                if (r.code !in 200..299) { lastShareError = err(r); return -1 }
            }
            added
        } catch (e: Exception) {
            lastShareError = (e.javaClass.simpleName + ": " + (e.message ?: "")).take(160)
            -1
        }
    }

    private fun err(r: Resp): String {
        val m = try { JSONObject(r.body).getJSONObject("error").optString("message") } catch (e: Exception) { r.body }
        return "קוד ${r.code}: ${m.take(160)}"
    }

    // ---------- Stage 4: what is read from the screen ----------

    @Volatile private var namesCache: Pair<Long, Set<String>>? = null

    /** Names of all tickets (cached for two minutes). Empty when Firebase can't be read. */
    fun allTicketNames(c: Context): Set<String> {
        namesCache?.let { if (System.currentTimeMillis() - it.first < 120_000) return it.second }
        return try {
            val tok = token(c) ?: return emptySet()
            val q = JSONObject().put("structuredQuery", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "tickets")))
                .put("select", JSONObject().put("fields", JSONArray().put(JSONObject().put("fieldPath", "name"))))
                .put("limit", 1000))
            val r = http("POST", "$BASE:runQuery", q.toString(), tok)
            if (r.code !in 200..299) return emptySet()
            val out = HashSet<String>()
            val arr = JSONArray(r.body)
            for (i in 0 until arr.length()) {
                arr.getJSONObject(i).optJSONObject("document")?.optJSONObject("fields")
                    ?.optJSONObject("name")?.optString("stringValue")?.let { if (it.isNotBlank()) out.add(it) }
            }
            namesCache = System.currentTimeMillis() to out
            out
        } catch (e: Exception) { emptySet() }
    }

    fun flat(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** The texts already saved in a ticket, flattened, to skip what the notification already caught. */
    fun ticketTexts(c: Context, person: String): Set<String>? {
        return try {
            val tok = token(c) ?: return null
            val q = JSONObject().put("structuredQuery", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "messages")))
                .put("where", JSONObject().put("fieldFilter", JSONObject()
                    .put("field", JSONObject().put("fieldPath", "ticket")).put("op", "EQUAL")
                    .put("value", str(sha(person)))))
                .put("select", JSONObject().put("fields", JSONArray().put(JSONObject().put("fieldPath", "text"))))
                .put("limit", 2000))
            val r = http("POST", "$BASE:runQuery", q.toString(), tok)
            if (r.code !in 200..299) return null
            val out = HashSet<String>()
            val arr = JSONArray(r.body)
            for (i in 0 until arr.length()) {
                arr.getJSONObject(i).optJSONObject("document")?.optJSONObject("fields")
                    ?.optJSONObject("text")?.optString("stringValue")?.let { out.add(flat(it)) }
            }
            out
        } catch (e: Exception) { null }
    }

    /** Saves messages read from the screen into an existing ticket. Returns how many were saved, -1 on failure. */
    fun saveRead(c: Context, person: String, msgs: List<Shared>, source: String): Int {
        if (msgs.isEmpty()) return 0
        return try {
            val tok = token(c) ?: return -1
            val ticketId = sha(person)
            val writes = JSONArray()
            for (m in msgs.takeLast(200)) {
                val id = sha("screen|$person|${m.sender}|${m.text}|${m.at}")
                val f = JSONObject()
                    .put("sender", str(m.sender)).put("text", str(m.text.take(6000))).put("source", str(source))
                    .put("ticket", str(ticketId))
                    .put("receivedAt", JSONObject().put("timestampValue", ts(m.at)))
                writes.put(JSONObject().put("update", JSONObject().put("name", "$DB/messages/$id").put("fields", f)))
            }
            val last = msgs.maxByOrNull { it.at }!!
            writes.put(JSONObject()
                .put("update", JSONObject().put("name", "$DB/tickets/$ticketId").put("fields", JSONObject()
                    .put("lastText", str(last.text.take(2000)))
                    .put("updatedAt", JSONObject().put("timestampValue", ts(last.at)))))
                .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("lastText").put("updatedAt")))
                .put("currentDocument", JSONObject().put("exists", true))
                .put("updateTransforms", JSONArray().put(JSONObject()
                    .put("fieldPath", "count").put("increment", JSONObject().put("integerValue", msgs.takeLast(200).size.toString())))))
            val r = http("POST", "$BASE:commit", JSONObject().put("writes", writes).toString(), tok)
            if (r.code in 200..299) msgs.takeLast(200).size else -1
        } catch (e: Exception) { -1 }
    }

    data class Line(val sender: String, val text: String, val at: String, val source: String)

    /** All messages of a ticket, oldest first. Null when Firebase can't be read. */
    fun ticketMessages(c: Context, person: String): List<Line>? {
        return try {
            val tok = token(c) ?: return null
            val q = JSONObject().put("structuredQuery", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "messages")))
                .put("where", JSONObject().put("fieldFilter", JSONObject()
                    .put("field", JSONObject().put("fieldPath", "ticket")).put("op", "EQUAL")
                    .put("value", str(sha(person)))))
                .put("limit", 3000))
            val r = http("POST", "$BASE:runQuery", q.toString(), tok)
            if (r.code !in 200..299) return null
            val out = ArrayList<Line>()
            val arr = JSONArray(r.body)
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i).optJSONObject("document")?.optJSONObject("fields") ?: continue
                fun s(k: String) = f.optJSONObject(k)?.optString("stringValue") ?: ""
                out.add(Line(s("sender"), s("text"), f.optJSONObject("receivedAt")?.optString("timestampValue") ?: "", s("source")))
            }
            out.sortedBy { it.at }
        } catch (e: Exception) { null }
    }
}
