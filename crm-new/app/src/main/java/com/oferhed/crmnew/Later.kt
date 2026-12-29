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
 * Recordings (voice messages and recorded calls) that are still to be written out. The message is already in its place, without the words.
 * It is tried again after 5, 15 and 60 minutes, then every 3 hours, 12 hours in all; when the daily quota ended, once more after it
 * starts again. The words take their place in the same message. A call's summary is made from its words, and can wait alone.
 * "תמלל שנית" does the same at any time, also for words that are already there: the old ones stay until there are new ones.
 */
object Later {
    private const val HOURS = 12 * 3_600_000L
    private const val KEEP = 14 * 24 * 3_600_000L
    private const val OFF = Long.MAX_VALUE / 2
    const val WAITS = "(מחכה לתמלול)"
    const val SUMMARY = "(הסיכום עוד לא נכתב)"

    /** Grows with every change, so an open screen knows when to draw again. */
    val rev = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var now = ""

    /** Why a recording was not written out, for the line under its message. */
    fun tell(c: Context, id: String, s: String) = note(c, id, s)

    @Synchronized private fun note(c: Context, id: String, s: String) {
        val all = try { JSONObject(p(c).getString("notes", "{}")!!) } catch (_: Exception) { JSONObject() }
        val day = System.currentTimeMillis() - 8 * 86_400_000L
        all.keys().asSequence().toList().forEach { if (all.optJSONObject(it)?.optLong("at") ?: 0 < day) all.remove(it) }
        p(c).edit().putString("notes", all.put(id, JSONObject().put("s", s).put("at", System.currentTimeMillis())).toString()).commit()
        rev.incrementAndGet()
    }

    /** What happens with a recording now, for the line next to its button. "" when there is nothing to say. */
    fun state(c: Context, id: String): String {
        if (now == id) return "מתמלל..."
        val o = list(c).firstOrNull { it.optString("id") == id }
        val due = o?.optLong("due") ?: OFF
        if (o != null && due < OFF) {
            if (due <= System.currentTimeMillis()) return "מתמלל..."
            val f = java.text.SimpleDateFormat(if (due - System.currentTimeMillis() > 12 * 3_600_000L) "dd/MM HH:mm" else "HH:mm", java.util.Locale.US).format(java.util.Date(due))
            return (if (o.optString("kind") == "brief") "תומלל. הסיכום עוד לא נכתב" else "לא תומלל") + o.optString("why").let { if (it.isEmpty()) "" else ": $it" } + ". ניסיון נוסף ב-$f"
        }
        return try { JSONObject(p(c).getString("notes", "{}")!!).optJSONObject(id)?.optString("s").orEmpty() } catch (_: Exception) { "" }
    }

    private fun p(c: Context) = c.getSharedPreferences("crmnew_later", Context.MODE_PRIVATE)
    private val lock = Any()
    private fun load(c: Context) = try { JSONArray(p(c).getString("jobs", "[]")) } catch (_: Exception) { JSONArray() }
    private fun list(c: Context) = load(c).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun change(c: Context, f: (List<JSONObject>) -> List<JSONObject>) = synchronized(lock) { p(c).edit().putString("jobs", JSONArray(f(list(c)).takeLast(300)).toString()).commit(); rev.incrementAndGet(); Unit }

    /** The id of the message the words belong to. */
    fun idOf(sender: String, text: String, pkg: String, at: Long) = Fs.item(sender, text, pkg, at).getString("id")

    /** [kind]: "voice" or "call". [head]: what stands before the words. The first try of a call is made at once. */
    fun add(c: Context, kind: String, sender: String, text: String, pkg: String, at: Long, uri: Uri, mime: String, head: String, tried: Boolean, why: String = "") {
        val now = System.currentTimeMillis()
        val o = JSONObject().put("id", idOf(sender, text, pkg, at)).put("kind", kind).put("sender", sender).put("text", text).put("pkg", pkg).put("at", at)
            .put("uri", uri.toString()).put("mime", mime).put("head", head).put("why", why).put("since", now).put("tries", if (tried) 1 else 0).put("due", if (tried) next(c, "voice", mime, 1, now, now) else now)
        change(c) { l -> l.filter { it.optString("id") != o.getString("id") } + o }
        schedule(c)
        if (!tried) go(c)
    }

    private fun next(c: Context, kind: String, mime: String, tries: Int, since: Long, now: Long): Long {
        if (if (kind == "brief") Ai.outOfQuota(c) else Ai.audioOut(c, mime)) return Ai.nextReset(now) + 5 * 60_000L
        val at = if (tries <= 3) Clock.again(tries, now) else now + 3 * 3_600_000L
        return if (at > since + HOURS) OFF else at
    }

