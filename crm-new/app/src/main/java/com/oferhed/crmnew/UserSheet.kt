package com.oferhed.crmnew

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * The new user's own Google Sheet, made by the app in his Drive (permission only for files the app makes).
 * The tickets are written to it now and then. The first phone keeps its sheet window as before; this is only for new users.
 */
object UserSheet {
    const val REQ = 4711
    private const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    private const val TAB = "פניות"
    private fun p(c: Context) = c.getSharedPreferences("crmnew_usersheet", Context.MODE_PRIVATE)
    fun id(c: Context) = p(c).getString("id", "") ?: ""
    fun url(c: Context) = p(c).getString("url", "") ?: ""
    fun lastNote(c: Context) = p(c).getString("note", "") ?: ""
    /** The sheet this user already has, from his other phone. */
    fun known(c: Context, id: String, url: String) { if (id(c).isEmpty()) p(c).edit().putString("id", id).putString("url", url).commit() }
    private fun note(c: Context, s: String) = p(c).edit().putString("note", s).apply()
    private fun req() = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** Asks Google for the permission (one screen, once), then makes the sheet. */
    fun connect(a: Activity, done: (String) -> Unit) {
        Identity.getAuthorizationClient(a).authorize(req())
            .addOnSuccessListener { r ->
                if (r.hasResolution()) {
                    try { a.startIntentSenderForResult(r.pendingIntent!!.intentSender, REQ, null, 0, 0, 0) }
                    catch (e: Exception) { done("לא נפתח חלון ההרשאה של גוגל") }
                } else Thread { val m = make(a, r.accessToken); a.runOnUiThread { done(m) } }.start()
            }
            .addOnFailureListener { done("גוגל לא אישר כרגע: " + (it.message ?: "").take(100)) }
    }

    /** Back from Google's permission screen. */
    fun onResult(a: Activity, data: Intent?, done: (String) -> Unit) {
        val t = try { Identity.getAuthorizationClient(a).getAuthorizationResultFromIntent(data).accessToken } catch (e: Exception) { null }
        if (t == null) { done("ההרשאה לא ניתנה"); return }
        Thread { val m = make(a, t); a.runOnUiThread { done(m) } }.start()
    }

    /** A token without any screen (after the first permission). Off the main thread. */
    private fun token(c: Context): String? = try {
        val r = Tasks.await(Identity.getAuthorizationClient(c).authorize(req()))
        if (r.hasResolution()) null else r.accessToken
    } catch (e: Exception) { null }

    private fun make(c: Context, tok: String?): String {
        if (tok == null) return "ההרשאה לא ניתנה"
        if (id(c).isNotEmpty()) {
            // deleted from the Drive for good: then a new one is made
            if (Fs.http("GET", "https://sheets.googleapis.com/v4/spreadsheets/${id(c)}?fields=spreadsheetId", null, tok).code != 404) { sync(c, true); return "הגיליון כבר קיים ומחובר" }
            p(c).edit().remove("id").remove("url").commit()
        }
        val body = JSONObject()
            .put("properties", JSONObject().put("title", "המוקד שלי - פניות").put("locale", "iw_IL").put("timeZone", "Asia/Jerusalem"))
            .put("sheets", JSONArray().put(JSONObject().put("properties", JSONObject().put("title", TAB).put("rightToLeft", true)
                .put("gridProperties", JSONObject().put("frozenRowCount", 1)))))
        val r = Fs.http("POST", "https://sheets.googleapis.com/v4/spreadsheets", body.toString(), tok)
        if (r.code !in 200..299) return "יצירת הגיליון לא הצליחה (${r.code})"
        val j = JSONObject(r.body)
        p(c).edit().putString("id", j.optString("spreadsheetId")).putString("url", j.optString("spreadsheetUrl")).apply()
        Fs.saveCloud(c, mapOf("sheet" to j.optString("spreadsheetId"), "sheetUrl" to j.optString("spreadsheetUrl")))
        sync(c, true)
        return "נוצר גיליון \"המוקד שלי - פניות\" בדרייב שלך"
    }

    /** Writes all tickets to the sheet, at most every 10 minutes unless forced. Off the main thread. */
    fun sync(c: Context, force: Boolean = false) {
        if (id(c).isEmpty()) return
        val now = System.currentTimeMillis()
        if (!force && now - p(c).getLong("at", 0) < 10 * 60_000) return
        p(c).edit().putLong("at", now).apply()
        val tok = token(c) ?: run { note(c, "צריך לאשר שוב את הגישה לגיליון בהגדרות"); return }
        val tickets = Fs.allTickets(c) ?: return
        val rows = JSONArray().put(JSONArray(listOf("שם", "טלפון", "סטטוס", "אגף", "מחלקה", "סיכום", "הודעה אחרונה", "מקור", "עודכן", "בארכיון")))
        for (t in tickets.sortedByDescending { it.updated }) rows.put(JSONArray(listOf(
            t.name, t.phone, Fs.ONE[t.status] ?: t.status, t.div, t.dep, t.summary, t.lastText.take(500),
            t.srcs.joinToString(" ") { Export.srcName(it) }, Export.local(t.updated), if (t.archived) "כן" else "")))
        val base = "https://sheets.googleapis.com/v4/spreadsheets/${id(c)}/values/"
        val range = URLEncoder.encode("$TAB!A1:J", "UTF-8")
        val r = Fs.http("PUT", base + range + "?valueInputOption=RAW", JSONObject().put("values", rows).toString(), tok)
        // the new rows are in: only now what is left under them goes, so a failed writing never leaves an empty sheet
        if (r.code in 200..299) Fs.http("POST", base + URLEncoder.encode("$TAB!A${rows.length() + 1}:J", "UTF-8") + ":clear", "{}", tok)
        note(c, if (r.code in 200..299) "הגיליון עודכן ב-" + java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date()) + " (${tickets.size} פניות)"
            else "עדכון הגיליון לא הצליח (${r.code})")
    }
}
