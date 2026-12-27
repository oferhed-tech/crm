package com.oferhed.crmnew

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The journal of a ticket ("יומן טיפול"): notes, status and department changes, transfers, recorded calls, the
 * closing line, and one line for every WhatsApp exchange the user had. Lines are added, never deleted.
 *
 * Two things wait on the phone and are written by the AI after a quiet time: the line of a WhatsApp exchange
 * (5 minutes after its last message) and "מצב עכשיו" (a minute after the journal changed). What the user
 * reworded himself is never written over.
 */
object Journal {
    data class Entry(val id: String, val at: Long, val icon: String, val text: String, val ai: Boolean = false, val edited: Boolean = false,
                     val kind: String = "", val ref: String = "", val msg: Fs.Line? = null)

    private const val QUIET = 5 * 60_000L
    private const val NOW_WAIT = 60_000L
    private const val RETRY = 5 * 60_000L
    /** After a day of tries the line is written without the AI, so nothing is lost. */
    private const val GIVE_UP = 24 * 3_600_000L

    // ---------- reading ----------

    private fun iconOf(kind: String) = when (kind) {
        "status" -> "●"; "dept" -> "🏷"; "wa" -> "💬"; "call" -> "📞"; "merge" -> "🔗"; "undo" -> "↩"; else -> "•" }

    private fun noteEntry(m: Fs.Line): Entry {
        val at = Archive.millis(m.at); val x = m.text
        return when {
            x.startsWith("הועבר ל") -> Entry(m.id, at, "➡", x.replaceFirst(": ", "\n").let { if (it.length > 220) it.take(220) + "…" else it }, kind = "transfer")
            x.startsWith("נסגרה") || x.startsWith("איך נסגר") -> Entry(m.id, at, "✓", x, kind = "close")
            x.startsWith("תזכורת ל") -> Entry(m.id, at, "⏰", x, kind = "remind")
            x.startsWith("📝") -> Entry(m.id, at, "📝", x.removePrefix("📝").trim(), kind = "note")
            else -> Entry(m.id, at, "📝", "ההערה שלי: $x", kind = "note")
        }
    }

    /** The journal of a ticket from everything saved in it, the oldest line first. */
    fun entries(all: List<Fs.Line>): List<Entry> {
        val out = ArrayList<Entry>()
        val logs = all.filter { it.source == Fs.LOG }
        // a call line the user reworded stands in place of the one taken from the recording's message
        val reworded = logs.filter { it.kind == "call" && it.ref.isNotEmpty() }.associateBy { it.ref }
        all.firstOrNull { it.source != Fs.LOG }?.let { out.add(Entry("open", Archive.millis(it.at) - 1, "✳", "הפנייה נפתחה", kind = "open")) }
        for (m in all) when (m.source) {
            Fs.LOG -> if (!(m.kind == "call" && m.ref.isNotEmpty())) out.add(Entry(m.id, Archive.millis(m.at), iconOf(m.kind), m.text, m.ai, m.edited, m.kind, m.ref))
            "הערה" -> out.add(noteEntry(m))
            "שיחה" -> out.add(Entry(m.id, Archive.millis(m.at), "📞", m.text.removePrefix("📞").trim(), kind = "missed"))
            "שיחה מוקלטת" -> {
                val r = reworded[m.id]
                out.add(Entry(r?.id ?: Fs.sha("calllog|${m.id}"), Archive.millis(m.at), "📞", r?.text ?: CallRecs.line(m.text), true, r?.edited ?: false, "call", m.id, m))
            }
        }
        return out.sortedBy { it.at }
    }

    /** The user's own wording of a line the AI wrote. */
    fun reword(c: Context, ticket: String, e: Entry, text: String): Boolean {
        val ok = Fs.putLog(c, ticket, e.id, e.kind, text, e.at, true, true, e.ref)
        if (ok) mark(c, ticket)
        return ok
    }

    /** The journal as the AI sees it: masked, without the resident's name and without the names of the department's people. */
    fun forAi(entries: List<Entry>, name: String): String {
        val day = SimpleDateFormat("dd/MM HH:mm", Locale.US)
        val shown = if (entries.size > 40) entries.take(1) + entries.takeLast(39) else entries
        return shown.joinToString("\n") { e ->
            val x = if (e.kind == "transfer") e.text.replace(Regex("^(הועבר ל[^\\n]*?) \\([^)\\n]*\\)"), "$1") else e.text
            "- " + day.format(Date(e.at)) + ": " + hide(x.take(400), name)
        }
    }

    /** Masks a text and takes the resident's name (whole, and the first name) out of it. */
    fun hide(s: String, name: String): String {
        var x = Filter.mask(s)
        val n = WaListener.clean(name)
        for (w in listOf(n, n.split(" ").first())) if (w.length >= 2 && w.any { it.isLetter() })
            x = x.replace(Regex("(?<![\\p{L}])([ולבמשהכ]{0,2})" + Regex.escape(w) + "(?![\\p{L}])"), "$1[התושב]")
        return x
    }