    /** "תמלל שנית" of a voice message. Its recording is looked for on the phone when the app did not keep where it is. */
    fun retryVoice(c: Context, id: String, sender: String, text: String, pkg: String, at: Long) {
        if (!Words.isVoice(text)) return
        press(c, JSONObject().put("id", id).put("kind", "voice").put("sender", sender).put("text", text).put("pkg", pkg).put("at", at)
            .put("mime", "audio/ogg").put("head", VoiceNotes.head(VoiceNotes.seconds(text))))
    }

    /** "תמלל שנית" of a recorded call: its message has the recording's address. */
    fun retryCall(c: Context, m: Fs.Line) {
        val uri = CallRecs.split(m.text).second ?: return
        press(c, JSONObject().put("id", m.id).put("kind", "call").put("sender", m.sender).put("text", m.text).put("pkg", "callrec").put("at", Archive.millis(m.at)).put("uri", uri.toString())
            .put("mime", CallRecs.mimeOf(uri.toString())).put("head", m.text.lineSequence().first()))
    }

    /** A call's summary once more, from the words that are already there. The old one stays until there is a new one. */
    fun retryBrief(c: Context, m: Fs.Line) {
        val uri = CallRecs.split(m.text).second ?: return; val said = CallRecs.transcript(m.text).ifEmpty { return }; val now = System.currentTimeMillis()
        words(c, m.id).writeText(said)
        val o = JSONObject().put("id", m.id).put("kind", "brief").put("sender", m.sender).put("text", m.text).put("pkg", "callrec").put("at", Archive.millis(m.at)).put("uri", uri.toString())
            .put("mime", CallRecs.mimeOf(uri.toString())).put("head", m.text.lineSequence().first()).put("since", now).put("tries", 0).put("due", now).put("why", "")
        change(c) { l -> l.filter { it.optString("id") != m.id } + o }
        go(c)
    }

