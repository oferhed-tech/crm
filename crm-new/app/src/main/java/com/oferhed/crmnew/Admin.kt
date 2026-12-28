package com.oferhed.crmnew

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/**
 * The owner's invite list for the users' system (hamoked-users), managed from the first phone.
 * Signing in here is only for the list: the first phone's own data stays where it is.
 */
object Admin {
    private const val DOCS = "https://firestore.googleapis.com/v1/projects/${Fs.USERS_PROJECT}/databases/(default)/documents"
    private fun p(c: Context) = c.getSharedPreferences("crmnew_admin", Context.MODE_PRIVATE)

    private fun token(c: Context): String? {
        val p = p(c); val now = System.currentTimeMillis()
        p.getString("id", null)?.let { if (now < p.getLong("exp", 0)) return it }
        val rt = p.getString("refresh", null) ?: return null
        val r = Fs.http("POST", "https://securetoken.googleapis.com/v1/token?key=${Fs.USERS_KEY}", "grant_type=refresh_token&refresh_token=$rt", null, form = true)
        if (r.code !in 200..299) return null
        val j = JSONObject(r.body)
        p.edit().putString("id", j.optString("id_token")).putString("refresh", j.optString("refresh_token", rt))
            .putLong("exp", now + ((j.optString("expires_in", "3600").toLongOrNull() ?: 3600) - 120) * 1000).apply()
        return j.optString("id_token")
    }

    private fun signIn(c: Context, googleId: String): Boolean {
        val body = JSONObject().put("postBody", "id_token=$googleId&providerId=google.com").put("requestUri", "http://localhost")
            .put("returnSecureToken", true)
        val r = Fs.http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=${Fs.USERS_KEY}", body.toString(), null)
        if (r.code !in 200..299) return false
        val j = JSONObject(r.body)
        p(c).edit().putString("id", j.optString("idToken")).putString("refresh", j.optString("refreshToken"))
            .putLong("exp", System.currentTimeMillis() + 3000_000).apply()
        return true
    }

    /** null: no answer (no sign-in, no connection, or this account is not the owner). */
    private fun list(c: Context): List<String>? {
        val tok = token(c) ?: return null
        val r = Fs.http("GET", "$DOCS/invites?pageSize=300", null, tok)
        if (r.code !in 200..299) return null
        val docs = JSONObject(r.body).optJSONArray("documents") ?: return emptyList()
        return (0 until docs.length()).map { docs.getJSONObject(it).getString("name").substringAfterLast('/') }.sorted()
    }

    private fun add(c: Context, email: String): Boolean {
        val tok = token(c) ?: return false
        val when_ = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.US).format(java.util.Date())
        val f = JSONObject().put("fields", JSONObject().put("added", JSONObject().put("stringValue", when_)))
        return Fs.http("PATCH", "$DOCS/invites/$email", f.toString(), tok).code in 200..299
    }

    private fun remove(c: Context, email: String): Boolean {
        val tok = token(c) ?: return false
        return Fs.http("DELETE", "$DOCS/invites/$email", null, tok).code in 200..299
    }

    /** Settings > "משתמשים חדשים": sign in once with the owner's Google account, then add or remove emails. */
    fun open(a: Activity) {
        Thread {
            val l = list(a)
            a.runOnUiThread {
                if (l != null) { show(a, l); return@runOnUiThread }
                GSignIn.get(a) { id, err ->
                    if (id == null) { if (err.isNotEmpty()) Toast.makeText(a, err, Toast.LENGTH_LONG).show(); return@get }
                    Thread {
                        val ok = signIn(a, id); val l2 = if (ok) list(a) else null
                        a.runOnUiThread {
                            if (l2 != null) show(a, l2)
                            else Toast.makeText(a, "רק בעל המערכת יכול לנהל את רשימת המוזמנים. בוחרים את החשבון שלו.", Toast.LENGTH_LONG).show()
                        }
                    }.start()
                }
            }
        }.start()
    }

    private fun show(a: Activity, emails: List<String>) {
        val d = a.resources.displayMetrics.density
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0) }
        box.addView(TextView(a).apply {
            text = "מי שכתובת הגוגל שלו ברשימה יכול להתקין את האפליקציה ולהיכנס. כל אחד מקבל אזור משלו, נפרד לגמרי מהמערכת שלך."
            textSize = 13f; setTextColor(Style.T.muted)
        })
        if (emails.isEmpty()) box.addView(TextView(a).apply { text = "הרשימה ריקה."; textSize = 15f; setPadding(0, (10 * d).toInt(), 0, 0) })
        val input = EditText(a).apply { hint = "כתובת גוגל להוספה"; inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS }
        box.addView(input)
        val dlg = AlertDialog.Builder(a, Style.dialogTheme()).setTitle("משתמשים חדשים")
            .setItems(emails.map { "✕  $it" }.toTypedArray()) { _, i ->
                AlertDialog.Builder(a, Style.dialogTheme()).setMessage("להוציא את ${emails[i]} מהרשימה? הוא ייחסם מיד. הפניות שלו לא נמחקות, והוא כבר לא יוכל למחוק אותן בעצמו. אם הוא רוצה שיימחקו, שילחץ קודם על \"מחיקת הנתונים שלי\" בהגדרות.")
                    .setPositiveButton("להוציא") { _, _ -> Thread { val ok = remove(a, emails[i]); a.runOnUiThread { Toast.makeText(a, if (ok) "הוצא מהרשימה" else "לא הצליח", Toast.LENGTH_SHORT).show(); open(a) } }.start() }
                    .setNegativeButton("ביטול", null).show()
            }
            .setView(box)
            .setPositiveButton("הוספה") { _, _ ->
                val e = input.text.toString().trim().lowercase()
                if (!e.contains("@") || !e.contains(".")) { Toast.makeText(a, "צריך כתובת מייל מלאה", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                Thread { val ok = add(a, e); a.runOnUiThread { Toast.makeText(a, if (ok) "$e נוסף לרשימה" else "ההוספה לא הצליחה", Toast.LENGTH_LONG).show(); if (ok) open(a) } }.start()
            }
            .setNegativeButton("סגירה", null).create()
        dlg.show()
    }
}