    // ---------- what waits to be written ----------

    private fun p(c: Context) = c.getSharedPreferences("crmnew_journal", Context.MODE_PRIVATE)
    private fun load(c: Context, k: String) = try { JSONObject(p(c).getString(k, "{}")!!) } catch (e: Exception) { JSONObject() }
    private val lock = Any()
    private fun change(c: Context, k: String, f: (JSONObject) -> Unit) = synchronized(lock) { val o = load(c, k); f(o); p(c).edit().putString(k, o.toString()).commit(); Unit }

    /** The journal of this ticket changed: "מצב עכשיו" is due again. */
    fun mark(c: Context, ticket: String) {
        val at = System.currentTimeMillis() + NOW_WAIT
        change(c, "now") { it.put(ticket, at) }
        schedule(c, at)
    }
    /** A ticket from before the journal, opened now: "מצב עכשיו" is written once, soon. */
    fun want(c: Context, ticket: String) {
        if (load(c, "now").has(ticket)) return
        val at = System.currentTimeMillis()
        change(c, "now") { it.put(ticket, at) }
        schedule(c, at)
    }
    /** Something of this ticket is still to be written. */
    fun waiting(c: Context, ticket: String) = load(c, "now").has(ticket) || load(c, "wa").has(ticket)
    private fun unmark(c: Context, ticket: String, was: Long) = change(c, "now") { if (it.optLong(ticket) == was) it.remove(ticket) }
    /** The AI already wrote "מצב עכשיו" together with something else. */
    fun nowDone(c: Context, ticket: String) = change(c, "now") { it.remove(ticket) }

    /** Messages the user sent on WhatsApp, just read from the screen into this ticket. */
    fun sent(c: Context, ticket: String, mine: List<Fs.Shared>) {
        val now = System.currentTimeMillis()
        // an old chat that is only scrolled through is not something that happened now
        val fresh = mine.filter { now - it.at < 48 * 3_600_000L }
        if (fresh.isEmpty()) return
        change(c, "wa") { all ->
            val o = all.optJSONObject(ticket) ?: JSONObject().put("since", now).put("msgs", JSONArray())
            val a = o.getJSONArray("msgs")
            fresh.forEach { a.put(JSONObject().put("t", it.text.take(1500)).put("at", it.at)) }
            all.put(ticket, o.put("due", now + QUIET))
        }
        schedule(c, now + QUIET)
    }

    /** The resident wrote while an exchange is still open: the quiet time starts again. */
    fun extend(c: Context, ticket: String) {
        if (!load(c, "wa").has(ticket)) return
        val at = System.currentTimeMillis() + QUIET
        change(c, "wa") { it.optJSONObject(ticket)?.put("due", at) }
        schedule(c, at)
    }

