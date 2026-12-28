package com.oferhed.crmnew

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Several residents about one thing ("3 תושבים דיווחו על בור ברחוב הרצל"). Offered when at least two of these are the same: street,
 * department, kind, known place. Two different streets are never one hazard. Found on the phone, without the AI, and only a suggestion
 * until the user confirms. Each resident keeps a ticket of his own; a confirmed link is one added field on it ("hazard").
 */
object Hazard {
    private const val DAYS = 14 * 86_400_000L
    private fun p(c: Context) = c.getSharedPreferences("crmnew_hazard", Context.MODE_PRIVATE)

    /** What is known of one ticket. */
    class Facts(val streets: Set<String>, val places: Set<String>, val dept: String, val kind: String)
    /** What two tickets share, in words. Empty: not offered. */
    class Link(val shared: List<String>, val strong: Boolean, val noStreet: Boolean)
    class Group(val tickets: List<Fs.Ticket>, val title: String, val strong: Boolean, val noStreet: Boolean, val hazard: String = "") {
        val fresh get() = if (hazard.isEmpty()) tickets else tickets.filter { it.hazard.isEmpty() } }

    private val PLACE = Regex("(?<![א-ת])[ובלמ]?ה?(פארק|בית ספר|בי\"ס|בית הספר|גן|טיילת|קניון|תחנת|כיכר|מועדון|מתנ\"ס|בית כנסת|בית הכנסת|חוף|מגרש|מרכז|ספריית)\\s+([א-ת][א-ת\"'׳״]{2,})")
    fun placesIn(s: String): Set<String> = PLACE.findAll(s).filter { !Words.common(it.groupValues[2]) && Search.kindOf(it.groupValues[2]).isEmpty() }
        .map { it.groupValues[1].replace("בי\"ס", "בית ספר").replace("בית הספר", "בית ספר").replace("בית הכנסת", "בית כנסת") + " " + it.groupValues[2] }.toSet()

    /** [said]: the residents' own words, read once for each ticket and kept on the phone as streets and places only. */
    fun facts(t: Fs.Ticket, streets: Set<String> = emptySet(), places: Set<String> = emptySet(), kind: String = ""): Facts {
        val w = t.summary + " " + t.lastText
        return Facts(streets + Words.streetsIn(w), places + placesIn(w), if (t.div.isBlank()) "" else t.div + "|" + t.dep, Search.kindOf(t.summary).ifEmpty { kind }.ifEmpty { Search.kindOf(t.lastText) })
    }

    fun link(a: Facts, b: Facts): Link? {
        val street = a.streets.firstOrNull { x -> b.streets.any { Words.sameStreet(x, it) } }
        if (street == null && a.streets.isNotEmpty() && b.streets.isNotEmpty()) return null
        val place = a.places.firstOrNull { it in b.places }
        val l = listOfNotNull(a.kind.takeIf { it.isNotEmpty() && it == b.kind }, street?.let { "רחוב $it" }, place, a.dept.takeIf { it.isNotEmpty() && it == b.dept }?.let { it.replace("|", " · ").trim(' ', '·') })
        if (l.size < 2) return null
        return Link(l, l.size >= 3 || (street != null && a.kind.isNotEmpty() && a.kind == b.kind), street == null)
    }

    private fun pair(a: String, b: String) = if (a < b) "$a|$b" else "$b|$a"
    private fun refused(c: Context) = p(c).getStringSet("no", emptySet())!!
    /** "לא קשור": these two are not offered together again. */
    fun refuse(c: Context, ids: List<String>, others: List<String> = ids) = synchronized(this) {
        val s = refused(c).toMutableSet(); for (a in ids) for (b in others) if (a != b) s.add(pair(a, b)); p(c).edit().putStringSet("no", s).commit(); Unit }

    private fun openAt(t: Fs.Ticket) = if (t.opened > 0) t.opened else Archive.millis(t.updated)

