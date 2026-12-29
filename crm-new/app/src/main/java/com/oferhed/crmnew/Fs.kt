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
 * Talks to the new Firebase project (crm-ofer-new) over plain REST.
 * Security is not the API key (it is public by design) but the Firestore rules,
 * which allow only this phone's anonymous user.
 */
object Fs {
    // Two separate systems in one app. "legacy": the first phone, exactly as it always was (crm-ofer-new,
    // anonymous sign-in, nothing moved). "users": every new install (hamoked-users, Google sign-in,
    // each user in his own locked area users/{uid}, only invited emails get in).
    private const val LEGACY_KEY = "AIzaSyBGXNQSJtmD6WegUgV3v1wMOxIlntfwI8A"
    private const val LEGACY_PROJECT = "crm-ofer-new"
    const val USERS_KEY = "AIzaSyDPYxFDW47psdbo-Ya1Om4YYBzBTco7PpQ"
    const val USERS_PROJECT = "hamoked-users"
    /** The Google web client of hamoked-users: what Google sign-in on the phone asks a token for. */
    const val WEB_CLIENT = "721012539508-4lffo0gsdjnak7roe3261f3eajqadp6c.apps.googleusercontent.com"

    @Volatile private var modeCache: String? = null
    @Volatile private var uidCache: String = ""

    /** "legacy" for a phone that already had data before the new-user version, "users" for every new install. */
    fun mode(c: Context): String {
        modeCache?.let { return it }
        val p = prefs(c)
        var m = p.getString("mode", null)
        if (m == null) {
            m = if (p.getString("refresh", null) != null || !p.getString("uid", null).isNullOrEmpty()) "legacy" else "users"
            p.edit().putString("mode", m).apply()
        }
        modeCache = m; uidCache = p.getString("uid", "") ?: ""
        return m
    }
    fun isUsers(c: Context) = mode(c) == "users"
    /** In the users system: signed in with Google (and so has a place of his own). */
    fun signedIn(c: Context) = !isUsers(c) || !prefs(c).getString("refresh", null).isNullOrEmpty()
    fun email(c: Context): String = prefs(c).getString("email", "") ?: ""

