package com.oferhed.crmnew

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * The settings in one file, for moving to a new phone. Only what is listed here: no AI keys, no sign-in, no tickets
 * (those are in Firebase) and nothing that belongs to this phone alone. It holds the family list and the sheet's
 * connection code, so it is for the user only.
 */
object Backup {
    const val SAVE = 58; const val OPEN = 59
    const val NAME = "hamoked-settings.json"

    /** Which settings go in the file: a file of settings, and which of its keys. */
    private val TAKE: List<Pair<String, (String) -> Boolean>> = listOf(
        "crmnew_profile" to { _ -> true },
        "crmnew_filter" to { k -> k in setOf("family", "familyPhones", "quietSec", "reopenDays", "openChat") },
        "crmnew_sheet" to { k -> k in setOf("url", "code") },
        "crmnew_ai" to { k -> k in setOf("rules", "mode", "transcriber", "gptModel", "strongCap") || k.startsWith("learn_") || k.startsWith("job_") },
        "crmnew_morning" to { k -> k in setOf("on", "hour") },
        "crmnew_archive" to { k -> k == "restored" },
        "crmnew" to { k -> k == "style" })

    fun make(c: Context): String {
        val all = JSONObject()
        for ((file, ok) in TAKE) all.put(file, JSONObject().apply {
            c.getSharedPreferences(file, Context.MODE_PRIVATE).all.forEach { (k, v) -> if (ok(k)) one(v)?.let { put(k, it) } } })
        return JSONObject().put("app", "hamoked").put("version", 1).put("settings", all).toString(1)
    }

    private fun one(v: Any?): JSONObject? = when (v) {
        is String -> JSONObject().put("t", "s").put("v", v)
        is Boolean -> JSONObject().put("t", "b").put("v", v)
        is Int -> JSONObject().put("t", "i").put("v", v)
        is Long -> JSONObject().put("t", "l").put("v", v)
        is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() }))
        else -> null
    }

    /** Puts the settings of the file in this phone. False when it is not such a file; then nothing changes. */
    fun put(c: Context, text: String): Boolean {
        val s = try { JSONObject(text).takeIf { it.optString("app") == "hamoked" }?.getJSONObject("settings") } catch (_: Exception) { null } ?: return false
        for ((file, ok) in TAKE) {
            val o = s.optJSONObject(file) ?: continue
            val e = c.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            for (k in o.keys()) if (ok(k)) o.optJSONObject(k)?.let { set(e, k, it) }
            e.commit()
        }
        return true
    }

    private fun set(e: SharedPreferences.Editor, k: String, o: JSONObject) { when (o.optString("t")) {
        "s" -> e.putString(k, o.optString("v")); "b" -> e.putBoolean(k, o.optBoolean("v"))
        "i" -> e.putInt(k, o.optInt("v")); "l" -> e.putLong(k, o.optLong("v"))
        "set" -> o.optJSONArray("v")?.let { a -> e.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet()) }
    } }

    fun write(c: Context, to: Uri): Boolean = try {
        c.contentResolver.openOutputStream(to, "wt")!!.use { it.write(make(c).toByteArray(Charsets.UTF_8)) }; true } catch (_: Exception) { false }
    fun read(c: Context, from: Uri): Boolean = try {
        put(c, c.contentResolver.openInputStream(from)!!.use { it.readBytes() }.toString(Charsets.UTF_8)) } catch (_: Exception) { false }
}
