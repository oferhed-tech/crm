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
 * Two things wait on the phone and are written by the AI after a quiet time: the line of a talk the user had, on WhatsApp or
 * by mail (20 seconds after he left the chat, or a quiet minute in it), and "מצב עכשיו" (a minute after the last change).
 * One request writes both, and says where the ticket is heading (see Auto). What the user reworded himself is never written over.
 */
object Journal {
    data class Entry(val id: String, val at: Long, val icon: String, val text: String, val ai: Boolean = false, val edited: Boolean = false,
                     val kind: String = "", val ref: String = "", val msg: Fs.Line? = null)

    /** A quiet minute in the chat, or this long after leaving it. */
    private const val QUIET = 60_000L
    private const val LEFT = 20_000L
    /** The same ticket's talk is read by the AI at most once in this time; a later reading covers the whole talk and writes the same line again. */
    private const val EVERY = 3 * 60_000L
    /** What is written after a longer break is another talk, with its own line. */
    private const val TALK = 30 * 60_000L
    private const val NOW_WAIT = 60_000L
    /** Changes that go on and on: "מצב עכשיו" is written this long after the first of them. */
    private const val NOW_MAX = 10 * 60_000L
    /** After a day of tries the line is written without the AI, so nothing is lost. */
    private const val GIVE_UP = 24 * 3_600_000L

    // ---------- reading ----------

