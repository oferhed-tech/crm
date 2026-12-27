package com.oferhed.crmnew

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini, on the user's own key. Everything sent is masked first (ID numbers, phones, mails,
 * addresses) and the resident's name is never sent.
 */
object Ai {
    private fun prefs(c: Context) = c.getSharedPreferences("crmnew_ai", Context.MODE_PRIVATE)
    fun geminiKey(c: Context): String = prefs(c).getString("gemini", "") ?: ""
    fun setGeminiKey(c: Context, k: String) = prefs(c).edit().putString("gemini", k.trim()).apply()
    fun claudeKey(c: Context): String = prefs(c).getString("claude", "") ?: ""
    fun setClaudeKey(c: Context, k: String) = prefs(c).edit().putString("claude", k.trim()).apply()
    fun gptKey(c: Context): String = prefs(c).getString("gpt", "") ?: ""
    fun setGptKey(c: Context, k: String) = prefs(c).edit().putString("gpt", k.trim()).apply()
    /** The GPT model to use; the user can change it in Settings. */
    fun gptModel(c: Context): String = (prefs(c).getString("gptModel", "") ?: "").ifBlank { "gpt-4o-mini" }
    fun setGptModel(c: Context, m: String) = prefs(c).edit().putString("gptModel", m.trim()).apply()
    fun anyKey(c: Context) = geminiKey(c).isNotBlank() || claudeKey(c).isNotBlank() || gptKey(c).isNotBlank()
    private fun has(c: Context, p: String) = when (p) { "claude" -> claudeKey(c).isNotBlank(); "gpt" -> gptKey(c).isNotBlank(); else -> geminiKey(c).isNotBlank() }
    val PROVIDERS = listOf("gemini" to "Gemini", "claude" to "Claude", "gpt" to "GPT")

    /** The jobs the AI does; each can go to Gemini or to Claude. Writing out voice messages is Gemini only. */
    val JOBS = listOf("filter" to "סינון: האם זו פנייה", "classify" to "סיווג למחלקה וסיכום", "draft" to "טיוטות תשובה והעברה",
        "task" to "עדיפות למשימות מנהל")

    /** gemini | claude | gpt | split (each job by its own choice). */
    fun mode(c: Context): String = prefs(c).getString("mode", "gemini") ?: "gemini"
    fun setMode(c: Context, m: String) = prefs(c).edit().putString("mode", m).apply()
    fun jobProvider(c: Context, job: String): String = prefs(c).getString("job_$job", "gemini") ?: "gemini"
    fun setJobProvider(c: Context, job: String, p: String) = prefs(c).edit().putString("job_$job", p).apply()

    /** Who does this job now, given the keys that exist. */
    fun providerFor(c: Context, job: String): String {
        val want = when (val m = mode(c)) { "split" -> jobProvider(c, job); else -> m }
        if (has(c, want)) return want
        return listOf("gemini", "claude", "gpt").firstOrNull { has(c, it) } ?: "gemini"
    }

    private fun askWith(c: Context, p: String, system: String, user: String, ms: Long) = when (p) {
        "claude" -> askClaude(c, system, user, ms); "gpt" -> askGpt(c, system, user, ms); else -> askGemini(c, system, user, ms)
    }
    @Volatile var lastError: String = ""
    @Volatile var lastTrail: String = ""

    private val FALLBACK = listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-flash-latest", "gemini-flash-lite-latest")
    @Volatile private var models: List<String>? = null

