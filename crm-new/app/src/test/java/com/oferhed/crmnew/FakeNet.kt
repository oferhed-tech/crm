package com.oferhed.crmnew

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler

/** The internet of the tests: a small Firestore in memory, and a Gemini that answers what the test decides. Nothing real is called. */
object FakeNet {
    val docs = LinkedHashMap<String, JSONObject>()
    var firestoreDown = false
    /** What the cloud never accepts. */
    var refuse = ""
    /** The user was taken off the list: his place is closed, and his invitation is not there. */
    var blocked = false
    /** The engine for recordings: code and words. */
    var scribe: () -> Pair<Int, String> = { 503 to "busy" }
    /** (key, model, the resident's words) -> code and verdict. */
    var gemini: (String, String, String) -> Pair<Int, String> = { _, _, _ -> 200 to "request" }
    val asked = ArrayList<Triple<String, String, String>>()
    var sheet: () -> Pair<Int, String> = { 200 to "{\"ok\":true}" }
    /** The last thing the app sent to the sheet's script. */
    var sent = JSONObject()
    /** Gemini's whole answer for a request, when a test needs more than a verdict. */
    var text: (String) -> String? = { null }
    /** Microsoft: (address, form) -> answer. */
    var microsoft: (String, String) -> Pair<Int, String> = { _, _ -> 500 to "{}" }

    fun reset() { docs.clear(); firestoreDown = false; refuse = ""; blocked = false; scribe = { 503 to "busy" }; asked.clear(); gemini = { _, _, _ -> 200 to "request" }; text = { null }; sent = JSONObject(); microsoft = { _, _ -> 500 to "{}" }; sheet = { 200 to "{\"ok\":true}" } }
    fun tickets() = docs.filterKeys { it.contains("/tickets/") }.values.map { it.getJSONObject("fields") }
    fun messages() = docs.filterKeys { it.contains("/messages/") }.values.map { it.getJSONObject("fields") }

