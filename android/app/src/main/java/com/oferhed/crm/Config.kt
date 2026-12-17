package com.oferhed.crm

import android.content.Context
import org.json.JSONObject

/**
 * Everything the app needs to know about one person's CRM.
 * Filled once by scanning the setup QR from the CRM sheet (or pasting its text).
 *  app    - address of the CRM screen (GitHub Pages)
 *  intake - address that receives new WhatsApp messages (the intake Apps Script)
 *  topic  - secret push channel name: the CRM script sends "open this" commands here
 */
object Config {
    private const val PREFS = "crm_config"
    const val DEFAULT_APP = "https://oferhed-tech.github.io/crm/"
    const val PUSH_SERVER = "https://ntfy.sh"

    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun app(c: Context): String = p(c).getString("app", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_APP
    fun intake(c: Context): String = p(c).getString("intake", "") ?: ""
    fun topic(c: Context): String = p(c).getString("topic", "") ?: ""
    fun intakeOn(c: Context): Boolean = p(c).getBoolean("intakeOn", true)
    fun setIntakeOn(c: Context, on: Boolean) = p(c).edit().putBoolean("intakeOn", on).apply()

    fun isSet(c: Context) = intake(c).isNotBlank() || topic(c).isNotBlank()

    /** Accepts the JSON from the setup QR: {"app":"...","intake":"...","topic":"..."} */
    fun apply(c: Context, text: String): Boolean {
        return try {
            val j = JSONObject(text.trim())
            val e = p(c).edit()
            if (j.has("app")) e.putString("app", j.getString("app").trim())
            if (j.has("intake")) e.putString("intake", j.getString("intake").trim())
            if (j.has("topic")) e.putString("topic", j.getString("topic").trim())
            e.apply()
            true
        } catch (ex: Exception) {
            false
        }
    }

    fun summary(c: Context): String =
        "מסך: " + app(c) + "\n" +
        "קליטת וואטסאפ: " + (if (intake(c).isBlank()) "לא הוגדר" else "מוגדר") + "\n" +
        "פקודות מ-Claude: " + (if (topic(c).isBlank()) "לא הוגדר" else "מוגדר")
}