    private fun iconOf(kind: String) = when (kind) {
        "status" -> "●"; "dept" -> "🏷"; "wa" -> "💬"; "call" -> "📞"; "merge" -> "🔗"; "note" -> "📝"; "undo" -> "↩"; else -> "•" }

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
        var x = Words.mask(s)
        val n = WaListener.clean(name)
        for (w in listOf(n, n.split(" ").first())) if (w.length >= 2 && w.any { it.isLetter() })
            x = x.replace(Regex("(?<![\\p{L}])([ולבמשהכ]{0,2})" + Regex.escape(w) + "(?![\\p{L}])"), "$1[התושב]")
        return People.hide(x)
    }

    // ---------- what waits to be written ----------

    private fun p(c: Context) = c.getSharedPreferences("crmnew_journal", Context.MODE_PRIVATE)
    private fun load(c: Context, k: String) = try { JSONObject(p(c).getString(k, "{}")!!) } catch (e: Exception) { JSONObject() }
    private val lock = Any()
    private fun change(c: Context, k: String, f: (JSONObject) -> Unit) = synchronized(lock) { val o = load(c, k); f(o); p(c).edit().putString(k, o.toString()).commit(); Unit }

    /** The journal of this ticket changed, or the resident wrote: "מצב עכשיו" is due in a minute. One request covers all the changes until then. */
    fun mark(c: Context, ticket: String) {
        val now = System.currentTimeMillis(); var at = now + NOW_WAIT
        change(c, "nowMeta") { val o = it.optJSONObject(ticket)?.takeIf { x -> load(c, "now").has(ticket) && x.optInt("tries") == 0 } ?: JSONObject().put("first", now)
            at = minOf(at, o.optLong("first") + NOW_MAX).coerceAtLeast(now); it.put(ticket, o.put("tries", 0)) }
        change(c, "now") { it.put(ticket, at) }
        schedule(c, at)
    }
    /** The ticket is open on the screen: what waits is written now, and a ticket without the line gets one. */
    fun want(c: Context, ticket: String, missing: Boolean = true) {
        val now = System.currentTimeMillis()
        if (!missing && !waiting(c, ticket)) return
        change(c, "wa") { it.optJSONObject(ticket)?.let { o -> if (o.optInt("tries") == 0) o.put("due", maxOf(now, asked(c, ticket) + EVERY)) } }
        val waits = load(c, "now").has(ticket)
        // a line that got no answer waits for its next try, unless the user presses for it
        if (waits && (load(c, "nowMeta").optJSONObject(ticket)?.optInt("tries") ?: 0) > 0) return
        if (waits || missing) change(c, "now") { it.put(ticket, now) }
        schedule(c, now)
    }
    /** Something of this ticket is still to be written. */
    fun waiting(c: Context, ticket: String) = load(c, "now").has(ticket) || load(c, "wa").has(ticket)
    private fun unmark(c: Context, ticket: String, was: Long) = change(c, "now") { if (it.optLong(ticket) == was) it.remove(ticket) }
    /** The AI already wrote "מצב עכשיו" together with something else, or the ticket closed and nobody needs it. */
    fun nowDone(c: Context, ticket: String) { change(c, "now") { it.remove(ticket) }; change(c, "nowMeta") { it.remove(ticket) } }
    /** When the AI last read a talk of this ticket. */
    private fun asked(c: Context, ticket: String) = load(c, "talk").optJSONObject(ticket)?.optLong("asked") ?: 0L

    /**
     * What the user wrote to the resident, just read into this ticket: from the WhatsApp screen, or his mail ([mail]; it is read at once).
     * A talk that goes on after it was already read keeps its line.
     */
    fun sent(c: Context, ticket: String, mine: List<Fs.Shared>, mail: Boolean = false) {
        val now = System.currentTimeMillis()
        // an old chat that is only scrolled through is not something that happened now
        val fresh = mine.filter { now - it.at < 48 * 3_600_000L }
        if (fresh.isEmpty()) return
        var due = now
        val talk = load(c, "talk").optJSONObject(ticket)?.takeIf { fresh.minOf { m -> m.at } - it.optLong("end") < TALK && it.optBoolean("mail") == mail }
        change(c, "wa") { all ->
            val o = all.optJSONObject(ticket) ?: JSONObject().put("since", now).put("msgs", talk?.optJSONArray("msgs") ?: JSONArray()).put("mail", mail)
            val a = o.getJSONArray("msgs")
            fresh.forEach { a.put(JSONObject().put("t", it.text.take(1500)).put("at", it.at).put("w", if (it.kind == "dept") "איש מחלקה" else "אני")) }
            due = maxOf(now + (if (mail) LEFT else QUIET), asked(c, ticket) + EVERY)
            all.put(ticket, o.put("due", due).put("tries", 0))
        }
        schedule(c, due)
    }

    /** The user left the chat: no need to wait the whole minute. */
    fun left(c: Context, ticket: String) {
        val o = load(c, "wa").optJSONObject(ticket) ?: return
        val due = maxOf(System.currentTimeMillis() + LEFT, asked(c, ticket) + EVERY)
        if (o.optInt("tries") > 0 || o.optLong("due") <= due) return
        change(c, "wa") { it.optJSONObject(ticket)?.put("due", due) }
        schedule(c, due)
    }

    /** The resident wrote while a talk is still open: the quiet time starts again, but not without an end. */
    fun extend(c: Context, ticket: String) {
        val o = load(c, "wa").optJSONObject(ticket) ?: return
        if (o.optInt("tries") > 0) return
        val at = maxOf(o.optLong("due"), minOf(System.currentTimeMillis() + QUIET, o.optLong("since") + NOW_MAX))
        change(c, "wa") { it.optJSONObject(ticket)?.put("due", at) }
        schedule(c, at)
    }

    private fun schedule(c: Context, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        // one alarm for everything that waits: the earliest
        val first = minOf(at, nextDue(c))
        val pi = PendingIntent.getBroadcast(c, 57, Intent(c, JournalAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(first, System.currentTimeMillis()) + 3_000, pi)
        Clock.at(c, first) { process(it) }
    }

    private fun nextDue(c: Context): Long {
        val w = load(c, "wa"); val n = load(c, "now")
        return ((w.keys().asSequence().map { w.getJSONObject(it).optLong("due") }) + n.keys().asSequence().map { n.optLong(it) }).minOrNull() ?: Long.MAX_VALUE
    }

    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Writes what is due. Off the main thread; call often. */
    fun process(c: Context) {
        if (nextDue(c) > System.currentTimeMillis() || !running.compareAndSet(false, true)) return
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
                if (done) unmark(c, id, was) else {
                    var tries = 0
                    change(c, "nowMeta") { val o = it.optJSONObject(id) ?: JSONObject(); tries = o.optInt("tries") + 1; it.put(id, o.put("tries", tries)) }
                    // a last try after the daily quota starts again, and then it waits for the next change
                    if (tries > 4) unmark(c, id, was)
                    else change(c, "now") { if (it.optLong(id) == was) it.put(id, if (Ai.outOfQuota(c)) Clock.again(4) else Clock.again(tries)) }
                }
            }
        } finally {
            running.set(false)
            nextDue(c).let { if (it != Long.MAX_VALUE) schedule(c, it) }
        }
    }

    private fun later(c: Context, id: String) = change(c, "wa") { it.optJSONObject(id)?.let { o -> val n = o.optInt("tries") + 1; o.put("tries", n).put("due", if (Ai.outOfQuota(c)) Clock.again(4) else Clock.again(n)) } }

    /** One quiet talk becomes one line (a line for each day, if it went over midnight). */
    private fun exchange(c: Context, id: String, o: JSONObject) {
        val a = o.getJSONArray("msgs"); val mail = o.optBoolean("mail")
        val mine = (0 until a.length()).map { a.getJSONObject(it) }.map { Triple(it.getLong("at"), it.getString("t"), it.optString("w", "אני")) }.distinct().sortedBy { it.first }
        if (mine.isEmpty()) { change(c, "wa") { it.remove(id) }; return }
        val t = Fs.ticket(c, id)
        val all = Fs.ticketAll(c, id)
        if (t == null || all == null) { if (System.currentTimeMillis() - o.optLong("since") > 7 * GIVE_UP) change(c, "wa") { it.remove(id) } else later(c, id); return }
        val dayOf = SimpleDateFormat("yyyyMMdd", Locale.US)
        val byDay = mine.groupBy { dayOf.format(Date(it.first)) }.entries.sortedBy { it.key }
        val tooLong = System.currentTimeMillis() - o.optLong("since") > GIVE_UP
        for ((i, e) in byDay.withIndex()) {
            val last = i == byDay.size - 1
            var my = e.value
            var key = Fs.sha("walog|$id|${my.first().first}|$mail")
            val had = all.firstOrNull { it.id == key }
            if (had != null && !last) continue
            // the user reworded this line: what he wrote after it gets a line of its own
            if (had?.edited == true) { my = my.filter { it.first > Archive.millis(had.at) }; if (my.isEmpty()) continue; key = Fs.sha("walog|$id|${my.first().first}|$mail") }
            val theirs = all.filter { it.source != Fs.LOG && it.source != "הערה" && it.source != "שיחה" && it.source != "שיחה מוקלטת" && !Profile.isMe(c, it.sender) }.map { Triple(Archive.millis(it.at), Enricher.role(c, it), it.text) }
                .filter { x -> my.none { it.second == x.third.take(1500) } }
                .filter { it.first in (my.first().first - (if (mail) 14 * 24 else 6) * 3_600_000L)..(my.last().first + 3_600_000L) }.takeLast(12)
            val talk = (my.map { Triple(it.first, it.third, it.second) } + theirs).sortedBy { it.first }.map { it.second + ": " + hide(it.third.take(700), t.name) }
            var line: String? = null; var ai = true
            if (Ai.anyKey(c)) when (val r = Ai.exchange(c, talk, forAi(entries(all.filter { it.id != key }), t.name), t.summary, last && !t.nowManual, mail)) {
                is Ai.Res.Ok -> {
                    line = back(r.j.optString("line").trim(), t.name).takeIf { it.isNotEmpty() }
                    if (last) {
                        val said = my.last().first
                        try { Auto.apply(c, t, all, said, my.joinToString(" / ") { it.second }, r.j.optString("state"), r.j.optString("dept")) } catch (_: Exception) {}
                        val now = back(r.j.optString("now").trim(), t.name)
                        if (now.isNotEmpty() && Fs.setNow(c, id, now)) nowDone(c, id)
                    }
                }
                else -> if (!tooLong) { later(c, id); return }
            }
            if (line == null) { ai = false; line = (if (my.all { it.third == "אני" }) "כתבתי ${if (mail) "במייל" else "בוואטסאפ"}: " else "נכתב במייל: ") + my.joinToString(" / ") { it.second }.take(200) }
            if (!Fs.putLog(c, id, key, "wa", line, my.last().first, ai)) { later(c, id); return }
        }
        val now = System.currentTimeMillis()
        change(c, "talk") { x ->
            x.keys().asSequence().toList().forEach { k -> if (now - (x.optJSONObject(k)?.optLong("end") ?: 0) > 24 * 3_600_000L) x.remove(k) }
            x.put(id, JSONObject().put("asked", now).put("end", mine.last().first).put("mail", mail).put("msgs", JSONArray(mine.takeLast(40).map { JSONObject().put("at", it.first).put("t", it.second).put("w", it.third) })))
        }
        // messages that came in while this was written stay for the next reading, which covers the whole talk again
        change(c, "wa") { w -> w.optJSONObject(id)?.let { cur -> if (cur.getJSONArray("msgs").length() <= a.length()) w.remove(id) else cur.put("due", now + EVERY) } }
    }

    /** The AI writes "[התושב]" where the name was hidden; the name comes back only on the phone. */
    fun back(s: String, name: String) = s.replace("[התושב]", WaListener.clean(name).split(" ").first().ifBlank { "התושב" }).take(400)

    /** Writes "מצב עכשיו" again. New words of the resident bring a new summary, in the same request. True when there is nothing more to do. */
    private fun state(c: Context, id: String): Boolean {
        if (!Ai.anyKey(c)) return true
        val t = Fs.ticket(c, id) ?: return Fs.token(c) != null && !Fs.exists(c, id)
        if (t.archived || t.status == "closed") return true
        if (t.count != t.sumCount) when (Enricher.one(c, t)) { Enricher.WROTE -> return true; Enricher.FAILED -> return false }
        if (t.nowManual) return true
        val e = entries(Fs.ticketAll(c, id) ?: return false)
        if (e.isEmpty()) return true
        // an empty or refused answer for exactly this journal is not asked for again
        val sign = Fs.sha(e.joinToString("|") { it.id + it.text })
        if (p(c).getString("none_$id", "") == sign) return true
        fun none(): Boolean { p(c).edit().putString("none_$id", sign).apply(); return true }
        return when (val r = Ai.stateNow(c, forAi(e, t.name), t.summary)) {
            is Ai.Res.Ok -> { val now = back(r.j.optString("now").trim(), t.name); if (now.isEmpty()) none() else Fs.setNow(c, id, now) }
            is Ai.Res.Busy -> false
            is Ai.Res.Bad -> none()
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