    private fun schedule(c: Context, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        // one alarm for everything that waits: the earliest
        val first = minOf(at, nextDue(c))
        val pi = PendingIntent.getBroadcast(c, 57, Intent(c, JournalAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(first, System.currentTimeMillis()) + 3_000, pi)
    }

    private fun nextDue(c: Context): Long {
        val w = load(c, "wa"); val n = load(c, "now")
        return ((w.keys().asSequence().map { w.getJSONObject(it).optLong("due") }) + n.keys().asSequence().map { n.optLong(it) }).minOrNull() ?: Long.MAX_VALUE
    }

    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Writes what is due. Off the main thread; call often. */
    fun process(c: Context) {
        if (!running.compareAndSet(false, true)) return
        try {
            val now = System.currentTimeMillis()
            val until = now + 120_000 // the rest waits for the next round
            val w = load(c, "wa")
            for (id in w.keys().asSequence().toList()) if (w.getJSONObject(id).optLong("due") <= now && System.currentTimeMillis() < until)
                try { exchange(c, id, w.getJSONObject(id)) } catch (_: Exception) { later(c, id) }
            val n = load(c, "now")
            // an exchange that still waits brings "מצב עכשיו" with it, in the same request
            for (id in n.keys().asSequence().toList()) if (n.optLong(id) <= now && System.currentTimeMillis() < until) {
                val was = n.optLong(id)
                val open = load(c, "wa").optJSONObject(id)
                if (open != null) { change(c, "now") { if (it.optLong(id) == was) it.put(id, maxOf(open.optLong("due"), now) + 30_000) }; continue }
                val done = try { state(c, id) } catch (_: Exception) { false }
                if (done) unmark(c, id, was) else change(c, "now") { if (it.optLong(id) == was) it.put(id, System.currentTimeMillis() + RETRY) }
            }
        } finally {
            running.set(false)
            nextDue(c).let { if (it != Long.MAX_VALUE) schedule(c, it) }
        }
    }

    private fun later(c: Context, id: String) = change(c, "wa") { it.optJSONObject(id)?.put("due", System.currentTimeMillis() + RETRY) }

    /** One quiet WhatsApp exchange becomes one line (a line for each day, if it went over midnight). */
    private fun exchange(c: Context, id: String, o: JSONObject) {
        val a = o.getJSONArray("msgs")
        val mine = (0 until a.length()).map { a.getJSONObject(it) }.map { it.getLong("at") to it.getString("t") }.sortedBy { it.first }
        if (mine.isEmpty()) { change(c, "wa") { it.remove(id) }; return }
        val t = Fs.ticket(c, id)
        val all = Fs.ticketAll(c, id)
        if (t == null || all == null) { if (System.currentTimeMillis() - o.optLong("since") > 7 * GIVE_UP) change(c, "wa") { it.remove(id) } else later(c, id); return }
        val dayOf = SimpleDateFormat("yyyyMMdd", Locale.US)
        val byDay = mine.groupBy { dayOf.format(Date(it.first)) }.entries.sortedBy { it.key }
        val tooLong = System.currentTimeMillis() - o.optLong("since") > GIVE_UP
        for ((i, e) in byDay.withIndex()) {
            val my = e.value
            val key = Fs.sha("walog|$id|" + my.joinToString("|") { "${it.first}~${it.second}" })
            if (all.any { it.id == key }) continue
            val theirs = all.filter { it.source.contains("וואטסאפ") && !Profile.isMe(c, it.sender) }.map { Archive.millis(it.at) to it.text }
                .filter { it.first in (my.first().first - 6 * 3_600_000L)..(my.last().first + 3_600_000L) }.takeLast(12)
            val talk = (my.map { Triple(it.first, true, it.second) } + theirs.map { Triple(it.first, false, it.second) }).sortedBy { it.first }
                .map { (if (it.second) "אני: " else "תושב: ") + hide(it.third.take(700), t.name) }
            val last = i == byDay.size - 1
            var line: String? = null; var ai = true
            if (Ai.anyKey(c)) when (val r = Ai.exchange(c, talk, forAi(entries(all), t.name), t.summary, last && !t.nowManual)) {
                is Ai.Res.Ok -> {
                    line = back(r.j.optString("line").trim(), t.name).takeIf { it.isNotEmpty() }
                    val now = back(r.j.optString("now").trim(), t.name)
                    if (last && now.isNotEmpty() && Fs.setNow(c, id, now)) nowDone(c, id)
                }
                else -> if (!tooLong) { later(c, id); return }
            }
            if (line == null) { ai = false; line = "כתבתי בוואטסאפ: " + my.joinToString(" / ") { it.second }.take(200) }
            if (!Fs.putLog(c, id, key, "wa", line, my.last().first, ai, onlyNew = true)) { later(c, id); return }
        }
        // messages that came in while this was written stay for the next line
        change(c, "wa") { w -> w.optJSONObject(id)?.let { cur ->
            val b = cur.getJSONArray("msgs")
            if (b.length() <= a.length()) w.remove(id)
            else cur.put("since", System.currentTimeMillis()).put("msgs", JSONArray().apply { for (i in a.length() until b.length()) put(b.get(i)) })
        } }
    }

    /** The AI writes "[התושב]" where the name was hidden; the name comes back only on the phone. */
    fun back(s: String, name: String) = s.replace("[התושב]", WaListener.clean(name).split(" ").first().ifBlank { "התושב" }).take(400)

    /** Writes "מצב עכשיו" again from the whole journal. True when there is nothing more to do. */
    private fun state(c: Context, id: String): Boolean {
        if (!Ai.anyKey(c)) return true
        val t = Fs.ticket(c, id) ?: return Fs.token(c) != null && !Fs.exists(c, id)
        if (t.nowManual || t.archived) return true
        val e = entries(Fs.ticketAll(c, id) ?: return false)
        if (e.isEmpty()) return true
        return when (val r = Ai.stateNow(c, forAi(e, t.name), t.summary)) {
            is Ai.Res.Ok -> { val now = back(r.j.optString("now").trim(), t.name); now.isEmpty() || Fs.setNow(c, id, now) }
            is Ai.Res.Busy -> false
            is Ai.Res.Bad -> true
        }
    }
}

/** Wakes up when a quiet time of the journal is over. */
class JournalAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val r = goAsync()
        val work = Thread { try { Journal.process(c.applicationContext) } catch (_: Exception) {} }
        // the phone gives a receiver about a minute; the work itself may go on after it
        Thread { work.start(); work.join(45_000); try { r.finish() } catch (_: Exception) {} }.start()
    }
}