    /** Now, also when an engine rests, and the hours are counted from the start. */
    private fun press(c: Context, o: JSONObject) {
        val id = o.getString("id"); val now = System.currentTimeMillis()
        change(c) { l ->
            // what the app kept since the recording came says more than the message
            val old = l.firstOrNull { it.optString("id") == id && it.optString("kind") != "brief" }
            l.filter { it.optString("id") != id } + (old ?: o).put("force", true).put("since", now).put("tries", 0).put("due", now).put("why", "")
        }
        go(c)
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val queued = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Tries what is due, one at a time. Call often. */
    fun go(c: Context) {
        val app = c.applicationContext
        if (list(app).none { it.optLong("due") <= System.currentTimeMillis() } || !queued.compareAndSet(false, true)) return
        worker.execute { queued.set(false); try { process(app) } catch (_: Exception) {} }
    }

    fun process(c: Context) = synchronized(worker) {
        val now = System.currentTimeMillis()
        change(c) { l -> l.filter { now - it.optLong("since") < KEEP } }
        for (o in list(c)) if (o.optLong("due") <= System.currentTimeMillis()) try { now_(o); one(c, o) } catch (_: Exception) { failed(c, o, "משהו השתבש") } finally { now_(null) }
        schedule(c)
    }

    /** The user wrote it himself: nothing that still waits may write over it. */
    fun drop(c: Context, id: String) { words(c, id).delete(); change(c) { l -> l.filter { it.optString("id") != id } } }
    private fun drop(c: Context, o: JSONObject) { words(c, o.getString("id")).delete(); off(c, o) }
    private fun off(c: Context, o: JSONObject) = change(c) { l -> l.filter { it.optString("id") != o.optString("id") } }

    private fun now_(o: JSONObject?) { now = o?.optString("id").orEmpty(); rev.incrementAndGet() }

    private fun failed(c: Context, o: JSONObject, why: String) {
        val tries = o.optInt("tries") + 1; val at = next(c, o.optString("kind"), o.optString("mime"), tries, o.optLong("since"), System.currentTimeMillis())
        change(c) { l -> l.onEach { if (it.optString("id") == o.optString("id")) { it.put("tries", tries).put("due", at).put("why", why); it.remove("force") } } }
        if (at < OFF) return
        note(c, o.getString("id"), (if (o.optString("kind") == "brief") "תומלל, אבל הסיכום לא נכתב: " else "לא תומלל: ") + why)
        if (o.optString("kind") == "call" && WAITS in o.getString("text")) Fs.replaceText(c, o.getString("id"), o.getString("text").replace(WAITS, CallRecs.NONE))
    }

    private fun words(c: Context, id: String) = File(File(c.filesDir, "calls").apply { mkdirs() }, id)

    private fun one(c: Context, o: JSONObject) {
        val id = o.getString("id")
        if (o.optString("kind") == "brief") { brief(c, o); return }
        val call = o.optString("kind") == "call"; val force = o.optBoolean("force")
        val uri = if (o.optString("uri").isNotEmpty()) Uri.parse(o.getString("uri")) else {
            val (u, no) = VoiceNotes.locate(c, id, o.getString("text"), o.getLong("at"))
            if (u == null) { note(c, id, "לא תומלל: $no"); drop(c, o); return }
            u
        }
        val tmp = File(c.cacheDir, "later_$id.bin")
        try {
            // the recording was deleted from the phone: there is nothing to try again
            try { (c.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()).use { inp -> tmp.outputStream().use { inp.copyTo(it) } } }
            catch (_: java.io.IOException) { gone(c, o, call); return } catch (_: SecurityException) { gone(c, o, call); return }
            if (!call) {
                val h = Ai.transcribe(c, tmp, o.getString("mime"), force)
                if (h.words == null) return failed(c, o, h.why)
                val text = o.getString("head") + ": " + h.words
                VoiceNotes.keep(c, id, uri); VoiceNotes.keep(c, idOf(o.optString("sender"), text, o.optString("pkg"), o.optLong("at")), uri)
                when (deliver(c, o, text)) { -1 -> failed(c, o, "אין חיבור כרגע"); 0 -> { note(c, id, "ההודעה כבר לא בפנייה"); drop(c, o) }; else -> { note(c, id, "✓ תומלל"); drop(c, o) } }
                return
            }
            val h = Ai.callWords(c, tmp, o.getString("mime"), minutes(o.getString("head")) in 0..13, force)
            if (h.words == null) return failed(c, o, h.why)
            val text = h.call?.let { CallRecs.full(o.getString("head"), it, uri) } ?: CallRecs.words(o.getString("head"), o.getString("text"), h.words, uri)
            when (Fs.replaceText(c, id, text)) {
                -1 -> failed(c, o, "אין חיבור כרגע")
                0 -> { note(c, id, "ההודעה כבר לא בפנייה"); drop(c, o) }
                else -> if (h.call != null) { note(c, id, "✓ תומלל"); drop(c, o) } else {
                    // the words are in. Their summary is a step of its own
                    words(c, id).writeText(h.words)
                    val n = System.currentTimeMillis()
                    change(c) { l -> l.onEach { if (it.optString("id") == id) { it.put("kind", "brief").put("uri", uri.toString()).put("text", text).put("tries", 0).put("since", n).put("due", n).put("why", ""); it.remove("force") } } }
                    list(c).firstOrNull { it.optString("id") == id }?.let { brief(c, it) }
                }
            }
        } finally { tmp.delete() }
    }

    /** The length in the message's first line, in whole minutes; -1 when it is not known. */
    private fun minutes(head: String) = Regex("(\\d+):\\d{2} דק'").find(head)?.groupValues?.get(1)?.toIntOrNull() ?: -1

    private fun brief(c: Context, o: JSONObject) {
        val id = o.getString("id"); val f = words(c, id)
        val said = try { f.readText() } catch (_: Exception) { drop(c, o); return }
        val s = Ai.callBrief(c, said, o.optString("sender")) ?: return failed(c, o, if (Ai.outOfQuota(c)) "המכסה החינמית להיום נגמרה" else "הבינה המלאכותית לא ענתה")
        if (Fs.replaceText(c, id, CallRecs.full(o.getString("head"), s, Uri.parse(o.getString("uri")))) == -1) return failed(c, o, "אין חיבור כרגע")
        note(c, id, "✓ תומלל"); drop(c, o)
    }

    private fun gone(c: Context, o: JSONObject, call: Boolean) {
        if (call && WAITS in o.getString("text")) Fs.replaceText(c, o.getString("id"), o.getString("text").replace(WAITS, CallRecs.NONE))
        note(c, o.getString("id"), "ההקלטה כבר לא נמצאת בטלפון"); drop(c, o)
    }

    /** Puts the words where the message is now: still in the filter, on its way to the cloud, or in a ticket. -1: no connection, 0: it is nowhere. */
    private fun deliver(c: Context, o: JSONObject, text: String): Int {
        if (Profile.isManager(c, o.getString("sender"))) return Tasks.voiceDone(c, o.getString("text"), o.getLong("at"), text)
        if (Filter.words(c, o.getString("sender"), o.getString("text"), o.getLong("at"), text)) { Filter.process(c); return 1 }
        return Fs.replaceText(c, o.getString("id"), text)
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