    /** The suggestions, the sure ones first, and the hazards that were confirmed. */
    fun groups(c: Context, all: List<Fs.Ticket>, facts: Map<String, Facts> = known(c, all)): List<Group> {
        val open = all.filter { it.status != "closed" && !it.archived }
        val no = refused(c); val out = ArrayList<Group>()
        fun f(t: Fs.Ticket) = facts[t.id] ?: facts(t)
        fun can(a: Fs.Ticket, b: Fs.Ticket): Link? = if (pair(a.id, b.id) in no || Archive.samePerson(a, b) || kotlin.math.abs(openAt(a) - openAt(b)) > DAYS) null else link(f(a), f(b))
        /** Fits someone there, and is not at another street than any of them. */
        fun joins(x: Fs.Ticket, l: List<Fs.Ticket>, strong: Boolean): Link? {
            if (l.any { pair(x.id, it.id) in no || Archive.samePerson(x, it) || (f(x).streets.isNotEmpty() && f(it).streets.isNotEmpty() && f(x).streets.none { s -> f(it).streets.any { o -> Words.sameStreet(s, o) } }) }) return null
            return l.firstNotNullOfOrNull { y -> can(x, y)?.takeIf { !strong || it.strong } }
        }
        val used = HashSet<String>()
        for ((h, l) in open.filter { it.hazard.isNotEmpty() }.groupBy { it.hazard }) {
            used.addAll(l.map { it.id })
            val more = open.filter { it.hazard.isEmpty() && it.id !in used }.filter { joins(it, l, false) != null }
            used.addAll(more.map { it.id })
            out.add(Group(l + more, p(c).getString("t_$h", "").orEmpty().ifEmpty { title(l.map { f(it) }) }, true, false, h))
        }
        for (strong in listOf(true, false)) for (t in open) {
            if (t.id in used) continue
            val l = arrayListOf(t); var no2 = false; var grew = true; var link: Link? = null
            while (grew) { grew = false
                for (x in open) if (x.id !in used && l.none { it.id == x.id }) joins(x, l, strong)?.let { k -> l.add(x); grew = true; link = link ?: k; no2 = no2 || k.noStreet } }
            if (l.size > 1) { used.addAll(l.map { it.id }); out.add(Group(l.sortedBy { openAt(it) }, title(l.map { f(it) }, link), strong, no2)) }
        }
        return out
    }

    private fun title(f: List<Facts>, link: Link? = null): String {
        fun top(l: List<String>) = l.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().filter { it.value > 1 || f.size == 1 }.maxByOrNull { it.value }?.key.orEmpty()
        val kind = top(f.map { it.kind }); val street = f.flatMap { it.streets }.let { l -> l.firstOrNull { s -> l.count { Words.sameStreet(it, s) } > 1 } }.orEmpty(); val place = top(f.flatMap { it.places })
        val where = if (street.isNotEmpty()) "רחוב $street" else place
        return listOf(kind, where).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { link?.shared?.joinToString(", ") ?: "מפגע משותף" }
    }

    // ---------- what the messages say about the place, read once ----------