    private fun answer(method: String, url: String, body: String, key: String): Pair<Int, String> {
        if (url.contains("generativelanguage")) {
            if (url.contains("/models?")) return 500 to ""
            val model = url.substringAfter("/models/").substringBefore(":")
            synchronized(asked) { asked.add(Triple(key, model, body)) }
            if (model == "gemini-transcribe-1") { val (n, w) = scribe()
                return n to if (n != 200) "{\"error\":{\"message\":\"$w\"}}" else JSONObject().put("candidates", JSONArray().put(JSONObject().put("content", JSONObject().put("parts",
                    JSONArray().put(JSONObject().put("audioTranscription", JSONObject().put("text", w))))))).toString() }
            val (code, v) = gemini(key, model, body)
            val out = JSONObject().put("verdict", v).put("why", "בדיקה").put("topic", "same").put("priority", "normal")
            return code to if (code != 200) JSONObject().put("error", JSONObject().put("message", "no " + v)).toString() else JSONObject().put("candidates", JSONArray().put(JSONObject().put("content",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text(body) ?: out.toString())))))).toString()
        }
        if (url.contains("script.google")) { sent = JSONObject(body); return sheet() }
        if (url.contains("microsoft")) return microsoft(url, body)
        if (url.contains("securetoken") || url.contains("identitytoolkit")) return 200 to "{\"id_token\":\"t\",\"refresh_token\":\"r\",\"user_id\":\"u\",\"expires_in\":\"3600\"}"
        if (firestoreDown) throw IOException("down")
        val path = url.substringAfter("/v1/").substringBefore("?")
        if (blocked) return (if (path.contains("/invites/")) 404 else 403) to "{}"
        return synchronized(docs) { when {
            path.endsWith(":runQuery") -> {
                val q = JSONObject(body).getJSONObject("structuredQuery")
                val coll = q.getJSONArray("from").getJSONObject(0).getString("collectionId")
                val f = q.optJSONObject("where")?.optJSONObject("fieldFilter")
                val a = JSONArray()
                docs.filterKeys { it.contains("/$coll/") }.values.filter { d -> f == null ||
                    d.getJSONObject("fields").optJSONObject(f.getJSONObject("field").getString("fieldPath"))?.toString() == f.getJSONObject("value").toString() }
                    .forEach { a.put(JSONObject().put("document", it)) }
                200 to a.toString()
            }
            path.endsWith(":batchGet") -> {
                val names = JSONObject(body).getJSONArray("documents")
                200 to JSONArray((0 until names.length()).map { n -> docs[names.getString(n)]?.let { JSONObject().put("found", it) } ?: JSONObject().put("missing", names.getString(n)) }).toString()
            }
            path.endsWith(":commit") -> if (refuse.isNotEmpty() && body.contains(refuse)) 400 to "{}" else commit(JSONObject(body).getJSONArray("writes"))
            method == "DELETE" -> { docs.remove(path); 200 to "{}" }
            method == "GET" -> {
                val d = docs[path]
                if (d != null) 200 to d.toString()
                else if (path.count { it == '/' } % 2 == 1) 200 to JSONObject().put("documents", JSONArray(docs.filterKeys { it.startsWith("$path/") }.values.toList())).toString()
                else 404 to "{}"
            }
            else -> { docs[path] = JSONObject(body).put("name", path).put("updateTime", "2026-01-01T00:00:00Z"); 200 to docs[path].toString() }
        } }
    }

    private fun commit(w: JSONArray): Pair<Int, String> {
        val all = (0 until w.length()).map { w.getJSONObject(it) }
        for (x in all) { val u = x.optJSONObject("update") ?: continue
            val e = x.optJSONObject("currentDocument") ?: continue
            if (e.has("exists") && e.getBoolean("exists") != docs.containsKey(u.getString("name"))) return (if (e.getBoolean("exists")) 404 else 409) to "{}" }
        for (x in all) {
            if (x.has("delete")) { docs.remove(x.getString("delete")); continue }
            val u = x.getJSONObject("update"); val name = u.getString("name")
            val d = docs.getOrPut(name) { JSONObject().put("name", name).put("updateTime", "2026-01-01T00:00:00Z").put("createTime", Fs.ts(System.currentTimeMillis())).put("fields", JSONObject()) }
            val f = d.getJSONObject("fields"); val new = u.getJSONObject("fields")
            new.keys().forEach { f.put(it, new.get(it)) }
            x.optJSONObject("updateMask")?.getJSONArray("fieldPaths")?.let { m -> for (i in 0 until m.length()) if (!new.has(m.getString(i))) f.remove(m.getString(i)) }
            val tr = x.optJSONArray("updateTransforms") ?: JSONArray()
            for (i in 0 until tr.length()) { val t = tr.getJSONObject(i); val k = t.getString("fieldPath")
                t.optJSONObject("increment")?.let { f.put(k, JSONObject().put("integerValue", ((f.optJSONObject(k)?.optString("integerValue")?.toLongOrNull() ?: 0) + it.getString("integerValue").toLong()).toString())) }
                t.optJSONObject("appendMissingElements")?.let { m ->
                    val old = f.optJSONObject(k)?.optJSONObject("arrayValue")?.optJSONArray("values") ?: JSONArray(); val add = m.getJSONArray("values")
                    for (j in 0 until add.length()) if ((0 until old.length()).none { old.get(it).toString() == add.get(j).toString() }) old.put(add.get(j))
                    f.put(k, JSONObject().put("arrayValue", JSONObject().put("values", old))) } }
        }
        return 200 to "{}"
    }

    private class Conn(u: URL) : HttpURLConnection(u) {
        private val out = ByteArrayOutputStream()
        private var res: Pair<Int, String>? = null
        private var key = ""
        private fun go() = res ?: answer(requestMethod, url.toString(), out.toString("UTF-8"), key).also { res = it }
        override fun setRequestProperty(k: String, v: String) { if (k == "x-goog-api-key") key = v }
        override fun getOutputStream() = out
        override fun getResponseCode() = go().first
        override fun getInputStream() = ByteArrayInputStream(go().second.toByteArray())
        override fun getErrorStream() = ByteArrayInputStream(go().second.toByteArray())
        override fun getHeaderField(n: String?): String? = null
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun setRequestMethod(m: String) { method = m }
    }

    private var on = false
    fun install() {
        if (on) return
        on = true
        URL.setURLStreamHandlerFactory { p -> if (p == "https") object : URLStreamHandler() { override fun openConnection(u: URL): URLConnection = Conn(u) } else null }
    }
}