    /** The flash models this key can use, newest first (asked from Google once); fixed list if that fails. */
    private fun models(key: String): List<String> {
        models?.let { return it }
        return try {
            val conn = java.net.URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 5000; conn.readTimeout = 6000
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

    /** Who the app works for, in the user's own words (from the wizard), for every prompt. */
    private fun who(c: Context): String {
        val org = Profile.org(c)
        return (if (org.isBlank()) "אתה עוזר לאדם שמטפל בפניות של תושבים ולקוחות."
               else "אתה עוזר לאדם שמטפל בפניות, ב$org.") + rulesText(c) + "\n"
    }

    // ---------- what the AI learns from the user ----------

    /** The user's own rules, in his words (Settings). They go with every request. */
    fun rules(c: Context): String = prefs(c).getString("rules", "") ?: ""
    fun setRules(c: Context, v: String) = prefs(c).edit().putString("rules", v.trim().take(1500)).apply()
    private fun rulesText(c: Context) = rules(c).let { if (it.isBlank()) "" else "\nכללים שהמשתמש קבע, חשוב לפעול לפיהם:\n" + Filter.mask(it) }

    private const val KEEP = 25
    private fun examples(c: Context, k: String): List<Pair<String, String>> = try {
        val a = JSONArray(prefs(c).getString("learn_$k", "[]")); (0 until a.length()).map { val o = a.getJSONObject(it); o.getString("x") to o.getString("y") }
    } catch (e: Exception) { emptyList() }

    /** Remembers a correction (kind: "dept" or "request"), masked and without the name. The newest stay. On the phone only. */
    @Synchronized fun learn(c: Context, kind: String, text: String, name: String, answer: String) {
        val x = Journal.hide(text.replace('\n', ' ').trim().take(300), name).take(200)
        if (x.length < 4 || x == "-" || answer.isBlank()) return
        val list = (examples(c, kind).filter { it.first != x } + (x to answer)).takeLast(KEEP)
        prefs(c).edit().putString("learn_$kind", JSONArray().apply { list.forEach { put(JSONObject().put("x", it.first).put("y", it.second)) } }.toString()).apply()
    }
    fun learned(c: Context) = examples(c, "dept").size + examples(c, "request").size
    private fun exampleText(c: Context, kind: String, head: String): String {
        val e = examples(c, kind)
        return if (e.isEmpty()) "" else "\n$head\n" + e.joinToString("\n") { "- \"${it.first}\" ← ${it.second}" } + "\n"
    }

    @Volatile private var deptCache: Pair<Long, String>? = null

    /** The divisions and departments as the user set them in the app (cached for ten minutes). */
    private fun deptLines(c: Context): String {
        deptCache?.let { if (System.currentTimeMillis() - it.first < 600_000) return it.second }
        val d = Fs.depts(c) ?: return deptCache?.second ?: ""
        val ids = d.map { it.id }.toSet()
        val s = d.filter { it.parent.isEmpty() || it.parent !in ids }.joinToString("\n") { top ->
            fun full(x: Fs.Dept) = x.name + (if (x.about.isBlank()) "" else " (מטפלת ב: ${x.about.take(200)})")
            val kids = d.filter { it.parent == top.id }.map { full(it) }
            "- " + full(top) + (if (kids.isEmpty()) "" else ": " + kids.joinToString(", "))
        }
        deptCache = System.currentTimeMillis() to s
        return s
    }
    fun dropDepts() { deptCache = null }

    sealed class Res {
        class Ok(val j: JSONObject) : Res()
        object Busy : Res()
        class Bad(val why: String) : Res()
    }

    /** One JSON answer for a job, from the provider the user chose; the other one steps in when it is busy. */
    fun ask(c: Context, system: String, user: String, totalMs: Long = 45_000, job: String = "filter", wait: Boolean = false): Res {
        // background work goes one at a time with a breath in between; what the user asked for on the screen goes at once
        if (wait) synchronized(queue) {
            val gap = lastBg + 4_000 - System.currentTimeMillis()
            if (gap > 0) Thread.sleep(gap)
            try { return askNow(c, system, user, totalMs, job) } finally { lastBg = System.currentTimeMillis() }
        }
        return askNow(c, system, user, totalMs, job)
    }
    private val queue = Any()
    @Volatile private var lastBg = 0L

    /** A model that said its limit is reached rests until this time, so it is not asked for nothing. */
    private val resting = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun rest(model: String, body: String) {
        val secs = Regex("\"retryDelay\"\\s*:\\s*\"(\\d+)").find(body)?.groupValues?.get(1)?.toLongOrNull() ?: 60
        resting[model] = System.currentTimeMillis() + (if (body.contains("PerDay")) 60 * 60_000L else secs.coerceIn(5, 600) * 1000)
    }

    private fun askNow(c: Context, system: String, user: String, totalMs: Long, job: String): Res {
        val first = providerFor(c, job)
        val r = askWith(c, first, system, user, totalMs)
        if (r !is Res.Busy) return r
        val other = listOf("gemini", "claude", "gpt").firstOrNull { it != first && has(c, it) } ?: return r
        return askWith(c, other, system, user, totalMs / 2)
    }

    /** GPT (OpenAI), on the user's own key. The same masked text as the others get. */
    fun askGpt(c: Context, system: String, user: String, totalMs: Long = 45_000): Res {
        val key = gptKey(c)
        if (key.isBlank()) return Res.Bad("אין מפתח GPT")
        return try {
            val body = JSONObject().put("model", gptModel(c))
                .put("response_format", JSONObject().put("type", "json_object"))
                .put("messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system + "\nענה ב-JSON בלבד."))
                    .put(JSONObject().put("role", "user").put("content", user)))
            val conn = java.net.URL("https://api.openai.com/v1/chat/completions").openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 10_000; conn.readTimeout = totalMs.toInt().coerceAtLeast(15_000)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            if (code == 429 || code >= 500) { lastError = "GPT עמוס כרגע או שהמכסה נגמרה"; return Res.Busy }
            if (code !in 200..299) {
                val msg = try { JSONObject(text).getJSONObject("error").optString("message") } catch (e: Exception) { "" }
                lastTrail = "GPT: $code ${msg.take(80)}"; lastError = "GPT קוד $code"
                return Res.Bad(if (code == 401 || code == 403) "המפתח של GPT לא התקבל (קוד $code)" else "GPT קוד $code: ${msg.take(60)}")
            }
            val out = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
            lastTrail = "GPT: ✓"; lastError = ""
            Res.Ok(JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1)))
        } catch (e: java.net.SocketTimeoutException) { lastError = "GPT לא ענה בזמן"; Res.Busy
        } catch (e: Exception) { lastError = "GPT: " + (e.message ?: "").take(60); Res.Busy }
    }

