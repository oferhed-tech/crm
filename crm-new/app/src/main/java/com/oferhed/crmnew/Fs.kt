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

    private class Resp(val code: Int, val body: String)

    private fun http(method: String, url: String, body: String?, token: String?, form: Boolean = false): Resp {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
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

    private fun str(v: String) = JSONObject().put("stringValue", v)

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
}