    private val users get() = modeCache == "users"
    private val API_KEY get() = if (users) USERS_KEY else LEGACY_KEY
    private val PROJECT get() = if (users) USERS_PROJECT else LEGACY_PROJECT
    private val ROOT get() = "projects/$PROJECT/databases/(default)/documents"
    /** Where this user's documents live: the whole database in the old system, users/{uid} in the new one. */
    private val DB get() = if (users) "$ROOT/users/$uidCache" else ROOT
    private val BASE get() = "https://firestore.googleapis.com/v1/$DB"
    /** commit and batchGet work on the whole database, in both systems. */
    private val ROOTURL get() = "https://firestore.googleapis.com/v1/$ROOT"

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
        mode(c); People.load(c)
        val p = prefs(c)
        if (users && p.getString("refresh", null).isNullOrEmpty()) { lastStatus = "צריך להיכנס עם חשבון גוגל"; return null }
        val now = System.currentTimeMillis()
        val tok = p.getString("idToken", null)
        if (tok != null && now < p.getLong("exp", 0)) return tok
        val refresh = p.getString("refresh", null)
        fun renew(rt: String) = http("POST", "https://securetoken.googleapis.com/v1/token?key=$API_KEY", "grant_type=refresh_token&refresh_token=$rt", null, form = true)
        var r = if (refresh == null) {
            http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$API_KEY",
                JSONObject().put("returnSecureToken", true).toString(), null)
        } else renew(refresh)
        // the same user's second way in, kept when a Google account was linked; only if the first one is refused
        val second = p.getString("refresh2", null)
        if (refresh != null && r.code == 400 && !second.isNullOrEmpty() && second != refresh) {
            val r2 = renew(second)
            if (r2.code in 200..299 && JSONObject(r2.body).optString("user_id") == p.getString("uid", "")) r = r2
        }
        if (r.code !in 200..299) { lastStatus = "כניסה נכשלה (${r.code})"; return null }
        val j = JSONObject(r.body)
        val id = j.optString("idToken", j.optString("id_token"))
        val rt = j.optString("refreshToken", j.optString("refresh_token"))
        val u = j.optString("localId", j.optString("user_id"))
        val secs = j.optString("expiresIn", j.optString("expires_in", "3600")).toLongOrNull() ?: 3600
        if (u.isNotEmpty()) uidCache = u
        p.edit().putString("idToken", id).putString("refresh", rt).putString("uid", u)
            .putLong("exp", now + (secs - 120) * 1000).apply()
        return id
    }

    /** Google ID token -> a Firebase user in hamoked-users. Returns "" or what went wrong. */
    fun signInGoogle(c: Context, googleIdToken: String): String {
        mode(c)
        val body = JSONObject().put("postBody", "id_token=$googleIdToken&providerId=google.com")
            .put("requestUri", "http://localhost").put("returnIdpCredential", true).put("returnSecureToken", true)
        val r = http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=$USERS_KEY", body.toString(), null)
        if (r.code !in 200..299) return "הכניסה לא הצליחה (${r.code})"
        val j = JSONObject(r.body)
        val u = j.optString("localId"); uidCache = u
        prefs(c).edit().putString("idToken", j.optString("idToken")).putString("refresh", j.optString("refreshToken"))
            .putString("uid", u).putString("email", j.optString("email").lowercase())
            .putLong("exp", System.currentTimeMillis() + ((j.optString("expiresIn", "3600").toLongOrNull() ?: 3600) - 120) * 1000).apply()
        return ""
    }

    // ---------- the first system (crm-ofer-new) on another phone ----------

    /** The Google account that opens this system on a new phone ("" = none yet). */
    fun linkedMail(c: Context): String = prefs(c).getString("linkMail", "") ?: ""

    private fun idp(key: String, googleIdToken: String, current: String?): JSONObject? {
        val body = JSONObject().put("postBody", "id_token=$googleIdToken&providerId=google.com")
            .put("requestUri", "http://localhost").put("returnIdpCredential", true).put("returnSecureToken", true)
        if (current != null) body.put("idToken", current)
        val r = http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=$key", body.toString(), null)
        val j = try { JSONObject(r.body) } catch (e: Exception) { JSONObject() }
        val e = j.optJSONObject("error")?.optString("message") ?: j.optString("errorMessage")
        idpError = if (r.code in 200..299 && e.isEmpty()) "" else e.ifEmpty { "קוד ${r.code}" }
        return if (idpError.isEmpty()) j else null
    }
    @Volatile private var idpError = ""

    private fun idpText(): String = when {
        idpError.startsWith("OPERATION_NOT_ALLOWED") -> "הכניסה עם גוגל עוד לא הופעלה ב-Firebase של המערכת הזאת. צריך להפעיל אותה שם פעם אחת."
        idpError.startsWith("INVALID_IDP_RESPONSE") || idpError.startsWith("INVALID_CREDENTIAL") -> "ה-Firebase של המערכת הזאת עוד לא מקבל את הכניסה מהאפליקציה. צריך להוסיף שם את מזהה הלקוח, לפי ההוראות."
        idpError.startsWith("FEDERATED_USER_ID_ALREADY_LINKED") || idpError.startsWith("EMAIL_EXISTS") -> "חשבון הגוגל הזה כבר מחובר למשתמש אחר במערכת. אפשר לבחור חשבון גוגל אחר."
        else -> "החיבור לא הצליח: " + idpError.take(100)
    }

    /** Reads one ticket with this token: does the database let it in? null = could not check. */
    private fun opens(idToken: String): Boolean? = try {
        when (http("GET", "https://firestore.googleapis.com/v1/projects/$LEGACY_PROJECT/databases/(default)/documents/tickets?pageSize=1", null, idToken).code) {
            in 200..299 -> true; 401, 403 -> false; else -> null }
    } catch (e: Exception) { null }

    private fun keepSession(c: Context, j: JSONObject, extra: (android.content.SharedPreferences.Editor) -> Unit) {
        val e = prefs(c).edit().putString("idToken", j.getString("idToken")).putString("refresh", j.getString("refreshToken")).putString("uid", j.getString("localId"))
            .putLong("exp", System.currentTimeMillis() + ((j.optString("expiresIn", "3600").toLongOrNull() ?: 3600) - 120) * 1000)
        extra(e); e.commit()
        uidCache = j.getString("localId")
    }

    /**
     * On the phone that has the system: adds a Google account to the user it already is. The user, its id and all the
     * tickets stay as they are, and this phone keeps its own way in, so nothing here can lock it out.
     * Returns "" or what went wrong.
     */
    fun linkGoogle(c: Context, googleIdToken: String): String = try {
        if (isUsers(c)) "במערכת הזאת כבר נכנסים עם גוגל" else {
            val tok = token(c); val mine = uid(c)
            if (tok == null || mine.isEmpty()) "אין חיבור כרגע" else {
                val j = idp(LEGACY_KEY, googleIdToken, tok)
                when {
                    j == null -> idpText()
                    j.optString("localId") != mine -> "גוגל החזיר משתמש אחר, ולכן לא שיניתי כלום"
                    else -> {
                        // what this phone uses today stays; the new way in is only tried
                        val ok = opens(j.optString("idToken"))
                        prefs(c).edit().putString("linkMail", j.optString("email").lowercase()).putBoolean("linkOk", ok == true)
                            .putString("refresh2", j.optString("refreshToken")).commit()
                        when (ok) { true -> ""; false -> "החשבון חובר, אבל כללי האבטחה ב-Firebase לא נותנים לו לקרוא את הפניות. הטלפון הזה ממשיך לעבוד כרגיל."
                            null -> "החשבון חובר, אבל לא הצלחתי לבדוק אותו. כדאי ללחוץ שוב כשיש חיבור טוב." }
                    }
                }
            }
        }
    } catch (e: Exception) { "אין חיבור כרגע" }

    fun linkWorks(c: Context) = linkedMail(c).isNotEmpty() && prefs(c).getBoolean("linkOk", false)

    /** On a new phone: opens the first system with the Google account that was linked to it. Returns "" or what went wrong. */
    fun openExisting(c: Context, googleIdToken: String): String = try {
        val j = idp(LEGACY_KEY, googleIdToken, null)
        val none = "לחשבון הזה לא חוברה מערכת. מי שהוזמן לאפליקציה נכנס עם \"כניסה עם גוגל\", גם בטלפון חדש. הכפתור הזה מיועד רק למי שחיבר את החשבון בטלפון הישן: הגדרות, מעבר לטלפון חדש."
        if (j == null) idpText() else {
            val id = j.optString("idToken")
            if (j.optBoolean("isNewUser")) {
                // Google sign-in just made an empty user here. It is taken off at once, or the account could not be linked later.
                try { http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:delete?key=$LEGACY_KEY", JSONObject().put("idToken", id).toString(), null) } catch (_: Exception) {}
                none
            } else when (opens(id)) {
                null -> "אין חיבור כרגע. נסה שוב בעוד רגע."
                false -> none
                true -> {
                    keepSession(c, j) { e -> e.putString("mode", "legacy").putString("linkMail", j.optString("email").lowercase()).putBoolean("linkOk", true)
                        // the lists of departments were filled long ago: what the user deleted there does not come back
                        .putBoolean("seeded", true).putBoolean("seededV2", true).putBoolean("seededV3_" + SUB_V3.hashCode(), true) }
                    c.getSharedPreferences("crmnew_filter", Context.MODE_PRIVATE).edit().putBoolean("sweep23", true).apply()
                    modeCache = "legacy"; forgetAll()
                    ""
                }
            }
        }
    } catch (e: Exception) { "אין חיבור כרגע. נסה שוב בעוד רגע." }

    /** Is the signed-in email on the owner's invite list? null: could not check. */
    fun invited(c: Context): Boolean? {
        val tok = token(c) ?: return null
        val r = http("GET", "https://firestore.googleapis.com/v1/projects/$USERS_PROJECT/databases/(default)/documents/invites/${email(c)}", null, tok)
        return when (r.code) { in 200..299 -> true; 403, 404 -> false; else -> null }
    }

    fun signOut(c: Context) {
        prefs(c).edit().remove("idToken").remove("refresh").remove("uid").remove("email").remove("exp").apply()
        uidCache = ""; forgetAll()
    }

    fun sha(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)

    fun ts(ms: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date(ms))
    }

    fun str(v: String) = JSONObject().put("stringValue", v)


    // ---------- intake ----------

    /** Which app a message came from: a short kind for the ticket, a label for the message. */
    fun kindOf(pkg: String) = when (pkg) {
        Profile.GMAIL, Profile.OUTLOOK, "imap" -> "mail"
        "call", "callrec" -> "call"
        "manual", "voice" -> "note"
        else -> "wa"
    }

    fun labelOf(pkg: String) = when (pkg) {
        "com.whatsapp.w4b" -> "וואטסאפ עסקי"
        "com.whatsapp" -> "וואטסאפ"
        Profile.GMAIL -> "ג'ימייל"
        Profile.OUTLOOK -> "אאוטלוק"
        "imap" -> "מייל"
        "call" -> "שיחה"
        "callrec" -> "שיחה מוקלטת"
        "manual" -> "ידני"
        "voice" -> "פקודה קולית"
        else -> pkg
    }

    private const val QUEUE_MAX = 5000
    private val queueLock = Any()
    private val flushLock = Any()

    /**
     * Saves messages on the phone until Firebase accepts them. Only the phone's own storage is touched, so it never waits.
     * ticket: a ticket id to write to (a new ticket for the same person); empty = the person's ticket.
     * keep: the user opened this himself, so the app never archives the ticket by itself. phone: saved on the ticket too.
     */
    fun enqueue(c: Context, items: List<JSONObject>) {
        if (items.isEmpty()) return
        var left = 0
        synchronized(queueLock) {
            val arr = JSONArray(prefs(c).getString("queue", "[]"))
            items.forEach { arr.put(it) }
            val keep = JSONArray()
            for (i in maxOf(0, arr.length() - QUEUE_MAX) until arr.length()) keep.put(arr.get(i))
            prefs(c).edit().putString("queue", keep.toString()).commit()
            left = arr.length()
        }
        // long before anything is dropped the user hears about it, once a day
        if (left > QUEUE_MAX * 7 / 10 && System.currentTimeMillis() - prefs(c).getLong("queueWarned", 0) > 86_400_000L) {
            prefs(c).edit().putLong("queueWarned", System.currentTimeMillis()).apply()
            Notify.show(c, "הודעות מחכות בטלפון", "$left הודעות עוד לא נשמרו בענן. צריך לפתוח את האפליקציה כשיש אינטרנט.", 5801)
        }
    }

    fun item(sender: String, text: String, pkg: String, at: Long, ticket: String = "", prev: String = "", prevAbout: String = "",
             keep: Boolean = false, phone: String = "", mail: String = ""): JSONObject {
        val item = JSONObject().put("sender", sender).put("text", text).put("pkg", pkg).put("at", at)
            .put("id", sha("$pkg|$sender|$text|$at"))
        if (ticket.isNotEmpty()) item.put("ticket", ticket)
        if (prev.isNotEmpty()) item.put("prev", prev).put("prevAbout", prevAbout)
        if (keep) item.put("keep", true)
        if (phone.isNotEmpty()) item.put("phone", phone)
        if (mail.isNotEmpty()) item.put("mail", mail)
        return item
    }

    /** Queue a message, then try to send all. */
    fun add(c: Context, sender: String, text: String, pkg: String, at: Long, ticket: String = "", prev: String = "", prevAbout: String = "",
            keep: Boolean = false, phone: String = "") {
        enqueue(c, listOf(item(sender, text, pkg, at, ticket, prev, prevAbout, keep, phone)))
        flush(c)
    }

    fun pending(c: Context): Int = synchronized(queueLock) { JSONArray(prefs(c).getString("queue", "[]")).length() }

    /** Send queued messages. Each one: a new message document plus its person's ticket, in one write. */
    private const val NO_MAX = 5
    fun flush(c: Context) = synchronized(flushLock) {
        if (closing) return@synchronized
        val gone = HashSet<String>()
        var sent = 0
        var failed = false
        val refused = HashMap<String, Int>()
        try {
            val arr = synchronized(queueLock) { JSONArray(prefs(c).getString("queue", "[]")) }
            if (arr.length() == 0) return@synchronized
            val tok = token(c) ?: return@synchronized
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                // refused for good a few times: it stays on the phone, the user was told, and it is tried once a day
                if (m.optInt("no") >= NO_MAX && System.currentTimeMillis() - m.optLong("noAt") < 86_400_000L) continue
                val code = commit(c, tok, m)
                if (code in 400..499 && code !in setOf(401, 403, 408, 409, 429)) refused[m.optString("id")] = m.optInt("no") + 1
                if (code in 200..299) { sent++; gone.add(m.optString("id")) } else if (code == 409) gone.add(m.optString("id"))
            }
        } catch (e: Exception) { failed = true
        } finally {
            // only what was accepted leaves the phone; what was added meanwhile stays
            if (gone.isNotEmpty()) synchronized(queueLock) {
                val now = JSONArray(prefs(c).getString("queue", "[]")); val left = JSONArray()
                for (i in 0 until now.length()) if (now.getJSONObject(i).optString("id") !in gone) left.put(now.get(i))
                prefs(c).edit().putString("queue", left.toString()).commit()
            }
        }
        if (refused.isNotEmpty()) synchronized(queueLock) {
            val now = JSONArray(prefs(c).getString("queue", "[]"))
            for (i in 0 until now.length()) now.getJSONObject(i).let { x -> refused[x.optString("id")]?.let { x.put("no", it).put("noAt", System.currentTimeMillis()) } }
            prefs(c).edit().putString("queue", now.toString()).commit()
        }
        refused.count { it.value == NO_MAX }.let { if (it > 0) Notify.show(c, "הודעה לא נשמרת בענן", "גוגל לא מקבל $it הודעות. הן שמורות בטלפון, ואין למחוק את האפליקציה. כדאי לשלוח צילום מסך של ההתראה הזאת.", 5803) }
        val left = pending(c)
        lastStatus = when {
            failed -> "אין חיבור כרגע, ההודעות שמורות בטלפון"
            left == 0 -> "נשלח ל-Firebase ($sent)"
            else -> "ממתינות $left (לא התקבל עדיין)"
        }
    }

    // ---------- statuses ----------

    val STATUSES = listOf("new" to "חדשות", "work" to "בטיפול", "dept" to "אצל מחלקה", "res" to "מחכה לתושב", "closed" to "סגורות")
    val ONE = mapOf("new" to "חדשה", "work" to "בטיפול", "dept" to "אצל מחלקה", "res" to "מחכה לתושב", "closed" to "סגורה")

    /** Older versions saved "חדשה". */
    fun normStatus(s: String) = when (s) { "", "חדשה" -> "new"; else -> if (STATUSES.any { it.first == s }) s else "new" }

    private fun no() = JSONObject().put("booleanValue", false)
    private fun hhmm(ms: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

    /** The ticket's current status, or null when there is no such ticket. */
    private fun statusOf(tok: String, id: String): String? {
        val r = http("GET", "$BASE/tickets/$id?mask.fieldPaths=status", null, tok)
        if (r.code == 404) return null
        if (r.code !in 200..299) throw RuntimeException("read ${r.code}")
        return normStatus(JSONObject(r.body).optJSONObject("fields")?.optJSONObject("status")?.optString("stringValue") ?: "")
    }

    private fun commit(c: Context, tok: String, m: JSONObject): Int {
        val sender = m.getString("sender")
        val text = m.getString("text")
        val at = m.getLong("at")
        val pkg = m.getString("pkg")
        val source = labelOf(pkg)
        // the list of tickets can't be read now: the message waits, so it never opens a second ticket for the same person
        val ticketId = m.optString("ticket").ifEmpty { idOrNull(c, sender) ?: return 503 }
        val old = statusOf(tok, ticketId)
        // a new message: a closed ticket opens again; a ticket waiting on the resident goes back to work
        val (status, note) = when (old) {
            null -> "new" to ""
            "closed" -> "new" to "נפתחה שוב כי הגיעה הודעה חדשה ב-${hhmm(at)}"
            "res" -> "work" to "חזרה ל\"בטיפול\" כי התושב ענה ב-${hhmm(at)}"
            else -> old to ""
        }
        val msgFields = JSONObject()
            .put("sender", str(sender)).put("text", str(text)).put("source", str(source))
            .put("ticket", str(ticketId))
            .put("receivedAt", JSONObject().put("timestampValue", ts(at)))
        val ticketFields = JSONObject()
            .put("lastText", str(text.take(2000))).put("source", str(source)).put("status", str(status))
            .put("updatedAt", JSONObject().put("timestampValue", ts(at)))
        val mask = JSONArray().put("lastText").put("source").put("status").put("updatedAt")
        if (old == null) { ticketFields.put("name", str(sender)); mask.put("name") }
        if (old == null && m.optString("prev").isNotEmpty()) {
            ticketFields.put("prev", str(m.getString("prev"))).put("prevAbout", str(m.optString("prevAbout"))); mask.put("prev").put("prevAbout")
        }
        if (note.isNotEmpty()) { ticketFields.put("note", str(note)); mask.put("note") }
        // a ticket that opens again comes back from the archive to the main list
        if (old == "closed") { ticketFields.put("archived", no()).put("autoArch", no()); mask.put("archived").put("autoArch") }
        if (m.optString("mail").isNotEmpty()) { ticketFields.put("mail", str(m.getString("mail"))); mask.put("mail") }
        // which of the two WhatsApp apps he writes in: the button opens the chat there, also after a mail or a call
        if (pkg in WaListener.PACKAGES) { ticketFields.put("waPkg", str(pkg)); mask.put("waPkg") }
        if (m.optString("phone").isNotEmpty()) { ticketFields.put("phone", str(m.getString("phone"))); mask.put("phone") }
        val writes = JSONArray()
            .put(JSONObject()
                .put("update", JSONObject().put("name", "$DB/messages/${m.getString("id")}").put("fields", msgFields))
                .put("currentDocument", JSONObject().put("exists", false)))
            .put(JSONObject()
                .put("update", JSONObject().put("name", "$DB/tickets/$ticketId").put("fields", ticketFields))
                .put("updateMask", JSONObject().put("fieldPaths", mask))
                .put("updateTransforms", JSONArray()
                    .put(JSONObject().put("fieldPath", "count").put("increment", JSONObject().put("integerValue", "1")))
                    .put(JSONObject().put("fieldPath", "srcs").put("appendMissingElements",
                        JSONObject().put("values", JSONArray().put(str(kindOf(pkg))))))))
        val log = if (note.isEmpty()) emptyList() else listOf(logWrite(ticketId, sha("auto|${m.getString("id")}"), "status", "סטטוס: ${ONE[old]} ← ${ONE[status]} ($note)", at))
        val r = commitWith(writes, log, tok)
        if (r.code in 200..299 || r.code == 409 || r.body.contains("FAILED_PRECONDITION")) {
            if (m.optBoolean("keep")) Archive.protect(c, ticketId)
        }
        if (r.code in 200..299) {
            if (old == "closed") Archive.reopened(c, ticketId)
            touch(ticketId, if (m.has("ticket")) null else sender, status, m.optString("phone"), ts(at), m.optString("mail"))
            if (note.isNotEmpty() || !Words.isNoise(text) && Later.WAITS !in text) Journal.mark(c, ticketId)
            if (kindOf(pkg) == "wa") Journal.extend(c, ticketId) else if (kindOf(pkg) == "mail") Said.keepSubject(c, text, ticketId)
        }
        if (r.code == 403) lastStatus = "Firebase עדיין סגור לטלפון הזה"
        if (r.code == 409 || (r.code == 400 && r.body.contains("FAILED_PRECONDITION"))) return 409
        return r.code
    }

    // ---------- tickets ----------

    data class Ticket(
        val id: String, val name: String, val lastText: String, val source: String, val count: Long, val updated: String,
        val status: String, val div: String, val dep: String, val summary: String, val urgent: Boolean,
        val phone: String, val aliases: List<String>, val note: String, val sumCount: Long, val srcs: List<String>,
        val manual: Boolean, val calls: Long, val solved: Boolean = false,
        /** A new matter of someone who had a ticket before: that ticket's id and what it was about. */
        val prev: String = "", val prevAbout: String = "",
        /** Hidden from the main list. Never deleted: the Sheet keeps every ticket. */
        val archived: Boolean = false, val closeReason: String = "",
        /** Moved to the archive by the app itself (friendly chat, family), not yet looked at by the user. */
        val autoArch: Boolean = false,
        /** "מצב עכשיו": where the ticket stands, written by the AI from the journal, or by the user (then the AI leaves it alone). */
        val now: String = "", val nowAt: Long = 0, val nowManual: Boolean = false,
        /** When it went to a department, and to whom there (for the reminder). 0 = from before this was kept. */
        val deptAt: Long = 0, val deptId: String = "", val deptName: String = "", val deptWho: String = "", val deptPhone: String = "",
        /** His mail address, and the WhatsApp app he writes in (from version 59 on). */
        val mail: String = "", val waPkg: String = "",
        /** When the ticket was made (0 = not known), and the shared hazard it was linked to by the user. */
        val opened: Long = 0, val hazard: String = ""
    ) {
        /** Opens in WhatsApp Business unless he is known to write in the regular one. */
        val business get() = if (waPkg.isNotEmpty()) waPkg != "com.whatsapp" else !source.contains("וואטסאפ") || source.contains("עסקי") || source.contains("מהמסך")

        /** Hours since anything moved on this ticket. */
        fun hours(): Long = try {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US); f.timeZone = TimeZone.getTimeZone("UTC")
            (System.currentTimeMillis() - f.parse(updated.take(19))!!.time) / 3_600_000L
        } catch (e: Exception) { 0 }
        val stale get() = status != "closed" && hours() >= 24 * 7
    }

    private fun parseTicket(d: JSONObject): Ticket {
        val f = d.optJSONObject("fields") ?: JSONObject()
        fun s(k: String) = f.optJSONObject(k)?.optString("stringValue") ?: ""
        fun n(k: String) = f.optJSONObject(k)?.optString("integerValue")?.toLongOrNull() ?: 0
        fun b(k: String) = f.optJSONObject(k)?.optBoolean("booleanValue") ?: false
        fun arr(k: String): List<String> {
            val a = f.optJSONObject(k)?.optJSONObject("arrayValue")?.optJSONArray("values") ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.getJSONObject(it).optString("stringValue").takeIf { v -> v.isNotEmpty() } }
        }
        return Ticket(d.getString("name").substringAfterLast('/'), s("name"), s("lastText").substringBefore("\n[תמלול]").substringBefore("\n[הקלטה]"), s("source"), n("count"),
            f.optJSONObject("updatedAt")?.optString("timestampValue") ?: "", normStatus(s("status")), s("div"), s("dep"),
            s("summary"), b("urgent"), s("phone"), arr("aliases"), s("note"), n("sumCount"), arr("srcs"), b("divManual"), n("calls"), b("solved"), s("prev"), s("prevAbout"), b("archived"), s("closeReason"), b("autoArch"), s("now"), n("nowAt"), b("nowManual"),
            n("deptAt"), s("deptId"), s("deptName"), s("deptWho"), s("deptPhone"), s("mail"), s("waPkg"),
            d.optString("createTime").takeIf { it.isNotEmpty() }?.let { Archive.millis(it) } ?: 0L, s("hazard"))
    }

    // The list is read whole once an hour. In between only the tickets this app itself changed are read again,
    // so an open screen and the sheet's sync hardly use the daily free quota.
    private const val LIST_LIVE = 60 * 60_000L
    private val listLock = Any()
    private var listAt = 0L
    private var list: List<Ticket>? = null
    /** Tickets that changed since they were last read, each with the change's number. */
    private val dirty = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val changes = java.util.concurrent.atomic.AtomicLong()

    /** This ticket changed: it is read again the next time the list is asked for. [name]: also keeps the index of names right. */
    private fun touch(id: String, name: String? = null, status: String? = null, phone: String? = null, updated: String = "", mail: String = "") {
        dirty[id] = changes.incrementAndGet()
        val now = index ?: return
        val map = HashMap(now.second)
        val old = map.values.firstOrNull { it.id == id }
        if (old == null && (name == null || status == null)) { index = null; return }
        val x = Idx(id, old?.name ?: name!!, status ?: old!!.status, phone?.takeIf { it.isNotEmpty() } ?: old?.phone ?: "", updated.ifEmpty { old?.updated ?: "" }, mail.ifEmpty { old?.mail ?: "" }, old?.names ?: emptyList())
        for (k in map.filterValues { it.id == id }.keys) map[k] = x
        if (name != null) map[WaListener.clean(name)] = x
        // a ticket that closed may leave another open ticket of the same person behind it: then the names are read again
        val behind = status == "closed" && (list?.any { it.id != id && it.status != "closed" && WaListener.clean(it.name) == WaListener.clean(x.name) } ?: true)
        index = if (behind) null else now.first to map
    }

    /** Tickets, the latest first. Null when Firebase can't be read. [whole]: read everything again now. */
    fun tickets(c: Context, whole: Boolean = false): List<Ticket>? = synchronized(listLock) {
        val have = list
        if (whole || have == null || System.currentTimeMillis() - listAt > LIST_LIVE || dirty.size > 150) {
            val before = HashMap(dirty)
            val t = page(c, 600, 0) ?: return@synchronized null
            for ((k, v) in before) dirty.remove(k, v)
            list = t; listAt = System.currentTimeMillis()
            return@synchronized t
        }
        if (dirty.isEmpty()) return@synchronized have
        try {
            val before = HashMap(dirty)
            val tok = token(c) ?: return@synchronized null
            val names = JSONArray(); before.keys.forEach { names.put("$DB/tickets/$it") }
            val r = http("POST", "$ROOTURL:batchGet", JSONObject().put("documents", names).toString(), tok)
            if (r.code !in 200..299) { if (r.code == 403) refused = true; if (r.code == 403 || r.code == 400) list = null; return@synchronized null }
            val arr = JSONArray(r.body); val fresh = ArrayList<Ticket>()
            for (i in 0 until arr.length()) arr.getJSONObject(i).optJSONObject("found")?.let { fresh.add(parseTicket(it)) }
            val out = (have.filter { it.id !in before } + fresh).sortedByDescending { it.updated }
            for ((k, v) in before) dirty.remove(k, v)
            list = out
            out
        } catch (e: Exception) { null }
    }

    /** Another account: nothing that was read before belongs to it. */
    private fun forgetAll() = synchronized(listLock) { list = null; listAt = 0; dirty.clear(); index = null; tasksRead = null; followRead = null }

    /** One page of tickets, the latest first. */
    private fun page(c: Context, limit: Int, offset: Int): List<Ticket>? {
        return try {
            val tok = token(c) ?: return null
            val sq = JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "tickets")))
                .put("orderBy", JSONArray().put(JSONObject()
                    .put("field", JSONObject().put("fieldPath", "updatedAt")).put("direction", "DESCENDING")))
                .put("limit", limit)
            if (offset > 0) sq.put("offset", offset)
            val r = http("POST", "$BASE:runQuery", JSONObject().put("structuredQuery", sq).toString(), tok)
            if (r.code == 403) { refused = true; lastStatus = if (users) "אין גישה לפניות" else "Firebase עדיין סגור לטלפון הזה"; return null }
            if (r.code !in 200..299) return null
            val out = mutableListOf<Ticket>()
            val arr = JSONArray(r.body)
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i).optJSONObject("document") ?: continue
                out.add(parseTicket(d))
            }
            out
        } catch (e: Exception) { null }
    }

    /** Every ticket ever kept, the latest first (for the archive, a person's history and reports). Null when Firebase can't be read. */
    fun allTickets(c: Context): List<Ticket>? {
        val out = mutableListOf<Ticket>()
        var off = 0
        while (off < 20000) {
            val p = page(c, 500, off) ?: return if (off == 0) null else out
            out.addAll(p)
            if (p.size < 500) break
            off += 500
        }
        return out
    }

    fun ticket(c: Context, id: String): Ticket? = try {
        val tok = token(c)
        val r = if (tok == null) null else http("GET", "$BASE/tickets/$id", null, tok)
        if (r != null && r.code in 200..299) parseTicket(JSONObject(r.body)) else null
    } catch (e: Exception) { null }

    /** False only when Firebase says there is no such ticket (merged into another). */
    fun exists(c: Context, id: String): Boolean = try {
        val tok = token(c)
        tok == null || http("GET", "$BASE/tickets/$id?mask.fieldPaths=status", null, tok).code != 404
    } catch (e: Exception) { true }

    /** Changes some fields of a ticket. Values: String, Boolean, Long/Int. Setting "status" also counts as movement. */
    fun updateTicket(c: Context, id: String, given: Map<String, Any>, mark: Boolean = true): Boolean = try {
        val tok = token(c) ?: throw RuntimeException()
        val lines = changeLines(c, id, given)
        val values = HashMap(given)
        val to = given["status"]?.toString()
        // open again, from wherever: out of the archive
        if (to != null && to != "closed") { values.putIfAbsent("archived", false); values.putIfAbsent("autoArch", false) }
        // with a department from now on: the days until the reminder are counted from here
        if (to == "dept" && "deptAt" !in given) { values["deptAt"] = System.currentTimeMillis(); for (k in listOf("deptId", "deptName", "deptWho", "deptPhone")) values[k] = "" }
        val fields = JSONObject(); val mask = JSONArray()
        for ((k, v) in values) {
            fields.put(k, when (v) {
                is Boolean -> JSONObject().put("booleanValue", v)
                is Int, is Long -> JSONObject().put("integerValue", v.toString())
                else -> str(v.toString())
            }); mask.put(k)
        }
        if (values.containsKey("status")) {
            fields.put("updatedAt", JSONObject().put("timestampValue", ts(System.currentTimeMillis()))); mask.put("updatedAt")
        }
        val w = JSONObject()
            .put("update", JSONObject().put("name", "$DB/tickets/$id").put("fields", fields))
            .put("updateMask", JSONObject().put("fieldPaths", mask))
            .put("currentDocument", JSONObject().put("exists", true))
        val writes = JSONArray().put(w)
        val ok = commitWith(writes, lines.map { (kind, line) -> logWrite(id, newId(), kind, line, System.currentTimeMillis()) }, tok).code in 200..299
        if (ok) {
            touch(id, null, to, given["phone"]?.toString(), mail = given["mail"]?.toString().orEmpty())
            if (to != null && to != "closed") Archive.reopened(c, id)
            if (to == "closed") { Journal.nowDone(c, id); Auto.hideNote(c, id); Auto.forget(c, id) }
            else if (lines.isNotEmpty() && mark) Journal.mark(c, id)
        }
        ok
    } catch (e: Exception) { false }

    // ---------- the journal of a ticket ----------
    // A journal line is a document next to the ticket's messages, with the source "יומן". Lines are only added;
    // the user can reword a line the AI wrote, and it then stays as he wrote it.

    const val LOG = "יומן"

    private fun logFields(ticket: String, kind: String, text: String, at: Long, ai: Boolean, edited: Boolean, ref: String) = JSONObject()
        .put("sender", str(LOG)).put("source", str(LOG)).put("ticket", str(ticket)).put("kind", str(kind)).put("text", str(text.take(3000)))
        .put("ai", JSONObject().put("booleanValue", ai)).put("edited", JSONObject().put("booleanValue", edited)).put("ref", str(ref))
        .put("receivedAt", JSONObject().put("timestampValue", ts(at)))

    private fun logWrite(ticket: String, id: String, kind: String, text: String, at: Long, ai: Boolean = false, edited: Boolean = false, ref: String = "") =
        JSONObject().put("update", JSONObject().put("name", "$DB/messages/$id").put("fields", logFields(ticket, kind, text, at, ai, edited, ref)))

    /** A change together with its journal lines. If Firebase refuses the lines (its rules), the change itself still goes in. */
    private fun commitWith(writes: JSONArray, log: List<JSONObject>, tok: String): Resp {
        fun go(a: JSONArray) = http("POST", "$ROOTURL:commit", JSONObject().put("writes", a).toString(), tok)
        if (log.isEmpty()) return go(writes)
        val both = JSONArray(); for (i in 0 until writes.length()) both.put(writes.get(i)); log.forEach { both.put(it) }
        val r = go(both)
        return if (r.code == 403) go(writes) else r
    }

    /** Adds a line. [onlyNew]: a line with this id that is already there is left as it is (also counts as done). */
    fun putLog(c: Context, ticket: String, id: String, kind: String, text: String, at: Long, ai: Boolean = false, edited: Boolean = false, ref: String = "", onlyNew: Boolean = false): Boolean = try {
        val tok = token(c) ?: throw RuntimeException()
        val w = logWrite(ticket, id, kind, text, at, ai, edited, ref)
        if (onlyNew) w.put("currentDocument", JSONObject().put("exists", false))
        val r = http("POST", "$ROOTURL:commit", JSONObject().put("writes", JSONArray().put(w)).toString(), tok)
        r.code in 200..299 || (onlyNew && (r.code == 409 || r.body.contains("FAILED_PRECONDITION")))
    } catch (e: Exception) { false }

    private fun place(div: String, dep: String) = if (div.isBlank()) "בלי מחלקה" else div + (if (dep.isBlank()) "" else " · $dep")

    /** What the journal says about this change: old status and new one, old department and new one. */
    private fun changeLines(c: Context, id: String, v: Map<String, Any>): List<Pair<String, String>> {
        if (listOf("status", "div", "dep").none { it in v }) return emptyList()
        val old = ticket(c, id) ?: return emptyList()
        val out = ArrayList<Pair<String, String>>()
        val st = v["status"]?.toString()
        if (st != null && st != old.status) {
            val why = v["note"]?.toString().orEmpty().takeIf { n -> n.isNotBlank() && listOf("שינית", "סומנה", "הועברה ל").none { n.startsWith(it) } }
            out.add("status" to "סטטוס: ${ONE[old.status]} ← ${ONE[st] ?: st}" + (if (why != null) " ($why)" else ""))
        }
        if ("div" in v || "dep" in v) {
            val a = place(old.div, old.dep); val b = place((v["div"] ?: old.div).toString(), (v["dep"] ?: old.dep).toString())
            if (a != b) out.add("dept" to "מחלקה: $a ← $b" + (if ("divManual" in v) "" else " (סיווג של ה-AI)"))
        }
        return out
    }

    /**
     * Writes "מצב עכשיו" from the AI. Never over the user's own words: the ticket is read again and the write
     * goes in only if nothing changed on it in between. Returns false when it should be tried again.
     */
    fun setNow(c: Context, id: String, text: String): Boolean = try {
        val tok = token(c) ?: throw RuntimeException()
        val g = http("GET", "$BASE/tickets/$id", null, tok)
        if (g.code == 404) true else if (g.code !in 200..299) false else {
            val d = JSONObject(g.body)
            if (parseTicket(d).nowManual) true else {
                val w = JSONObject().put("update", JSONObject().put("name", "$DB/tickets/$id").put("fields", JSONObject()
                        .put("now", str(text.take(400))).put("nowAt", JSONObject().put("integerValue", System.currentTimeMillis().toString()))))
                    .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("now").put("nowAt")))
                    .put("currentDocument", JSONObject().put("updateTime", d.getString("updateTime")))
                (http("POST", "$ROOTURL:commit", JSONObject().put("writes", JSONArray().put(w)).toString(), tok).code in 200..299).also { if (it) touch(id) }
            }
        }
    } catch (e: Exception) { false }

    // ---------- undo ----------

    /** A ticket's stored fields exactly as they are now (null: no such ticket or no connection). */
    fun rawTicket(c: Context, id: String): JSONObject? = try {
        val tok = token(c) ?: throw RuntimeException()
        val r = http("GET", "$BASE/tickets/$id", null, tok)
        if (r.code in 200..299) JSONObject(r.body).optJSONObject("fields") ?: JSONObject() else null
    } catch (e: Exception) { null }

    /** Writes a ticket back with exactly these fields (creates it again if it was merged away). */
    fun putRaw(c: Context, id: String, fields: JSONObject): Boolean = try {
        val tok = token(c) ?: throw RuntimeException()
        val w = JSONObject().put("update", JSONObject().put("name", "$DB/tickets/$id").put("fields", fields))
        val ok = http("POST", "$ROOTURL:commit", JSONObject().put("writes", JSONArray().put(w)).toString(), tok).code in 200..299
        if (ok) { touch(id); dropIndex() }
        ok
    } catch (e: Exception) { false }

    /** Writes only these fields of a ticket; null takes a field out. The rest of it stays as it is now. */
    fun putFields(c: Context, id: String, v: Map<String, Any?>): Boolean = try {
        val tok = token(c) ?: throw RuntimeException()
        val f = JSONObject(); v.forEach { (k, x) -> if (x != null) f.put(k, x) }
        val w = JSONObject().put("update", JSONObject().put("name", "$DB/tickets/$id").put("fields", f)).put("updateMask", JSONObject().put("fieldPaths", JSONArray(v.keys.toList()))).put("currentDocument", JSONObject().put("exists", true))
        val ok = v.isEmpty() || http("POST", "$ROOTURL:commit", JSONObject().put("writes", JSONArray().put(w)).toString(), tok).code in 200..299
        if (ok) { touch(id); dropIndex() }
        ok
    } catch (e: Exception) { false }

    /** The message documents of a ticket (full names). */
    fun messageNames(c: Context, ticketId: String): List<String>? = try {
        val tok = token(c) ?: throw RuntimeException()
        val q = JSONObject().put("structuredQuery", JSONObject()
            .put("from", JSONArray().put(JSONObject().put("collectionId", "messages")))
            .put("where", JSONObject().put("fieldFilter", JSONObject()
                .put("field", JSONObject().put("fieldPath", "ticket")).put("op", "EQUAL").put("value", str(ticketId))))
            .put("select", JSONObject().put("fields", JSONArray().put(JSONObject().put("fieldPath", "ticket"))))
            .put("limit", 5000))
        val r = http("POST", "$BASE:runQuery", q.toString(), tok)
        if (r.code !in 200..299) throw RuntimeException()
        val arr = JSONArray(r.body)
        (0 until arr.length()).mapNotNull { arr.getJSONObject(it).optJSONObject("document")?.optString("name") }
    } catch (e: Exception) { null }

    /** Points these messages at another ticket. */
    fun moveMessages(c: Context, names: List<String>, toId: String): Boolean = try {
        val tok = token(c) ?: throw RuntimeException()
        for (chunk in names.chunked(200)) {
            val writes = JSONArray()
            for (n in chunk) writes.put(JSONObject()
                .put("update", JSONObject().put("name", n).put("fields", JSONObject().put("ticket", str(toId))))
                .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("ticket"))))
            if (http("POST", "$ROOTURL:commit", JSONObject().put("writes", writes).toString(), tok).code !in 200..299) throw RuntimeException()
        }
        true
    } catch (e: Exception) { false }

    // ---------- who a name belongs to ----------

    data class Idx(val id: String, val name: String, val status: String, val phone: String, val updated: String = "", val mail: String = "", val names: List<String> = emptyList())

    @Volatile private var index: Pair<Long, Map<String, Idx>>? = null
    fun dropIndex() { index = null }
    /** The names that were read last, without asking the network. */
    fun peekIndex(): Map<String, Idx>? = index?.second

    fun index(c: Context): Map<String, Idx> = indexOrNull(c) ?: emptyMap()

    /** Every name and alias of every ticket (cached for half an hour, kept right by the app's own changes). Null when Firebase can't be read. */
    fun indexOrNull(c: Context): Map<String, Idx>? {
        index?.let { if (System.currentTimeMillis() - it.first < 30 * 60_000) return it.second }
        return try {
            val tok = token(c) ?: return null
            val sel = JSONArray()
            for (k in listOf("name", "aliases", "status", "phone", "updatedAt", "mail")) sel.put(JSONObject().put("fieldPath", k))
            val q = JSONObject().put("structuredQuery", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "tickets")))
                .put("select", JSONObject().put("fields", sel)).put("limit", 2000))
            val r = http("POST", "$BASE:runQuery", q.toString(), tok)
            if (r.code !in 200..299) return null
            val out = HashMap<String, Idx>()
            val arr = JSONArray(r.body)
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i).optJSONObject("document") ?: continue
                val t = parseTicket(d)
                val x = Idx(t.id, t.name, t.status, t.phone, t.updated, t.mail, t.aliases)
                // one person can have several tickets (a new matter after one was closed):
                // the open one wins, and among equals the newest
                fun put(k: String) {
                    val o = out[k]
                    val better = o == null || (o.status == "closed" && x.status != "closed") ||
                        ((o.status == "closed") == (x.status == "closed") && x.updated > o.updated)
                    if (better) out[k] = x
                }
                if (t.name.isNotBlank()) put(WaListener.clean(t.name))
                for (a in t.aliases) put(WaListener.clean(a))
            }
            index = System.currentTimeMillis() to out
            out
        } catch (e: Exception) { null }
    }

    /** The ticket a sender's messages go to: a ticket named so, or merged under another name; else a new one. */
    fun idFor(c: Context, sender: String): String = index(c)[WaListener.clean(sender)]?.id ?: sha(sender)
    /** The same, or null when the tickets can't be read now and it is not known whether this person has one. */
    private fun idOrNull(c: Context, sender: String): String? = indexOrNull(c)?.let { it[WaListener.clean(sender)]?.id ?: sha(sender) }

    fun allTicketNames(c: Context): Set<String> = index(c).keys

    fun hasTicket(c: Context, sender: String) = index(c).containsKey(WaListener.clean(sender))

    /** An open ticket (not closed) of this caller: by number first, then by name. */
    fun openTicketOf(c: Context, caller: String, hint: String = ""): Idx? = Who.find(c, caller, hint).ticket?.takeIf { it.status != "closed" }

    /** The ticket of a person takes another name; the old one stays as an alias. */
    fun rename(c: Context, id: String, name: String, old: String): Boolean = try {
        val tok = token(c) ?: throw RuntimeException()
        val w = JSONObject()
            .put("update", JSONObject().put("name", "$DB/tickets/$id").put("fields", JSONObject().put("name", str(name))))
            .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("name")))
            .put("currentDocument", JSONObject().put("exists", true))
            .put("updateTransforms", JSONArray().put(JSONObject().put("fieldPath", "aliases").put("appendMissingElements", JSONObject().put("values", JSONArray().put(str(old))))))
        val ok = commitWith(JSONArray().put(w), listOf(logWrite(id, newId(), "note", "השם בפנייה שונה: $old ← $name", System.currentTimeMillis())), tok).code in 200..299
        if (ok) { touch(id); dropIndex() }
        ok
    } catch (e: Exception) { false }

    // ---------- Stage 2: departments ----------

    data class Dept(
        val id: String, val name: String, val contact: String, val phone: String,
        val days: Int, val auto: Boolean, val order: Int,
        val contacts: List<Pair<String, String>> = if (contact.isBlank() && phone.isBlank()) emptyList() else listOf(contact to phone),
        /** Empty = a division (אגף). Otherwise the id of the division this department sits under. */
        val parent: String = "",
        /** What this department handles, in the user's words, for the AI ("עצים, גיזום, השקיה"). */
        val about: String = ""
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
        .put("name", str(d.name)).put("parent", str(d.parent)).put("about", str(d.about))
        // the first contact stays in contact/phone too, for anything that reads only one
        .put("contact", str(d.contacts.firstOrNull()?.first ?: "")).put("phone", str(d.contacts.firstOrNull()?.second ?: ""))
        .put("contacts", JSONObject().put("arrayValue", JSONObject().put("values", JSONArray().apply {
            d.contacts.forEach { (n, p) -> put(JSONObject().put("mapValue", JSONObject().put("fields", JSONObject().put("name", str(n)).put("phone", str(p))))) }
        })))
        .put("days", JSONObject().put("integerValue", d.days.toString()))
        .put("auto", JSONObject().put("booleanValue", d.auto))
        .put("order", JSONObject().put("integerValue", d.order.toString()))

    fun newId(): String = sha(System.nanoTime().toString() + Math.random())

    // ---------- what a user's next phone has to know (invited users only) ----------

    /** "city", "empty", or "" before the user chose. */
    fun deptPick(c: Context): String = prefs(c).getString("deptPick", "") ?: ""
    fun pickDepts(c: Context, v: String) = prefs(c).edit().putString("deptPick", v).commit()
    /** The list was made once; a later choice changes nothing. */
    fun deptsMade(c: Context) = prefs(c).getBoolean("seeded", false)

    /** A few lines kept beside the user's tickets, so another phone does not fill the departments again or make a second sheet. */
    fun saveCloud(c: Context, v: Map<String, String>): Boolean = try {
        val tok = token(c)
        if (!users || tok == null) false else {
            val f = JSONObject(); val mask = JSONArray(); v.forEach { (k, s) -> f.put(k, str(s)); mask.put(k) }
            http("POST", "$ROOTURL:commit", JSONObject().put("writes", JSONArray().put(JSONObject().put("update", JSONObject().put("name", "$DB/settings/app").put("fields", f))
                .put("updateMask", JSONObject().put("fieldPaths", mask)))).toString(), tok).code in 200..299
        }
    } catch (e: Exception) { false }

    /** Reads those lines after a sign-in. False: could not check. */
    fun loadCloud(c: Context): Boolean = try {
        val tok = token(c)
        if (!users || tok == null) false else {
            val r = http("GET", "$BASE/settings/app", null, tok)
            if (r.code in 200..299) {
                val f = JSONObject(r.body).optJSONObject("fields") ?: JSONObject()
                fun s(k: String) = f.optJSONObject(k)?.optString("stringValue").orEmpty()
                if (s("departments").isNotEmpty()) prefs(c).edit().putString("deptPick", s("departments")).putBoolean("seeded", true).commit()
                if (s("sheet").isNotEmpty()) UserSheet.known(c, s("sheet"), s("sheetUrl"))
            }
            r.code in 200..299 || r.code == 404
        }
    } catch (e: Exception) { false }

    /** True when the server refused this user's own place: he may have been taken off the list of the invited. */
    @Volatile var refused = false
    @Volatile private var closing = false

    /**
     * Deletes every document of an invited user, and his sign-in. Only under users/{uid}: the first system never gets here.
     * True when a last look found nothing left.
     */
    fun deleteMine(c: Context): Boolean {
        if (!isUsers(c)) return false
        closing = true
        try {
            val tok = token(c) ?: return false
            val mine = "projects/$USERS_PROJECT/databases/(default)/documents/users/" + uidCache.ifEmpty { return false }
            for (coll in listOf("tickets", "messages", "tasks", "followups", "departments", "settings")) {
                while (true) {
                    val r = http("GET", "https://firestore.googleapis.com/v1/$mine/$coll?pageSize=200&mask.fieldPaths=none", null, tok)
                    if (r.code !in 200..299) return false
                    val docs = JSONObject(r.body).optJSONArray("documents") ?: break
                    if (docs.length() == 0) break
                    val w = JSONArray()
                    for (i in 0 until docs.length()) docs.getJSONObject(i).getString("name").let { if (it.startsWith("$mine/")) w.put(JSONObject().put("delete", it)) }
                    if (w.length() == 0 || http("POST", "$ROOTURL:commit", JSONObject().put("writes", w).toString(), tok).code !in 200..299) return false
                }
            }
            try { http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:delete?key=$USERS_KEY", JSONObject().put("idToken", tok).toString(), null) } catch (_: Exception) {}
            return true
        } catch (e: Exception) { return false } finally { closing = false }
    }

    /** All departments, sorted. On the very first run the list is filled: by itself in the first system, by the user's choice in the other. */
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
                    n("days"), f.optJSONObject("auto")?.optBoolean("booleanValue") ?: false, n("order"), contacts, s("parent"), s("about")))
            }
            if (!users && out.isNotEmpty() && !prefs(c).getBoolean("seededV2", false)) {
                val writes = JSONArray()
                var order = (out.maxOfOrNull { it.order } ?: 0) + 1
                for (name in ADDED_V2) {
                    if (out.any { it.name == name }) continue
                    val d = Dept(newId(), name, "", "", 3, false, order++)
                    writes.put(JSONObject().put("update", JSONObject()
                        .put("name", "$DB/departments/${d.id}").put("fields", deptFields(d))))
                    out.add(d)
                }
                if (writes.length() == 0 || http("POST", "$ROOTURL:commit",
                        JSONObject().put("writes", writes).toString(), tok).code in 200..299)
                    prefs(c).edit().putBoolean("seededV2", true).apply()
            }
            if (!users && out.isNotEmpty() && !prefs(c).getBoolean("seededV3_" + SUB_V3.hashCode(), false)) {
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
                if (writes.length() == 0 || http("POST", "$ROOTURL:commit",
                        JSONObject().put("writes", writes).toString(), tok).code in 200..299)
                    prefs(c).edit().putBoolean("seededV3_" + SUB_V3.hashCode(), true).apply()
            }
            // a new user chose in the wizard; until then, and after an empty list, nothing is written
            if (users && out.isEmpty() && !prefs(c).getBoolean("seeded", false)) {
                val pick = deptPick(c)
                if (pick == "city") {
                    val writes = JSONArray(); var order = 0
                    fun put(name: String, parent: String): Dept = Dept(newId(), name, "", "", 3, false, order++, emptyList(), parent).also { d -> out.add(d)
                        writes.put(JSONObject().put("update", JSONObject().put("name", "$DB/departments/${d.id}").put("fields", deptFields(d)))) }
                    val top = DEFAULT_DEPTS.associateWith { put(it, "") }
                    for ((division, kids) in SUB_V3) for (k in kids) put(k, top.getValue(division).id)
                    if (http("POST", "$ROOTURL:commit", JSONObject().put("writes", writes).toString(), tok).code !in 200..299) return null
                }
                if (pick.isNotEmpty()) { prefs(c).edit().putBoolean("seeded", true).commit(); saveCloud(c, mapOf("departments" to pick)) }
            }
            if (!users && out.isEmpty() && !prefs(c).getBoolean("seeded", false)) {
                val writes = JSONArray()
                DEFAULT_DEPTS.forEachIndexed { i, name ->
                    val d = Dept(newId(), name, "", "", 3, false, i)
                    writes.put(JSONObject().put("update", JSONObject()
                        .put("name", "$DB/departments/${d.id}").put("fields", deptFields(d))))
                    out.add(d)
                }
                val w = http("POST", "$ROOTURL:commit", JSONObject().put("writes", writes).toString(), tok)
                if (w.code !in 200..299) return null
                prefs(c).edit().putBoolean("seeded", true).putBoolean("seededV2", true).apply()
            }
            People.setStaff(out)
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

    /** [kind]: "dept" or "other" when neither the user nor the resident wrote it. */
    data class Shared(val sender: String, val text: String, val at: Long, val kind: String = "")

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
            val ticketId = idOrNull(c, person) ?: run { lastShareError = "אין חיבור כרגע"; return -1 }
            val old = statusOf(tok, ticketId)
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
                var g = http("POST", "$ROOTURL:batchGet", getBody, tok)
                if (g.code == 401 || g.code == 403) {
                    prefs(c).edit().putLong("exp", 0).apply()
                    tok = token(c) ?: run { lastShareError = lastStatus; return -1 }
                    g = http("POST", "$ROOTURL:batchGet", getBody, tok)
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
                val r = http("POST", "$ROOTURL:commit", JSONObject().put("writes", writes).toString(), tok)
                if (r.code !in 200..299) { lastShareError = err(r); return -1 }
                added += writes.length()
            }
            if (items.isNotEmpty()) {
                val last = msgs.maxByOrNull { it.at }!!
                val tf = JSONObject()
                    .put("name", str(person)).put("lastText", str(last.text.take(2000)))
                    .put("updatedAt", JSONObject().put("timestampValue", ts(last.at)))
                val mask = JSONArray().put("name").put("lastText").put("updatedAt")
                // new words shared into a closed ticket open it again
                val again = old == "closed" && added > 0
                if (again) {
                    tf.put("status", str("new")).put("archived", no()).put("autoArch", no()).put("note", str("נפתחה שוב כי שיתפת אליה הודעות"))
                    mask.put("status").put("archived").put("autoArch").put("note")
                }
                val w = JSONObject()
                    .put("update", JSONObject().put("name", "$DB/tickets/$ticketId").put("fields", tf))
                    .put("updateMask", JSONObject().put("fieldPaths", mask))
                    .put("updateTransforms", JSONArray().put(JSONObject()
                        .put("fieldPath", "count").put("increment", JSONObject().put("integerValue", added.toString()))))
                val r = commitWith(JSONArray().put(w), if (again) listOf(logWrite(ticketId, newId(), "status", "סטטוס: ${ONE["closed"]} ← ${ONE["new"]} (שיתפת אליה הודעות)", System.currentTimeMillis())) else emptyList(), tok)
                if (r.code !in 200..299) { lastShareError = err(r); return -1 }
                touch(ticketId); dropIndex(); Archive.protect(c, ticketId); if (again) Archive.reopened(c, ticketId)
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


    // ---------- what is read from the screen, notes, calls ----------

    fun flat(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** The texts already saved in a ticket, flattened, to skip what the notification already caught. */
    fun ticketTexts(c: Context, ticketId: String): Set<String>? {
        return try {
            val tok = token(c) ?: return null
            val q = JSONObject().put("structuredQuery", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "messages")))
                .put("where", JSONObject().put("fieldFilter", JSONObject()
                    .put("field", JSONObject().put("fieldPath", "ticket")).put("op", "EQUAL")
                    .put("value", str(ticketId))))
                .put("select", JSONObject().put("fields", JSONArray().put(JSONObject().put("fieldPath", "text"))))
                .put("limit", 3000))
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

    /**
     * Saves messages into an existing ticket. When one of them is the user's own reply and the ticket
     * is new (or waiting on the resident), the ticket moves to "בטיפול" by itself.
     * Returns how many were saved, -1 on failure.
     */
    fun saveTo(c: Context, ticketId: String, msgs: List<Shared>, source: String, kind: String = "wa", touchLast: Boolean = true, moves: Boolean = true): Int {
        if (msgs.isEmpty()) return 0
        return try {
            val tok = token(c) ?: return -1
            val list = msgs.takeLast(200)
            val writes = JSONArray()
            for (m in list) {
                val id = sha("screen|$ticketId|${m.sender}|${m.text}|${m.at}")
                val f = JSONObject()
                    .put("sender", str(m.sender)).put("text", str(m.text.take(6000))).put("source", str(source)).apply { if (m.kind.isNotEmpty()) put("kind", str(m.kind)) }
                    .put("ticket", str(ticketId))
                    .put("receivedAt", JSONObject().put("timestampValue", ts(m.at)))
                writes.put(JSONObject().put("update", JSONObject().put("name", "$DB/messages/$id").put("fields", f)))
            }
            val last = list.maxByOrNull { it.at }!!
            val tf = JSONObject(); val mask = JSONArray()
            if (touchLast) {
                tf.put("lastText", str(last.text.take(2000))).put("updatedAt", JSONObject().put("timestampValue", ts(last.at)))
                mask.put("lastText").put("updatedAt")
            }
            var autoLine: Pair<String, Long>? = null
            val reply = if (!moves) null else list.filter { Profile.isMe(c, it.sender) }.maxByOrNull { it.at }
            if (reply != null) {
                val old = statusOf(tok, ticketId)
                if (old == "new" || old == "res") {
                    tf.put("status", str("work")).put("note", str("עברה לבד ל\"בטיפול\" כי ענית ב-${hhmm(reply.at)}"))
                    mask.put("status").put("note")
                    if (!touchLast) { tf.put("updatedAt", JSONObject().put("timestampValue", ts(reply.at))); mask.put("updatedAt") }
                    autoLine = "סטטוס: ${ONE[old]} ← ${ONE["work"]} (ענית לתושב)" to reply.at
                }
            }
            writes.put(JSONObject()
                .put("update", JSONObject().put("name", "$DB/tickets/$ticketId").put("fields", tf))
                .put("updateMask", JSONObject().put("fieldPaths", mask))
                .put("currentDocument", JSONObject().put("exists", true))
                .put("updateTransforms", JSONArray()
                    .put(JSONObject().put("fieldPath", "count").put("increment", JSONObject().put("integerValue", list.size.toString())))
                    .put(JSONObject().put("fieldPath", "srcs").put("appendMissingElements",
                        JSONObject().put("values", JSONArray().put(str(kind)))))))
            val r = commitWith(writes, listOfNotNull(autoLine?.let { (line, at) -> logWrite(ticketId, newId(), "status", line, at) }), tok)
            if (r.code in 200..299) { touch(ticketId, null, if (autoLine != null) "work" else null); if (autoLine != null || kind == "note") Journal.mark(c, ticketId); list.size } else -1
        } catch (e: Exception) { -1 }
    }

    /**
     * The words of a recording take the place of its message, wherever it is: on its way from the phone, or in its ticket.
     * 1: done. 0: there is no such message any more. -1: could not be done now.
     */
    fun replaceText(c: Context, msgId: String, text: String): Int {
        val queued = synchronized(queueLock) {
            val a = JSONArray(prefs(c).getString("queue", "[]")); var hit = false
            for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.optString("id") == msgId) { it.put("text", text); hit = true } }
            if (hit) prefs(c).edit().putString("queue", a.toString()).commit()
            hit
        }
        if (queued) { flush(c); return 1 }
        return try {
            val tok = token(c) ?: return -1
            val g = http("GET", "$BASE/messages/$msgId", null, tok)
            if (g.code == 404) return 0
            if (g.code !in 200..299) return -1
            val f = JSONObject(g.body).getJSONObject("fields")
            val id = f.optJSONObject("ticket")?.optString("stringValue").orEmpty(); val old = f.optJSONObject("text")?.optString("stringValue").orEmpty()
            val writes = JSONArray().put(JSONObject().put("update", JSONObject().put("name", "$DB/messages/$msgId").put("fields", JSONObject().put("text", str(text))))
                .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("text"))).put("currentDocument", JSONObject().put("exists", true)))
            val r = http("POST", "$ROOTURL:commit", JSONObject().put("writes", writes).toString(), tok)
            if (r.code !in 200..299) return -1
            // the summary is made again, now with the words
            ticket(c, id)?.let { t ->
                val v = HashMap<String, Any>(); v["sumCount"] = -1
                if (t.lastText == old.substringBefore("\n[תמלול]").substringBefore("\n[הקלטה]")) v["lastText"] = text.take(2000)
                updateTicket(c, id, v, mark = false); if (t.status != "closed") Journal.mark(c, id)
            }
            1
        } catch (e: Exception) { -1 }
    }

    /** A note of the user's own on a ticket (typed, or said by voice). */
    fun addNote(c: Context, ticketId: String, text: String): Boolean =
        saveTo(c, ticketId, listOf(Shared("הערה", text, System.currentTimeMillis())), "הערה", "note", touchLast = false) > 0

    /**
     * A missed call: only a note on an open ticket of the same caller. A caller without an
     * open ticket opens nothing. Returns true when it was noted.
     */
    fun missedCall(c: Context, caller: String, at: Long): Boolean {
        val t = openTicketOf(c, caller) ?: return false
        return try {
            val tok = token(c) ?: return false
            val id = sha("call|${t.id}|$at")
            val f = JSONObject()
                .put("sender", str(caller)).put("text", str("📞 שיחה שלא נענתה")).put("source", str("שיחה"))
                .put("ticket", str(t.id)).put("receivedAt", JSONObject().put("timestampValue", ts(at)))
            val writes = JSONArray()
                .put(JSONObject().put("update", JSONObject().put("name", "$DB/messages/$id").put("fields", f))
                    .put("currentDocument", JSONObject().put("exists", false)))
                .put(JSONObject()
                    .put("update", JSONObject().put("name", "$DB/tickets/${t.id}").put("fields", JSONObject()
                        .put("updatedAt", JSONObject().put("timestampValue", ts(at)))))
                    .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("updatedAt")))
                    .put("currentDocument", JSONObject().put("exists", true))
                    .put("updateTransforms", JSONArray()
                        .put(JSONObject().put("fieldPath", "calls").put("increment", JSONObject().put("integerValue", "1")))
                        .put(JSONObject().put("fieldPath", "srcs").put("appendMissingElements",
                            JSONObject().put("values", JSONArray().put(str("call")))))))
            val ok = http("POST", "$ROOTURL:commit", JSONObject().put("writes", writes).toString(), tok).code in 200..299
            if (ok) { touch(t.id); Journal.mark(c, t.id) }
            ok
        } catch (e: Exception) { false }
    }

    /** A ticket opened by hand (button or voice). The app never archives it by itself. */
    fun newTicket(c: Context, name: String, text: String, pkg: String = "manual", phone: String = "") =
        add(c, name, text.ifBlank { "פנייה שנפתחה ידנית" }, pkg, System.currentTimeMillis(), keep = true, phone = phone)

    data class Line(val sender: String, val text: String, val at: String, val source: String,
                    val id: String = "", val kind: String = "", val ai: Boolean = false, val edited: Boolean = false, val ref: String = "")

    /** All messages of a ticket (without the journal's own lines), oldest first. Null when Firebase can't be read. */
    fun ticketMessages(c: Context, ticketId: String): List<Line>? = ticketAll(c, ticketId)?.filter { it.source != LOG }

    /** The messages and the journal lines of a ticket, oldest first. */
    fun ticketAll(c: Context, ticketId: String): List<Line>? {
        return try {
            val tok = token(c) ?: return null
            val q = JSONObject().put("structuredQuery", JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "messages")))
                .put("where", JSONObject().put("fieldFilter", JSONObject()
                    .put("field", JSONObject().put("fieldPath", "ticket")).put("op", "EQUAL")
                    .put("value", str(ticketId))))
                .put("limit", 3000))
            val r = http("POST", "$BASE:runQuery", q.toString(), tok)
            if (r.code !in 200..299) return null
            val out = ArrayList<Line>()
            val arr = JSONArray(r.body)
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i).optJSONObject("document") ?: continue
                val f = d.optJSONObject("fields") ?: continue
                fun s(k: String) = f.optJSONObject(k)?.optString("stringValue") ?: ""
                fun b(k: String) = f.optJSONObject(k)?.optBoolean("booleanValue") ?: false
                out.add(Line(s("sender"), s("text"), f.optJSONObject("receivedAt")?.optString("timestampValue") ?: "", s("source"),
                    d.optString("name").substringAfterLast('/'), s("kind"), b("ai"), b("edited"), s("ref")))
            }
            out.sortedBy { it.at }
        } catch (e: Exception) { null }
    }

    /** One person who wrote in two places (WhatsApp and mail): everything of [from] moves into [into]. */
    fun merge(c: Context, from: Ticket, into: Ticket): Boolean = try {
        val tok = token(c) ?: throw RuntimeException()
        val q = JSONObject().put("structuredQuery", JSONObject()
            .put("from", JSONArray().put(JSONObject().put("collectionId", "messages")))
            .put("where", JSONObject().put("fieldFilter", JSONObject()
                .put("field", JSONObject().put("fieldPath", "ticket")).put("op", "EQUAL").put("value", str(from.id))))
            .put("select", JSONObject().put("fields", JSONArray().put(JSONObject().put("fieldPath", "ticket"))))
            .put("limit", 5000))
        val r = http("POST", "$BASE:runQuery", q.toString(), tok)
        if (r.code !in 200..299) throw RuntimeException()
        val names = ArrayList<String>()
        val arr = JSONArray(r.body)
        for (i in 0 until arr.length()) arr.getJSONObject(i).optJSONObject("document")?.optString("name")?.let { names.add(it) }
        for (chunk in names.chunked(200)) {
            val writes = JSONArray()
            for (n in chunk) writes.put(JSONObject()
                .put("update", JSONObject().put("name", n).put("fields", JSONObject().put("ticket", str(into.id))))
                .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("ticket"))))
            if (http("POST", "$ROOTURL:commit", JSONObject().put("writes", writes).toString(), tok).code !in 200..299) throw RuntimeException()
        }
        val aliases = JSONArray()
        (listOf(from.name) + from.aliases).filter { it.isNotBlank() && it != into.name }.distinct().forEach { aliases.put(str(it)) }
        // the number, the address and the WhatsApp app of the ticket that goes away are not lost
        val keep = mapOf("phone" to (into.phone to from.phone), "mail" to (into.mail to from.mail), "waPkg" to (into.waPkg to from.waPkg))
            .filterValues { it.first.isBlank() && it.second.isNotBlank() }.mapValues { it.value.second }
        val srcs = JSONArray(); from.srcs.forEach { srcs.put(str(it)) }
        val writes = JSONArray()
            .put(JSONObject()
                .put("update", JSONObject().put("name", "$DB/tickets/${into.id}").put("fields", JSONObject()
                    .put("note", str("אוחדה עם ${from.name}: אותו אדם, הכול בפנייה אחת")).apply { keep.forEach { (k, v) -> put(k, str(v)) } }))
                .put("updateMask", JSONObject().put("fieldPaths", JSONArray().put("note").apply { keep.keys.forEach { put(it) } }))
                .put("updateTransforms", JSONArray()
                    .put(JSONObject().put("fieldPath", "aliases").put("appendMissingElements", JSONObject().put("values", aliases)))
                    .put(JSONObject().put("fieldPath", "srcs").put("appendMissingElements", JSONObject().put("values", srcs)))
                    .put(JSONObject().put("fieldPath", "count").put("increment", JSONObject().put("integerValue", names.size.toString())))))
            .put(JSONObject().put("delete", "$DB/tickets/${from.id}"))
        val ok = commitWith(writes, listOf(logWrite(into.id, newId(), "merge", "אוחדה עם הפנייה של ${from.name}", System.currentTimeMillis())), tok).code in 200..299
        touch(from.id); touch(into.id); dropIndex()
        if (ok) Journal.mark(c, into.id)
        ok
    } catch (e: Exception) { false }

    // ---------- manager tasks ----------

    /** prio: urgent | normal | later. src: wa | mail | hand | voice. */
    data class Task(val id: String, val text: String, val prio: String, val due: String, val src: String,
                    val done: Boolean, val created: String, val from: String)

    private fun taskFields(t: Task) = JSONObject()
        .put("text", str(t.text)).put("prio", str(t.prio)).put("due", str(t.due)).put("src", str(t.src))
        .put("done", JSONObject().put("booleanValue", t.done)).put("from", str(t.from))
        .put("created", JSONObject().put("timestampValue", t.created.ifEmpty { ts(System.currentTimeMillis()) }))

    // read again after half an hour, or after the app itself changed one
    private const val SMALL_LIVE = 30 * 60_000L
    @Volatile private var tasksRead: Pair<Long, List<Task>>? = null
    @Volatile private var followRead: Pair<Long, List<FollowUp>>? = null
    private val smallChanges = java.util.concurrent.atomic.AtomicLong()

    fun tasks(c: Context): List<Task>? {
        tasksRead?.let { if (System.currentTimeMillis() - it.first < SMALL_LIVE) return it.second }
        val n = smallChanges.get()
        return readTasks(c)?.also { if (smallChanges.get() == n) tasksRead = System.currentTimeMillis() to it }
    }

    private fun readTasks(c: Context): List<Task>? = try {
        val tok = token(c) ?: throw RuntimeException()
        val out = ArrayList<Task>()
        var pageToken = ""
        do {
            val r = http("GET", "$BASE/tasks?pageSize=300" + (if (pageToken.isNotEmpty()) "&pageToken=$pageToken" else ""), null, tok)
            if (r.code !in 200..299) throw RuntimeException()
            val j = JSONObject(r.body)
            val docs = j.optJSONArray("documents") ?: JSONArray()
            for (k in 0 until docs.length()) {
                val d = docs.getJSONObject(k); val f = d.getJSONObject("fields")
                fun s(x: String) = f.optJSONObject(x)?.optString("stringValue") ?: ""
                out.add(Task(d.getString("name").substringAfterLast('/'), s("text"), s("prio").ifEmpty { "normal" }, s("due"), s("src"),
                    f.optJSONObject("done")?.optBoolean("booleanValue") ?: false,
                    f.optJSONObject("created")?.optString("timestampValue") ?: "", s("from")))
            }
            pageToken = j.optString("nextPageToken")
        } while (pageToken.isNotEmpty())
        out.sortedByDescending { it.created }
    } catch (e: Exception) { null }

    fun saveTask(c: Context, t: Task): Boolean = try {
        val tok = token(c)
        (tok != null && http("PATCH", "$BASE/tasks/${t.id}", JSONObject().put("fields", taskFields(t)).toString(), tok).code in 200..299).also { changedSmall() }
    } catch (e: Exception) { false }

    fun deleteTask(c: Context, id: String): Boolean = try {
        val tok = token(c)
        (tok != null && http("DELETE", "$BASE/tasks/$id", null, tok).code in 200..299).also { changedSmall() }
    } catch (e: Exception) { false }

    // ---------- follow-ups (in the app only, never in the Sheet) ----------

    /** A follow-up on a ticket: what to do, and when (0 = no time). */
    data class FollowUp(val id: String, val ticket: String, val name: String, val text: String, val at: Long, val done: Boolean, val created: String,
                        /** The meeting it came from ("mtg:event:begin"), if any. */ val meeting: String = "")

    fun followUps(c: Context): List<FollowUp>? {
        followRead?.let { if (System.currentTimeMillis() - it.first < SMALL_LIVE) return it.second }
        val n = smallChanges.get()
        return readFollowUps(c)?.also { if (smallChanges.get() == n) followRead = System.currentTimeMillis() to it }
    }

    private fun changedSmall() { smallChanges.incrementAndGet(); tasksRead = null; followRead = null }

    private fun readFollowUps(c: Context): List<FollowUp>? = try {
        val tok = token(c) ?: throw RuntimeException()
        val out = ArrayList<FollowUp>()
        var pageToken = ""
        do {
            val r = http("GET", "$BASE/followups?pageSize=300" + (if (pageToken.isNotEmpty()) "&pageToken=$pageToken" else ""), null, tok)
            if (r.code !in 200..299) throw RuntimeException()
            val j = JSONObject(r.body)
            val docs = j.optJSONArray("documents") ?: JSONArray()
            for (k in 0 until docs.length()) {
                val d = docs.getJSONObject(k); val f = d.getJSONObject("fields")
                fun s(x: String) = f.optJSONObject(x)?.optString("stringValue") ?: ""
                out.add(FollowUp(d.getString("name").substringAfterLast('/'), s("ticket"), s("name"), s("text"),
                    f.optJSONObject("at")?.optString("integerValue")?.toLongOrNull() ?: 0,
                    f.optJSONObject("done")?.optBoolean("booleanValue") ?: false,
                    f.optJSONObject("created")?.optString("timestampValue") ?: "", s("meeting")))
            }
            pageToken = j.optString("nextPageToken")
        } while (pageToken.isNotEmpty())
        out
    } catch (e: Exception) { null }

    fun saveFollowUp(c: Context, f: FollowUp): Boolean = try {
        val tok = token(c)
        val fields = JSONObject().put("ticket", str(f.ticket)).put("name", str(f.name)).put("text", str(f.text)).put("meeting", str(f.meeting))
            .put("at", JSONObject().put("integerValue", f.at.toString())).put("done", JSONObject().put("booleanValue", f.done))
            .put("created", JSONObject().put("timestampValue", f.created.ifEmpty { ts(System.currentTimeMillis()) }))
        (tok != null && http("PATCH", "$BASE/followups/${f.id}", JSONObject().put("fields", fields).toString(), tok).code in 200..299).also { changedSmall() }
    } catch (e: Exception) { false }

    fun deleteFollowUp(c: Context, id: String): Boolean = try {
        val tok = token(c)
        (tok != null && http("DELETE", "$BASE/followups/$id", null, tok).code in 200..299).also { changedSmall() }
    } catch (e: Exception) { false }

    fun nowTs() = ts(System.currentTimeMillis())
}
