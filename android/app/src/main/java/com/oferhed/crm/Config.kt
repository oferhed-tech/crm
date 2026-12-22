package com.oferhed.crm

import android.content.Context
import android.net.Uri
import org.json.JSONObject

/**
 * Everything the app needs to know about one person's CRM.
 * Filled once by scanning the setup QR from the CRM sheet (or pasting its text).
 *  app    - address of the CRM screen (GitHub Pages or another HTTPS host)
 *  intake - address that receives new WhatsApp messages (the intake Apps Script)
 *  topic  - secret push channel name: the CRM script sends "open this" commands here
 */
object Config {
    private const val PREFS = "crm_config"
    /** Screen for a new install that has not scanned a setup QR yet: the general CRM template. */
    const val DEFAULT_APP = "https://oferhed-tech.github.io/crm-template/"
    /** Devices set up before the QR carried an "app" address keep the screen they always opened. */
    private const val LEGACY_APP = "https://oferhed-tech.github.io/crm/"
    const val PUSH_SERVER = "https://ntfy.sh"

    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun app(c: Context): String =
        p(c).getString("app", null)?.takeIf { isHttpsUrl(it) }
            ?: if (intake(c).isNotBlank()) LEGACY_APP else DEFAULT_APP

    fun intake(c: Context): String =
        p(c).getString("intake", "")?.takeIf { isHttpsUrl(it) } ?: ""

    fun topic(c: Context): String =
        p(c).getString("topic", "")?.takeIf { isValidTopic(it) } ?: ""

    fun intakeOn(c: Context): Boolean = p(c).getBoolean("intakeOn", true)
    fun setIntakeOn(c: Context, on: Boolean) = p(c).edit().putBoolean("intakeOn", on).apply()

    fun isSet(c: Context) = intake(c).isNotBlank() || topic(c).isNotBlank()

    private fun isHttpsUrl(raw: String): Boolean {
        val uri = try { Uri.parse(raw.trim()) } catch (_: Exception) { return false }
        return uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.userInfo.isNullOrBlank()
    }

    private fun isValidTopic(raw: String): Boolean =
        raw.length in 4..128 && raw.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    /**
     * Accepts the JSON from the setup QR: {"app":"...","intake":"...","topic":"..."}
     * Validation is all-or-nothing: a malformed QR cannot partially repoint the app
     * or its intake endpoint.
     */
    fun apply(c: Context, text: String): Boolean {
        return try {
            val j = JSONObject(text.trim())
            val app = if (j.has("app")) j.getString("app").trim() else null
            val intake = if (j.has("intake")) j.getString("intake").trim() else null
            val topic = if (j.has("topic")) j.getString("topic").trim() else null
            if (app == null && intake == null && topic == null) return false
            if (app != null && !isHttpsUrl(app)) return false
            if (intake != null && !isHttpsUrl(intake)) return false
            if (topic != null && !isValidTopic(topic)) return false

            val e = p(c).edit()
            if (app != null) e.putString("app", app)
            if (intake != null) e.putString("intake", intake)
            if (topic != null) e.putString("topic", topic)
            // commit(), not apply(): setup must survive an immediate process kill.
            e.commit()
        } catch (_: Exception) {
            false
        }
    }

    fun summary(c: Context): String =
        "מסך: " + app(c) + "\n" +
        "קליטת וואטסאפ: " + (if (intake(c).isBlank()) "לא הוגדר" else "מוגדר") + "\n" +
        "פקודות מ-Claude: " + (if (topic(c).isBlank()) "לא הוגדר" else "מוגדר") + "\n" +
        Net.status(c)
}