    private fun set(o: JSONObject, k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
    fun known(c: Context, all: List<Fs.Ticket>): Map<String, Facts> {
        val o = try { JSONObject(p(c).getString("facts", "{}")!!) } catch (_: Exception) { JSONObject() }
        return all.filter { it.status != "closed" && !it.archived }.associate { t -> t.id to (o.optJSONObject(t.id)?.let { facts(t, set(it, "s"), set(it, "p"), it.optString("k")) } ?: facts(t)) }
    }

    /** Off the main thread: the messages of open tickets that were not read yet, a few at a time. True when something new was learned. */
    @Synchronized fun learn(c: Context, all: List<Fs.Ticket>, max: Int = 6): Boolean {
        val open = all.filter { it.status != "closed" && !it.archived }
        val o = try { JSONObject(p(c).getString("facts", "{}")!!) } catch (_: Exception) { JSONObject() }
        val live = open.map { it.id }.toSet(); o.keys().asSequence().toList().filter { it !in live }.forEach { o.remove(it) }
        var any = false
        // the first messages say where it is; ten more messages are read again, not every "תודה"
        for (t in open.filter { x -> o.optJSONObject(x.id).let { it == null || x.count >= it.optLong("n") + 10 } }.take(max)) {
            val m = Fs.ticketMessages(c, t.id) ?: break
            val w = m.filter { it.source != "הערה" && it.kind != "dept" && !Profile.isMe(c, it.sender) }.take(40).joinToString("\n") { it.text.take(1500) }
            o.put(t.id, JSONObject().put("n", t.count).put("s", JSONArray(Words.streetsIn(w))).put("p", JSONArray(placesIn(w))).put("k", Search.kindOf(w))); any = true
        }
        if (any) p(c).edit().putString("facts", o.toString()).commit()
        return any
    }

    // ---------- confirmed ----------

    /** Links them (into [hazard], or a new one). Returns those that could not be saved. */
    fun confirm(c: Context, l: List<Fs.Ticket>, title: String, hazard: String = ""): List<Fs.Ticket> {
        val h = hazard.ifEmpty { Fs.newId() }
        p(c).edit().putString("t_$h", title.take(120)).commit()
        return l.filter { it.hazard != h }.filter { !Fs.updateTicket(c, it.id, mapOf("hazard" to h), mark = false) }
    }
    fun leave(c: Context, t: Fs.Ticket): Boolean = Fs.updateTicket(c, t.id, mapOf("hazard" to ""), mark = false)
    fun of(all: List<Fs.Ticket>, t: Fs.Ticket) = if (t.hazard.isEmpty()) emptyList() else all.filter { it.hazard == t.hazard && it.status != "closed" && !it.archived }
    fun titleOf(c: Context, h: String) = p(c).getString("t_$h", "").orEmpty().ifEmpty { "מפגע משותף" }

    private val KEEP = listOf("status", "div", "dep", "divManual", "deptAt", "deptId", "deptName", "deptWho", "deptPhone", "solved", "closeReason", "note")
    private fun field(t: Fs.Ticket, k: String): Any = when (k) { "status" -> t.status; "div" -> t.div; "dep" -> t.dep; "divManual" -> t.manual; "deptAt" -> t.deptAt; "deptId" -> t.deptId
        "deptName" -> t.deptName; "deptWho" -> t.deptWho; "deptPhone" -> t.deptPhone; "solved" -> t.solved; "closeReason" -> t.closeReason; else -> t.note }

    /** Those that were saved, those that were not, and how to take it all back. */
    class Result(val failed: List<Fs.Ticket>, val undo: () -> Boolean)

    /**
     * One change for all of them: [v] on each ticket, or a note. The line "מצב עכשיו" of each is written here, so the AI is not asked once
     * for every ticket. Taking it back touches only tickets where nothing else changed since.
     */
    fun update(c: Context, l: List<Fs.Ticket>, v: Map<String, Any>, note: String, now: String): Result {
        val failed = ArrayList<Fs.Ticket>(); val before = HashMap<String, Fs.Ticket>()
        for (x in l) {
            val t = Fs.ticket(c, x.id); if (t == null) { failed.add(x); continue }
            val ok = (v.isEmpty() || Fs.updateTicket(c, t.id, v, mark = false)) && (note.isEmpty() || Fs.putLog(c, t.id, Fs.newId(), "note", note, System.currentTimeMillis()))
            if (!ok) { failed.add(x); continue }
            before[t.id] = t
            if (now.isNotEmpty() && v["status"] != "closed") Fs.setNow(c, t.id, now)
        }
        return Result(failed) {
            var ok = true
            for ((id, old) in before) {
                val t = Fs.ticket(c, id); if (t == null) { ok = false; continue }
                if (v.any { (k, x) -> k in KEEP && field(t, k).toString() != x.toString() }) continue
                val back = HashMap<String, Any>(); for (k in v.keys) if (k in KEEP) back[k] = field(old, k)
                if ("status" in v) for (k in listOf("deptAt", "deptId", "deptName", "deptWho", "deptPhone")) back[k] = field(old, k)
                ok = (back.isEmpty() || Fs.updateTicket(c, id, back, mark = false)) && ok
                if (note.isNotEmpty()) ok = Fs.putLog(c, id, Fs.newId(), "undo", "בוטל: ${note.take(80)}", System.currentTimeMillis()) && ok
                if (!t.nowManual && now.isNotEmpty() && t.now == now && old.now.isNotEmpty()) Fs.setNow(c, id, old.now)
            }
            ok
        }
    }

    // ---------- answers ----------

    const val WHO = "[התושב]"
    const val READY = "שלום $WHO, תודה על הפנייה. הנושא ידוע ונמצא בטיפול. אעדכן כשיהיה חדש."
    /** The words for one resident: his first name, or nothing where a name would be when it is not known. */
    fun wordsFor(text: String, t: Fs.Ticket): String {
        val first = WaListener.clean(t.name).split(" ").first().takeIf { n -> n.length > 1 && n.all { it.isLetter() || it == '\'' || it == '"' } }
        return if (first != null) text.replace(WHO, first) else text.replace(" $WHO", "").replace(WHO, "")
    }

    /** An answer that opened ready in WhatsApp. When it is sent as it is, nobody has to read it to know what it says. */
    fun opened(c: Context, t: Fs.Ticket, text: String) = p(c).edit().putString("a_${t.id}", Fs.sha(Fs.flat(text)).take(16)).apply()
    fun isReady(c: Context, id: String, text: String) = p(c).getString("a_$id", "") == Fs.sha(Fs.flat(text)).take(16)
}
