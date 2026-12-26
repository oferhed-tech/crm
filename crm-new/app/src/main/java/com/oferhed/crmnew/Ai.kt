package com.oferhed.crmnew

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** The AI that judges messages: Gemini (the default, on Ofer's own paid key). */
object Ai {
    private fun prefs(c: Context) = c.getSharedPreferences("crmnew_ai", Context.MODE_PRIVATE)
    fun geminiKey(c: Context): String = prefs(c).getString("gemini", "") ?: ""
    fun setGeminiKey(c: Context, k: String) = prefs(c).edit().putString("gemini", k.trim()).apply()
    @Volatile var lastError: String = ""

    private val FALLBACK = listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-flash-latest", "gemini-flash-lite-latest")
    @Volatile private var models: List<String>? = null

    /** The flash models this key can use, newest first (asked from Google once); fixed list if that fails. */
    private fun models(key: String): List<String> {
        models?.let { return it }
        return try {
            val conn = java.net.URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 10000; conn.readTimeout = 15000
            conn.setRequestProperty("x-goog-api-key", key)
            if (conn.responseCode !in 200..299) return FALLBACK
            val arr = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optJSONArray("models") ?: return FALLBACK
            val found = (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { m -> (m.optJSONArray("supportedGenerationMethods")?.toString() ?: "").contains("generateContent") }
                .map { it.optString("name").removePrefix("models/") }
                .filter { it.contains("flash") && listOf("image", "tts", "audio", "live", "embedding", "exp", "preview").none { b -> it.contains(b) } }
            fun ver(n: String) = Regex("(\\d+(\\.\\d+)?)").find(n)?.value?.toDoubleOrNull() ?: 0.0
            val sorted = found.sortedWith(compareByDescending<String> { ver(it) }.thenBy { it.contains("lite") }.thenBy { it.length })
            (sorted + FALLBACK).distinct().take(6).also { models = it }
        } catch (e: Exception) { FALLBACK }
    }

    private const val RULES = """אתה ממיין הודעות וואטסאפ שהגיעו לעוזר של סגן ראש עיריית בת ים.
הוא מטפל בפניות של תושבים לעירייה, לפי 17 מחלקות: חינוך, תפו"ס (רק צהרונים), ארנונה וגבייה, חניה ותחבורה, הנדסה ובנייה, תשתיות, תברואה וסביבה, גינון, רווחה, פיקוח וביטחון, תרבות קהילה וספורט, דת ובתי כנסת, עסקים ורישוי, מנהל, לשכה.
קרא את כל ההודעות של השולח יחד והחלט:
- "request": יש בקשה, תלונה או שאלה שצריך לטפל בה (בעיה שמתוארת, כתובת, שם של בית ספר, "אפשר לעזור", "מתי יטפלו", נושא של אחת המחלקות).
- "noise": אין מה לטפל: תודה, ברכה, תגובה, מדבקה, תמונה בלי מילים, שיחה אישית או חברית.
- "unclear": אי אפשר לדעת.
ענה ב-JSON בלבד: {"verdict":"request|noise|unclear","why":"משפט קצר בעברית"}"""

    /** Returns (verdict, why). "retry" when Gemini could not be reached. */
    fun judge(c: Context, sender: String, texts: List<String>): Pair<String, String> {
        val key = geminiKey(c)
        val user = "שולח: תושב\nהודעות:\n" + texts.joinToString("\n") { "- " + it.take(1500) }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", RULES))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0))
            .toString()
        var lastBusy = ""
        for (model in models(key)) {
            try {
                val conn = java.net.URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "POST"; conn.connectTimeout = 10000; conn.readTimeout = 25000; conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setRequestProperty("x-goog-api-key", key)
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                conn.disconnect()
                if (code == 404) continue
                // busy or over the free limit: try the next model
                if (code == 429 || code >= 500) { lastBusy = "קוד $code"; continue }
                if (code !in 200..299) {
                    lastError = "Gemini קוד $code"
                    return if (code == 400 || code == 401 || code == 403) "unclear" to "המפתח של Gemini לא התקבל (קוד $code)" else "retry" to ""
                }
                val out = JSONObject(text).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
                val j = JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1))
                lastError = ""
                val v = j.optString("verdict")
                return (if (v in setOf("request", "noise", "unclear")) v else "unclear") to j.optString("why")
            } catch (e: java.net.SocketTimeoutException) {
                lastBusy = "זמן המתנה"; continue
            } catch (e: Exception) {
                lastError = "Gemini: " + (e.message ?: e.javaClass.simpleName).take(80)
                return "retry" to ""
            }
        }
        if (lastBusy.isNotEmpty()) { lastError = "Gemini עמוס כרגע ($lastBusy). ננסה שוב לבד"; return "retry" to "" }
        lastError = "לא נמצא מודל Gemini זמין"
        return "unclear" to lastError
    }

    /** A quick check of the key, for the settings screen. */
    fun test(c: Context): String {
        if (geminiKey(c).isBlank()) return "אין מפתח"
        val (v, why) = judge(c, "בדיקה", listOf("שלום, יש בור גדול בכביש ברחוב הרצל 10, מתי יתקנו?"))
        return when (v) {
            "request" -> "✓ המפתח עובד"
            "retry" -> "המפתח נשמר. $lastError"
            else -> if (why.contains("לא התקבל")) why else "✓ המפתח עובד (בדיקה: $v)"
        }
    }
}
