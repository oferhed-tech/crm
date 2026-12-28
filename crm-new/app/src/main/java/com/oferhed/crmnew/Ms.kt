package com.oferhed.crmnew

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * A private Outlook.com / Hotmail box, through Microsoft's own sign-in, with permission to read mails only. It needs an app number
 * (client ID) that the user gets once from Microsoft; until there is one, nothing of this is shown.
 */
object Ms {
    fun client(c: Context) = MailBoxes.p(c).getString("msClient", "").orEmpty()
    fun setClient(c: Context, id: String) = MailBoxes.p(c).edit().putString("msClient", id.trim()).apply()
    fun ready(c: Context) = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}").matches(client(c))

    private const val LOGIN = "https://login.microsoftonline.com/consumers/oauth2/v2.0"
    private const val GRAPH = "https://graph.microsoft.com/v1.0/me"
    private fun e(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun call(url: String, form: String?, token: String?): Pair<Int, JSONObject> {
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000; conn.readTimeout = 40_000
            if (token != null) { conn.setRequestProperty("Authorization", "Bearer $token"); conn.setRequestProperty("Prefer", "outlook.body-content-type=\"text\"") }
            if (form != null) { conn.requestMethod = "POST"; conn.doOutput = true; conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded"); conn.outputStream.use { it.write(form.toByteArray()) } }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            conn.disconnect()
            return code to (try { JSONObject(text) } catch (_: Exception) { JSONObject() })
        } catch (_: java.io.IOException) { throw MailFail("אין חיבור למיקרוסופט") }
    }

    /** A short code the user types at Microsoft's page. */
    class Ask(val code: String, val link: String, internal val device: String, internal val every: Long, internal val until: Long)

    fun ask(c: Context): Ask {
        val (code, j) = call("$LOGIN/devicecode", "client_id=${e(client(c))}&scope=${e("offline_access User.Read Mail.Read")}", null)
        if (code != 200) throw MailFail("מיקרוסופט לא קיבלה את מזהה האפליקציה")
        return Ask(j.getString("user_code"), j.optString("verification_uri", "https://www.microsoft.com/link"), j.getString("device_code"), j.optLong("interval", 5) * 1000, System.currentTimeMillis() + j.optLong("expires_in", 900) * 1000)
    }

    /** Waits until the user approved at Microsoft's page. Returns the address and what keeps the sign-in. */
    fun wait(c: Context, a: Ask, stop: () -> Boolean): Pair<String, String> {
        while (!stop() && System.currentTimeMillis() < a.until) {
            Thread.sleep(a.every)
            val (code, j) = try { call("$LOGIN/token", "grant_type=${e("urn:ietf:params:oauth:grant-type:device_code")}&client_id=${e(client(c))}&device_code=${e(a.device)}", null) } catch (_: MailFail) { continue }
            if (code == 200) {
                val me = call("$GRAPH?\$select=mail,userPrincipalName", null, j.getString("access_token")).second
                return me.optString("mail").takeIf { it.contains("@") }.let { it ?: me.optString("userPrincipalName") }.lowercase() to j.optString("refresh_token")
            }
            if (j.optString("error") !in setOf("authorization_pending", "slow_down")) throw MailFail("האישור במיקרוסופט לא הושלם")
        }
        throw MailFail("עבר הזמן לאישור במיקרוסופט")
    }

    fun connect(c: Context, b: Profile.Box, refresh: String) {
        val k = MailBoxes.keyOf(b); val now = System.currentTimeMillis()
        MailBoxes.setSecret(c, b, refresh)
        MailBoxes.p(c).edit().putLong("at_${k}_in", now).putLong("at_${k}_out", now).commit()
        MailBoxes.worked(c, k)
    }

    private fun token(c: Context, b: Profile.Box): String {
        val r = MailBoxes.secret(c, b) ?: throw MailFail("צריך לחבר את התיבה שוב")
        val (code, j) = call("$LOGIN/token", "grant_type=refresh_token&client_id=${e(client(c))}&refresh_token=${e(r)}", null)
        if (code != 200) throw MailFail(if (j.optString("error") == "invalid_grant") "מיקרוסופט מבקשת להתחבר שוב" else "מיקרוסופט לא ענתה (קוד $code)")
        j.optString("refresh_token").takeIf { it.isNotEmpty() && it != r }?.let { MailBoxes.setSecret(c, b, it) }
        return j.getString("access_token")
    }

    fun sync(c: Context, b: Profile.Box): Int {
        val k = MailBoxes.keyOf(b); val p = MailBoxes.p(c); val tok = token(c, b); var got = 0
        for ((n, folder, time) in listOf(Triple("in", "inbox", "receivedDateTime"), Triple("out", "sentitems", "sentDateTime"))) {
            val mark = "at_${k}_$n"; val done = (p.getString("ids_${k}_$n", "") ?: "").split(",").filter { it.isNotEmpty() }.toMutableList()
            var url: String? = "$GRAPH/mailFolders/$folder/messages?\$filter=${e("$time ge ${Fs.ts(p.getLong(mark, System.currentTimeMillis()) - 120_000L).take(19)}Z")}&\$orderby=${e("$time asc")}&\$top=30" +
                "&\$select=id,subject,from,toRecipients,ccRecipients,$time,body" + (if (n == "in") ",internetMessageHeaders" else "")
            while (url != null) {
                val (code, j) = call(url, null, tok)
                if (code != 200) throw MailFail("מיקרוסופט לא ענתה (קוד $code)")
                val a = j.optJSONArray("value") ?: break
                for (i in 0 until a.length()) {
                    val m = a.getJSONObject(i); val id = Fs.sha(m.getString("id")).take(12); if (id in done) continue
                    val from = m.optJSONObject("from")?.optJSONObject("emailAddress"); val mail = from?.optString("address").orEmpty().lowercase()
                    val at = Archive.millis(m.optString(time))
                    if (n == "out" || (mail.isNotEmpty() && mail != b.address.lowercase())) {
                        val to = listOf("toRecipients", "ccRecipients").flatMap { f -> m.optJSONArray(f)?.let { r -> (0 until r.length()).map { r.getJSONObject(it).optJSONObject("emailAddress")?.optString("address").orEmpty().lowercase() } } ?: emptyList() }
                        val heads = m.optJSONArray("internetMessageHeaders"); val bulk = heads != null && (0 until heads.length()).any { heads.getJSONObject(it).optString("name").equals("List-Unsubscribe", true) }
                        if (!MailBoxes.take(c, b, MailIn(id, WaListener.clean(from?.optString("name").orEmpty()).ifEmpty { mail }, mail, to, m.optString("subject"), m.optJSONObject("body")?.optString("content").orEmpty().trim().take(20_000), at, n == "out", bulk)))
                            throw MailFail("המייל לא נשמר, אין כרגע חיבור לפניות")
                    }
                    done.add(id); got++
                    p.edit().putString("ids_${k}_$n", done.takeLast(200).joinToString(",")).putLong(mark, maxOf(at, p.getLong(mark, 0))).commit()
                }
                url = j.optString("@odata.nextLink").takeIf { it.isNotEmpty() }
            }
        }
        return got
    }
}