    /** Writes out a voice message with OpenAI, when there is a GPT key and Gemini could not. */
    private fun transcribeGpt(c: Context, audio: ByteArray): String? {
        val key = gptKey(c)
        if (key.isBlank()) return null
        return try {
            val b = "----crm" + System.nanoTime()
            val out = java.io.ByteArrayOutputStream()
            fun w(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
            w("--$b\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nwhisper-1\r\n")
            w("--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voice.ogg\"\r\nContent-Type: audio/ogg\r\n\r\n")
            out.write(audio); w("\r\n--$b--\r\n")
            val conn = java.net.URL("https://api.openai.com/v1/audio/transcriptions").openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"; conn.doOutput = true; conn.connectTimeout = 10_000; conn.readTimeout = 60_000
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
            conn.outputStream.use { it.write(out.toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            if (code in 200..299) JSONObject(text).optString("text").trim().take(4000).ifBlank { null } else null
        } catch (e: Exception) { null }
    }

    /** Claude, on the user's own key. The same masked text as Gemini gets. */
    fun askClaude(c: Context, system: String, user: String, totalMs: Long = 45_000): Res {
        val key = claudeKey(c)
        if (key.isBlank()) return Res.Bad("אין מפתח Claude")
        return try {
            val body = JSONObject()
                .put("model", "claude-opus-5-6").put("max_tokens", 2000)
                .put("system", system + "\nענה ב-JSON בלבד, בלי שום טקסט לפניו או אחריו.")
                .put("output_config", JSONObject().put("effort", "low"))
                .put("fallbacks", "default")
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
            val conn = java.net.URL("https://api.anthropic.com/v1/messages").openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.connectTimeout = 10_000; conn.readTimeout = totalMs.toInt().coerceAtLeast(15_000)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-api-key", key)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            conn.setRequestProperty("anthropic-beta", "server-side-fallback-2026-07-01")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            if (code == 429 || code == 529 || code >= 500) { lastError = "Claude עמוס כרגע"; return Res.Busy }
            if (code !in 200..299) {
                val msg = try { JSONObject(text).getJSONObject("error").optString("message") } catch (e: Exception) { "" }
                lastTrail = "Claude: $code ${msg.take(80)}"; lastError = "Claude קוד $code"
                return Res.Bad(if (code == 401 || code == 403) "המפתח של Claude לא התקבל (קוד $code)" else "Claude קוד $code")
            }
            val j = JSONObject(text)
            if (j.optString("stop_reason") == "refusal") return Res.Bad("Claude לא ענה על זה")
            val parts = j.optJSONArray("content") ?: JSONArray()
            val out = (0 until parts.length()).map { parts.getJSONObject(it) }.filter { it.optString("type") == "text" }
                .joinToString("") { it.optString("text") }
            lastTrail = "Claude: ✓"; lastError = ""
            Res.Ok(JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1)))
        } catch (e: java.net.SocketTimeoutException) { lastError = "Claude לא ענה בזמן"; Res.Busy
        } catch (e: Exception) { lastError = "Claude: " + (e.message ?: "").take(60); Res.Busy }
    }

    /** Writes out a voice message (Gemini, or GPT if chosen; Claude does not take audio). Null when it can't now. */
    fun transcribe(c: Context, audio: ByteArray, mime: String): String? {
        if (transcriber(c) == "gpt") return transcribeGpt(c, audio) ?: transcribeGemini(c, audio, mime)
        return transcribeGemini(c, audio, mime) ?: transcribeGpt(c, audio)
    }

    /** gemini (default) | gpt: who writes out voice messages. */
    fun transcriber(c: Context): String = prefs(c).getString("transcriber", "gemini") ?: "gemini"
    fun setTranscriber(c: Context, p: String) = prefs(c).edit().putString("transcriber", p).apply()

    /** True when the last Gemini write-out failed because Gemini was busy or over its free limit. */
    @Volatile var transcribeBusy = false

    private fun transcribeGemini(c: Context, audio: ByteArray, mime: String): String? {
        val key = geminiKey(c)
        transcribeBusy = false
        if (key.isBlank()) return null
        for (model in models(key).take(3)) {
            try {
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
                        .put(JSONObject().put("text", "כתוב מילה במילה מה נאמר בהקלטה, בשפה שבה נאמר. בלי הקדמה ובלי הסבר. אם אין דיבור, כתוב: (אין דיבור)"))
                        .put(JSONObject().put("inlineData", JSONObject().put("mimeType", mime)
                            .put("data", android.util.Base64.encodeToString(audio, android.util.Base64.NO_WRAP)))))))
                    .put("generationConfig", JSONObject().put("temperature", 0))
                val conn = java.net.URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "POST"; conn.doOutput = true; conn.connectTimeout = 10_000; conn.readTimeout = 60_000
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setRequestProperty("x-goog-api-key", key)
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                conn.disconnect()
                if (code !in 200..299) { if (code == 429 || code == 503 || code == 500) transcribeBusy = true; continue }
                val parts = JSONObject(text).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                transcribeBusy = false
                return (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }.trim().take(4000)
            } catch (_: Exception) {}
        }
        return null
    }

    /** One JSON answer from Gemini, trying the next model when one is busy. */
    fun askGemini(c: Context, system: String, user: String, totalMs: Long = 45_000): Res {
        val key = geminiKey(c)
        if (key.isBlank()) return Res.Bad("אין מפתח Gemini")
        val until = System.currentTimeMillis() + totalMs
        val trail = ArrayList<String>()
        var busy = false
        for (model in models(key)) {
            val left = until - System.currentTimeMillis()
            if (left < 3000) { trail.add("נגמר הזמן"); busy = true; break }
            if ((resting[model] ?: 0) > System.currentTimeMillis()) { trail.add("$model: במנוחה, המכסה שלו נגמרה כרגע"); busy = true; continue }
            val gen = JSONObject().put("responseMimeType", "application/json").put("temperature", 0.2)
            if (model.startsWith("gemini-2.5")) gen.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user)))))
                .put("generationConfig", gen).toString()
            try {
                val conn = java.net.URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "POST"; conn.doOutput = true
                conn.connectTimeout = minOf(8000L, left).toInt(); conn.readTimeout = minOf(20000L, left).toInt()
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setRequestProperty("x-goog-api-key", key)
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                conn.disconnect()
                if (code !in 200..299) {
                    val msg = try { JSONObject(text).getJSONObject("error").optString("message") } catch (e: Exception) { "" }
                    trail.add("$model: $code ${msg.take(70)}".trim())
                    if (code == 404) continue
                    if (code == 429) rest(model, text)
                    if (code == 429 || code >= 500) { busy = true; continue }
                    lastTrail = trail.joinToString("\n"); lastError = "Gemini קוד $code"
                    return Res.Bad(if (code == 400 || code == 401 || code == 403) "המפתח של Gemini לא התקבל (קוד $code)" else "Gemini קוד $code")
                }
                val ps = JSONObject(text).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                val out = (0 until ps.length()).map { ps.getJSONObject(it) }.filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }
                val j = JSONObject(out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1))
                trail.add("$model: ✓")
                lastTrail = trail.joinToString("\n"); lastError = ""
                return Res.Ok(j)
            } catch (e: java.net.SocketTimeoutException) {
                trail.add("$model: לא ענה בזמן"); busy = true
            } catch (e: Exception) {
                trail.add("$model: ${(e.message ?: e.javaClass.simpleName).take(60)}"); busy = true
            }
        }
        lastTrail = trail.joinToString("\n")
        if (busy) { lastError = "Gemini עמוס כרגע או שהמכסה החינמית נגמרה. ננסה שוב לבד"; return Res.Busy }
        lastError = "לא נמצא מודל Gemini זמין"
        return Res.Bad(lastError)
    }

    // ---------- is it a request ----------

    /** Returns (verdict, why): request | noise | unclear | retry. */
    fun judge(c: Context, sender: String, texts: List<String>, totalMs: Long = 60_000): Pair<String, String> {
        val system = who(c) + """
קרא את כל ההודעות של השולח יחד והחלט:
- "request": יש בקשה, תלונה או שאלה שצריך לטפל בה (בעיה שמתוארת, מקום, "אפשר לעזור", "מתי יטפלו", נושא של אחת המחלקות).
- "noise": אין מה לטפל: תודה, ברכה, תגובה, מדבקה, תמונה בלי מילים, שיחה אישית או חברית, פרסומת או ניוזלטר.
- "unclear": אי אפשר לדעת.
המחלקות:
""" + deptLines(c) + exampleText(c, "request", "החלטות קודמות של המשתמש על הודעות דומות. פעל לפיהן:") + """
ענה ב-JSON בלבד: {"verdict":"request|noise|unclear","why":"משפט קצר בעברית"}"""
        val user = "שולח: תושב\nהודעות:\n" + texts.joinToString("\n") { "- " + it.take(1500) }
        return when (val r = ask(c, system, user, totalMs, "filter", wait = true)) {
            is Res.Ok -> { val v = r.j.optString("verdict"); (if (v in setOf("request", "noise", "unclear")) v else "unclear") to r.j.optString("why") }
            is Res.Busy -> "retry" to ""
            is Res.Bad -> "unclear" to r.why
        }
    }

    /**
     * Someone whose ticket was closed writes again: is it the same matter, or a new one?
     * "same", "new", or "new" when the answer is unclear (a new ticket is the safe default).
     */
    fun sameTopic(c: Context, summary: String, place: String, texts: List<String>): String {
        if (!anyKey(c) || summary.isBlank()) return "new"
        val system = who(c) + """
לתושב הייתה פנייה שנסגרה. עכשיו הוא כתב שוב. האם ההודעות החדשות הן המשך של אותו נושא, או נושא אחר?
"same": אותו עניין (עדכון, שאלה על אותה בעיה, הבעיה חזרה).
"new": בקשה או בעיה אחרת.
אם לא ברור, ענה "new".
ענה ב-JSON בלבד: {"topic":"same|new"}"""
        val user = "הפנייה שנסגרה: " + summary.take(400) + (if (place.isNotBlank()) " ($place)" else "") +
            "\nההודעות החדשות:\n" + texts.joinToString("\n") { "- " + it.take(1200) }
        return when (val r = ask(c, system, user, 40_000, "classify", wait = true)) {
            is Res.Ok -> if (r.j.optString("topic") == "same") "same" else "new"
            else -> "new"
        }
    }

    // ---------- "מה לעשות": next steps for a ticket ----------

    /** Two or three short next steps for the user, from the conversation. Empty when no AI answers. */
    fun nextSteps(c: Context, name: String, summary: String, texts: List<String>): List<String> {
        if (!anyKey(c)) return emptyList()
        val system = who(c) + """
אתה עוזר למשתמש לטפל בפנייה של תושב. קרא את ההתכתבות והצע 2 או 3 פעולות המשך קצרות ומעשיות שהמשתמש יעשה בעצמו.
כל פעולה: משפט קצר שמתחיל בפועל, עד 8 מילים, עם שם האדם או המחלקה אם ידוע. למשל: "לדבר עם משה כהן", "להעביר למחלקת חינוך את הבקשה".
אל תמציא פרטים שלא מופיעים. ענה ב-JSON בלבד: {"steps":["...","..."]}"""
        val user = "התושב: " + Filter.mask(name) + "\nסיכום: " + Filter.mask(summary).take(400) +
            "\nההודעות האחרונות:\n" + texts.takeLast(12).joinToString("\n") { "- " + Filter.mask(it).take(600) }
        return when (val r = ask(c, system, user, 40_000, "classify")) {
            is Res.Ok -> r.j.optJSONArray("steps")?.let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() }.take(3) } ?: emptyList()
            else -> emptyList()
        }
    }

    // ---------- meeting protocol from a recording (Gemini) ----------

    private fun geminiPost(url: String, key: String, body: ByteArray, type: String, headers: Map<String, String> = emptyMap(), readMs: Int = 300_000): Pair<Int, String> {
        val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "POST"; conn.doOutput = true; conn.connectTimeout = 15_000; conn.readTimeout = readMs
        conn.setRequestProperty("Content-Type", type); conn.setRequestProperty("x-goog-api-key", key)
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        conn.setFixedLengthStreamingMode(body.size)
        conn.outputStream.use { it.write(body) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        val up = conn.getHeaderField("x-goog-upload-url") ?: ""
        conn.disconnect()
        return code to (if (up.isNotEmpty()) up else text)
    }

    /** Uploads a big recording to Gemini's file store; returns its uri, or null. */
    private fun uploadToGemini(key: String, audio: java.io.File, mime: String): String? = try {
        val start = geminiPost("https://generativelanguage.googleapis.com/upload/v1beta/files", key,
            JSONObject().put("file", JSONObject().put("display_name", "meeting")).toString().toByteArray(), "application/json",
            mapOf("X-Goog-Upload-Protocol" to "resumable", "X-Goog-Upload-Command" to "start",
                "X-Goog-Upload-Header-Content-Length" to audio.length().toString(), "X-Goog-Upload-Header-Content-Type" to mime), 60_000)
        if (start.first !in 200..299 || !start.second.startsWith("http")) null else {
            val done = geminiPost(start.second, key, audio.readBytes(), mime,
                mapOf("X-Goog-Upload-Command" to "upload, finalize", "X-Goog-Upload-Offset" to "0"))
            val file = JSONObject(done.second).getJSONObject("file")
            var state = file.optString("state"); val name = file.optString("name"); val uri = file.optString("uri")
            var tries = 0
            while (state == "PROCESSING" && tries < 60) {
                Thread.sleep(5_000); tries++
                val conn = java.net.URL("https://generativelanguage.googleapis.com/v1beta/$name").openConnection() as java.net.HttpURLConnection
                conn.setRequestProperty("x-goog-api-key", key); conn.connectTimeout = 15_000; conn.readTimeout = 30_000
                state = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }).optString("state"); conn.disconnect()
            }
            if (state == "ACTIVE" || state.isEmpty()) uri else null
        }
    } catch (e: Exception) { null }

    /** What Gemini wrote about a recorded call: one line for the journal, a summary, and what was said. */
    data class Call(val line: String, val summary: String, val transcript: String)
    /** True when the last call was not written out because Gemini was busy (worth another try). */
    @Volatile var callBusy = false

    /** Takes the three parts out of the answer; an answer without the headings is all summary. */
    fun parseCall(t: String): Call {
        val x = t.replace("**", "").trim()
        val m = Regex("(?s)^\\s*בקצרה:\\s*(.*?)\\s*\\n\\s*סיכום:\\s*(.*?)(?:\\s*\\n\\s*תמלול:\\s*(.*))?$").find(x) ?: return Call("", x.take(1500), "")
        return Call(m.groupValues[1].replace('\n', ' ').trim().take(300), m.groupValues[2].trim().take(1500), m.groupValues[3].trim().take(30_000))
    }

    /** One line, a short summary and a transcript (in Hebrew) of a recorded phone call. Null when Gemini can't make one now. */
    fun callSummary(c: Context, audio: java.io.File, mime: String): Call? {
        callBusy = false
        val key = geminiKey(c)
        if (key.isBlank() || !audio.exists() || audio.length() < 1000) return null
        val prompt = """זו הקלטה של שיחת טלפון בין מי שמטפל בפניות לבין תושב. ענה בטקסט רגיל, בעברית, בלי Markdown, בדיוק בשלושת החלקים האלה:
בקצרה: משפט אחד, עד 20 מילים: מה עלה ומה סוכם
סיכום: 2 עד 4 משפטים: מה התושב ביקש או סיפר, מה נאמר לו, ומה סוכם להמשך (מי, מה, עד מתי) אם נאמר
תמלול:
מה נאמר, מילה במילה, כל דובר בשורה חדשה
אל תמציא פרטים. אם אין בשיחה שום בקשה, כתוב בסיכום שזו שיחה חברית בלי בקשה. אם אין דיבור, כתוב בקצרה ובסיכום: (אין דיבור בהקלטה)""" + rulesText(c)
        val part = if (audio.length() < 14_000_000) JSONObject().put("inlineData", JSONObject().put("mimeType", mime)
                .put("data", android.util.Base64.encodeToString(audio.readBytes(), android.util.Base64.NO_WRAP)))
            else JSONObject().put("fileData", JSONObject().put("mimeType", mime).put("fileUri", uploadToGemini(key, audio, mime) ?: return null))
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
                .put(JSONObject().put("text", prompt)).put(part))))
            .put("generationConfig", JSONObject().put("temperature", 0.2)).toString().toByteArray(Charsets.UTF_8)
        for (model in models(key).take(3)) {
            try {
                val r = geminiPost("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent", key, body, "application/json; charset=utf-8")
                if (r.first !in 200..299) { if (r.first == 429 || r.first >= 500) callBusy = true; continue }
                val parts = JSONObject(r.second).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                val t = (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }.trim()
                if (t.isNotEmpty()) { callBusy = false; return parseCall(t) }
            } catch (_: Exception) { callBusy = true }
        }
        return null
    }

    /** A protocol (in Hebrew) of a recorded meeting. Null when Gemini can't make one now. */
    fun protocol(c: Context, audio: java.io.File, mime: String, title: String, whenText: String): String? {
        val key = geminiKey(c)
        if (key.isBlank() || !audio.exists() || audio.length() < 1000) return null
        val prompt = """זו הקלטה של פגישה בשם "$title" ($whenText). כתוב פרוטוקול מסודר בעברית, בטקסט רגיל בלי סימני Markdown:
משתתפים (רק מי שנאמר שמו בהקלטה)
נושאים שעלו, בקצרה
החלטות
משימות להמשך: מה, מי אחראי, עד מתי (אם נאמר)
אל תמציא פרטים שלא נאמרו. אם אין דיבור בהקלטה, כתוב רק: (אין דיבור בהקלטה)"""
        val part = if (audio.length() < 14_000_000) JSONObject().put("inlineData", JSONObject().put("mimeType", mime)
                .put("data", android.util.Base64.encodeToString(audio.readBytes(), android.util.Base64.NO_WRAP)))
            else JSONObject().put("fileData", JSONObject().put("mimeType", mime).put("fileUri", uploadToGemini(key, audio, mime) ?: return null))
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
                .put(JSONObject().put("text", prompt)).put(part))))
            .put("generationConfig", JSONObject().put("temperature", 0.2)).toString().toByteArray(Charsets.UTF_8)
        for (model in models(key).take(3)) {
            try {
                val r = geminiPost("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent", key, body, "application/json; charset=utf-8")
                if (r.first !in 200..299) continue
                val parts = JSONObject(r.second).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                val t = (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }.trim()
                if (t.isNotEmpty()) return t
            } catch (_: Exception) {}
        }
        return null
    }

    // ---------- department, summary, urgency ----------

    data class Enrich(val div: String, val dep: String, val summary: String, val urgent: Boolean, val solved: Boolean, val request: Boolean = true, val now: String = "")

    /** Which division and department, a one-line summary, and whether it is urgent. Null when Gemini can't answer now. */
    fun enrich(c: Context, texts: List<String>, journal: String = ""): Enrich? {
        val system = who(c) + """
לפניך שיחה עם תושב (ההודעות של מי שמטפל מסומנות "אני:").
1. שייך את הפנייה לאגף ולמחלקה מהרשימה בלבד. אם לאגף אין מחלקות, dep ריק. אם אין התאמה, div ריק.
2. כתוב שורת סיכום אחת, קצרה, בעברית, בלי שמות: מה התושב מבקש.
3. urgent: true רק בסכנה, בטיחות, או משהו שחייב טיפול היום.
4. solved: true אם ההודעה האחרונה של התושב אומרת שהעניין טופל או מודה על הטיפול.
5. request: true אם יש בשיחה בקשה, שאלה, תלונה או עניין שצריך טיפול בעבודה. false אם זו רק שיחה חברית או אישית (ברכות, דרישת שלום, חדשות אישיות, בדיחות) בלי שום בקשה. רק תמונות, סטיקרים או ברכות בלי שום טקסט של בקשה: false. אם יש ספק, true.
6. now: "מצב עכשיו" של הטיפול, לפי יומן הטיפול והשיחה. $NOW_RULE
האגפים והמחלקות (ב-div וב-dep כתוב רק את השם, בלי הסוגריים):
""" + deptLines(c) + exampleText(c, "dept", "תיקונים קודמים של המשתמש: מה הייתה הפנייה, ולאיזו מחלקה היא שייכת. פעל לפיהם:") + """
ענה ב-JSON בלבד: {"div":"","dep":"","summary":"","urgent":false,"solved":false,"request":true,"now":""}"""
        val user = (if (journal.isBlank()) "" else "יומן הטיפול:\n$journal\n\n") + "השיחה:\n" + texts.takeLast(30).joinToString("\n") { it.take(800) }
        val r = ask(c, system, user, job = "classify", wait = true) as? Res.Ok ?: return null
        return Enrich(r.j.optString("div"), r.j.optString("dep"), r.j.optString("summary").take(200),
            r.j.optBoolean("urgent"), r.j.optBoolean("solved"), r.j.optBoolean("request", true), r.j.optString("now").trim().take(400))
    }

    // ---------- the journal ----------

    private const val NOW_RULE = "משפט אחד או שניים, עד 25 מילים, בעברית פשוטה: מה נעשה, אצל מי זה עכשיו, ומה הצעד הבא אם ידוע. השורות המאוחרות ביומן קובעות. אל תמציא פרטים. אם צריך להזכיר את התושב כתוב [התושב]."

    /** One line for a WhatsApp exchange the user had, and (with [withNow]) "מצב עכשיו" in the same request. */
    fun exchange(c: Context, talk: List<String>, journal: String, summary: String, withNow: Boolean): Res = ask(c, who(c) + """
לפניך קטע מהתכתבות בוואטסאפ. "אני" הוא המשתמש שמטפל בפנייה.
line: משפט אחד קצר ליומן הטיפול, עד 20 מילים, בגוף ראשון ובלשון עבר: מה כתבתי, ומה התושב ענה אם זה חשוב. למשל: "כתבתי ל[התושב] שהגינון מגיעים ביום שלישי, והוא אישר." שמור על תאריכים, שעות והבטחות. אל תמציא פרטים. אם צריך להזכיר את התושב כתוב [התושב].
""" + (if (withNow) "now: מצב הטיפול עכשיו, לפי היומן וההתכתבות. $NOW_RULE\nענה ב-JSON בלבד: {\"line\":\"\",\"now\":\"\"}" else "ענה ב-JSON בלבד: {\"line\":\"\"}"),
        "הפנייה: " + Filter.mask(summary).take(300) + "\n\nיומן הטיפול עד עכשיו:\n$journal\n\nההתכתבות:\n" + talk.joinToString("\n"), 45_000, "classify", wait = true)

    /** "מצב עכשיו" from the whole journal. */
    fun stateNow(c: Context, journal: String, summary: String): Res = ask(c, who(c) + """
לפניך יומן הטיפול בפנייה, מהישן לחדש. כתוב את "מצב עכשיו". $NOW_RULE
ענה ב-JSON בלבד: {"now":""}""", "הפנייה: " + Filter.mask(summary).take(300) + "\n\nיומן הטיפול:\n$journal", 45_000, "classify", wait = true)

    // ---------- drafts ----------

    /** A short reply the user can edit and send himself. Null when Gemini can't answer now. */
    fun draft(c: Context, texts: List<String>, firstName: String): String? {
        val system = who(c) + """
כתוב טיוטת תשובה קצרה בוואטסאפ לתושב, בעברית, בגוף ראשון, בנימוס ובלי הבטחות שאי אפשר לעמוד בהן.
שתיים עד שלוש שורות. בלי חתימה. אל תמציא עובדות, תאריכים או שמות של עובדים.
ענה ב-JSON בלבד: {"text":"..."}"""
        val user = "שם פרטי של התושב: ${firstName.ifBlank { "(לא ידוע)" }}\nהשיחה:\n" + texts.takeLast(25).joinToString("\n") { it.take(800) }
        val r = ask(c, system, user, job = "draft") as? Res.Ok ?: return null
        return r.j.optString("text").takeIf { it.isNotBlank() }
    }

    /** A short note to a department contact, with what the resident asks. */
    fun transferNote(c: Context, texts: List<String>, dept: String): String? {
        val system = who(c) + """
כתוב הודעת וואטסאפ קצרה לאיש קשר במחלקת $dept: מה התושב מבקש ומה צריך מהמחלקה. בגוף ראשון, בנימוס, עד שלוש שורות, בלי חתימה ובלי פרטים מזהים.
ענה ב-JSON בלבד: {"text":"..."}"""
        val r = ask(c, system, texts.takeLast(25).joinToString("\n") { it.take(800) }, job = "draft") as? Res.Ok ?: return null
        return r.j.optString("text").takeIf { it.isNotBlank() }
    }

    // ---------- a manager task ----------

    /** prio urgent | normal | later, and the due date in words if there is one. Null when Gemini can't answer. */
    fun task(c: Context, text: String): Pair<String, String>? {
        val system = who(c) + """
זו הודעה מהמנהל. קבע עדיפות: "urgent" (דחוף, היום, מיד), "normal" (רגיל), "later" (כשיהיה זמן).
אם יש תאריך יעד, כתוב אותו במילים קצרות ("מחר", "יום ה'", "28/12"), אחרת ריק.
ענה ב-JSON בלבד: {"prio":"urgent|normal|later","due":""}"""
        val r = ask(c, system, text.take(1500), 25_000, "task", wait = true) as? Res.Ok ?: return null
        val p = r.j.optString("prio")
        return (if (p in setOf("urgent", "normal", "later")) p else "normal") to r.j.optString("due").take(30)
    }

    // ---------- a voice command ----------

    /** What a short spoken command asks. The person's name is already replaced by "[שם]". */
    fun voice(c: Context, said: String): JSONObject? {
        val system = """אתה מפענח פקודה קולית קצרה לאפליקציית פניות בעברית. שם האדם הוחלף ב-[שם].
פעולות: "open" (פתיחת פנייה חדשה), "close" (סגירה), "status" (העברה לשלב), "note" (הערה), "reminder" (תזכורת), "transfer" (העברה למחלקה), "task" (משימת מנהל חדשה), "unknown".
שלבים: new (חדשה), work (בטיפול), dept (אצל מחלקה), res (מחכה לתושב), closed (סגורה).
המחלקות:
""" + deptLines(c) + """
when: מתי התזכורת במילים כפי שנאמרו ("מחר ב-9", "בעוד שעתיים"), אחרת ריק. text: תוכן ההערה, התזכורת, המשימה או נושא הפנייה.
ענה ב-JSON בלבד: {"action":"","status":"","dept":"","text":"","when":""}"""
        val r = ask(c, system, said.take(500), 20_000, "voice") as? Res.Ok ?: return null
        return r.j
    }

    /** A quick check of the key, for the settings screen. */
    fun test(c: Context): String {
        if (!anyKey(c)) return "אין מפתח"
        val (v, why) = judge(c, "בדיקה", listOf("שלום, יש בור גדול בכביש ליד הבית שלי, מתי יתקנו?"), 20_000)
        val head = when (v) {
            "request" -> "✓ המפתח עובד"
            "retry" -> "המפתח נשמר. $lastError"
            else -> if (why.contains("לא התקבל")) why else "✓ המפתח עובד (בדיקה: $v)"
        }
        return if (v == "request") head else head + "\n" + lastTrail
    }
}
