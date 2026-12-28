package com.oferhed.crmnew

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Recordings (voice messages and recorded calls) that Gemini could not write out when they came. The message is already in its place,
 * without the words. It is tried again after 5, 15 and 60 minutes, then every 3 hours, 12 hours in all; when the daily quota ended,
 * once more after it starts again. The words take their place in the same message. After that a button on the ticket tries again.
 */
object Later {
    private const val HOURS = 12 * 3_600_000L
    private const val KEEP = 14 * 24 * 3_600_000L
    private const val OFF = Long.MAX_VALUE / 2
    const val WAITS = "(מחכה לתמלול)"

    private fun p(c: Context) = c.getSharedPreferences("crmnew_later", Context.MODE_PRIVATE)
    private val lock = Any()
    private fun load(c: Context) = try { JSONArray(p(c).getString("jobs", "[]")) } catch (_: Exception) { JSONArray() }
    private fun list(c: Context) = load(c).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun change(c: Context, f: (List<JSONObject>) -> List<JSONObject>) = synchronized(lock) { p(c).edit().putString("jobs", JSONArray(f(list(c)).takeLast(300)).toString()).commit(); Unit }

    /** The id of the message the words belong to. */
    fun idOf(sender: String, text: String, pkg: String, at: Long) = Fs.item(sender, text, pkg, at).getString("id")

    /** [kind]: "voice" or "call". [head]: what stands before the words. The first try of a call is made at once. */
    fun add(c: Context, kind: String, sender: String, text: String, pkg: String, at: Long, uri: Uri, mime: String, head: String, tried: Boolean) {
        val now = System.currentTimeMillis()
        val o = JSONObject().put("id", idOf(sender, text, pkg, at)).put("kind", kind).put("sender", sender).put("text", text).put("pkg", pkg).put("at", at)
            .put("uri", uri.toString()).put("mime", mime).put("head", head).put("since", now).put("tries", if (tried) 1 else 0).put("due", if (tried) next(c, 1, now, now) else now)
        change(c) { l -> l.filter { it.optString("id") != o.getString("id") } + o }
        schedule(c)
        if (!tried) go(c)
    }

    private fun next(c: Context, tries: Int, since: Long, now: Long): Long {
        if (Ai.outOfQuota(c)) return Ai.nextReset(now) + 5 * 60_000L
        val at = if (tries <= 3) Clock.again(tries, now) else now + 3 * 3_600_000L
        return if (at > since + HOURS) OFF else at
    }

    /** Is this message still without its words, and is there a recording to try again? */
    fun has(c: Context, id: String) = list(c).any { it.optString("id") == id }
    fun waits(c: Context, id: String) = list(c).any { it.optString("id") == id && it.optLong("due") < OFF }

    /** "לנסות שוב": now, and the hours are counted from the start. */
    fun retry(c: Context, id: String) { change(c) { l -> l.onEach { if (it.optString("id") == id) it.put("due", 0).put("tries", 0).put("since", System.currentTimeMillis()) } }; go(c) }

    /** A recorded call from before this version, without a summary: its message still has the recording's address. */
    fun retryCall(c: Context, m: Fs.Line) {
        if (has(c, m.id)) { retry(c, m.id); return }
        val uri = CallRecs.split(m.text).second ?: return
        val now = System.currentTimeMillis()
        val o = JSONObject().put("id", m.id).put("kind", "call").put("sender", m.sender).put("text", m.text).put("pkg", "callrec").put("at", Archive.millis(m.at)).put("uri", uri.toString())
            .put("mime", CallRecs.mimeOf(uri.toString())).put("head", m.text.lineSequence().first()).put("since", now).put("tries", 0).put("due", now)
        change(c) { it + o }; go(c)
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val queued = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Tries what is due, one at a time. Call often. */
    fun go(c: Context) {
        val app = c.applicationContext
        if (list(app).none { it.optLong("due") <= System.currentTimeMillis() } || !queued.compareAndSet(false, true)) return
        worker.execute { queued.set(false); try { process(app) } catch (_: Exception) {} }
    }

    fun process(c: Context) {
        val now = System.currentTimeMillis()
        change(c) { l -> l.filter { now - it.optLong("since") < KEEP } }
        for (o in list(c)) if (o.optLong("due") <= System.currentTimeMillis()) try { one(c, o) } catch (_: Exception) { failed(c, o) }
        schedule(c)
    }

    private fun drop(c: Context, o: JSONObject) = change(c) { l -> l.filter { it.optString("id") != o.optString("id") } }

    private fun failed(c: Context, o: JSONObject) {
        val tries = o.optInt("tries") + 1; val at = next(c, tries, o.optLong("since"), System.currentTimeMillis())
        change(c) { l -> l.onEach { if (it.optString("id") == o.optString("id")) it.put("tries", tries).put("due", at) } }
        if (at == OFF && o.optString("kind") == "call") Fs.replaceText(c, o.getString("id"), o.getString("text").replace(WAITS, CallRecs.NONE))
    }

    private fun one(c: Context, o: JSONObject) {
        val uri = Uri.parse(o.getString("uri")); val call = o.optString("kind") == "call"
        val tmp = File(c.cacheDir, "later_${o.optString("id")}.bin")
        try {
            // the recording was deleted from the phone: there is nothing to try again
            try { (c.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()).use { inp -> tmp.outputStream().use { inp.copyTo(it) } } }
            catch (_: java.io.IOException) { gone(c, o, call); return } catch (_: SecurityException) { gone(c, o, call); return }
            val text = if (call) CallRecs.full(o.getString("head"), Ai.callSummary(c, tmp, o.getString("mime")) ?: return failed(c, o), uri)
                else o.getString("head") + ": " + (Ai.transcribe(c, tmp.readBytes(), o.getString("mime"))?.takeIf { it.isNotBlank() } ?: return failed(c, o))
            if (!deliver(c, o, text)) failed(c, o) else drop(c, o)
        } finally { tmp.delete() }
    }

    private fun gone(c: Context, o: JSONObject, call: Boolean) {
        if (call) Fs.replaceText(c, o.getString("id"), o.getString("text").replace(WAITS, CallRecs.NONE))
        drop(c, o)
    }

    /** Puts the words where the message is now: still in the filter, on its way to the cloud, or in a ticket. False: no connection, try again. */
    private fun deliver(c: Context, o: JSONObject, text: String): Boolean {
        if (o.optString("kind") == "voice" && Filter.words(c, o.getString("sender"), o.getString("text"), o.getLong("at"), text)) { Filter.process(c); return true }
        return Fs.replaceText(c, o.getString("id"), text) != -1
    }

    private fun schedule(c: Context) {
        val next = list(c).minOfOrNull { it.optLong("due") }?.takeIf { it < OFF } ?: return
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(next, System.currentTimeMillis()) + 3_000,
            PendingIntent.getBroadcast(c, 59, Intent(c, LaterAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }
}

class LaterAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val r = goAsync()
        val work = Thread { try { Later.process(c.applicationContext) } catch (_: Exception) {} }
        Thread { work.start(); work.join(45_000); try { r.finish() } catch (_: Exception) {} }.start()
    }
}
