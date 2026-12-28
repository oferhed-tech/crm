package com.oferhed.crmnew

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * A question instead of words: "מה פתוח על תאורה מהחודש?". Only the question goes to the AI, once, with names, streets, phones and ID
 * numbers taken out; it gives back what to look for, and the phone looks by itself in all the tickets, the archive too.
 * When the AI can't answer, the phone understands simple questions alone.
 */
object Search {
    /** One thing that was understood. The user can take it off. */
    data class Part(val kind: String, val label: String, val values: List<String>)
    data class Asked(val question: String, val parts: List<Part>, val simple: Boolean)

    private const val DAY = 86_400_000L
    /** Different words for one thing. Also what makes two tickets "the same kind" ([Hazard]). */
    val SAME = listOf(
        "תאורה" to listOf("תאורה", "תאורת", "פנס", "פנסי", "חשוך", "חושך", "נורה", "עמוד חשמל", "חשמל"),
        "בור" to listOf("בור ", "בורות", "שקע בכביש", "מהמורה", "חור בכביש", "בור"),
        "אשפה" to listOf("אשפה", "זבל", "פח ", "פחים", "פח", "לכלוך", "מלוכלך", "ניקיון", "פינוי"),
        "גזם ועצים" to listOf("גזם", "גיזום", "עץ ", "עצים", "עץ", "ענף", "ענפים", "שיחים"),
        "מים וביוב" to listOf("נזילה", "נזילת", "פיצוץ מים", "צינור", "הצפה", "ביוב", "ניקוז", "סתימה"),
        "מדרכה" to listOf("מדרכה", "מדרכות", "מרצפת", "מרצפות", "ריצוף", "אבן שפה"),
        "כביש ותמרורים" to listOf("תמרור", "רמזור", "מעבר חציה", "מעבר חצייה", "פס האטה", "פסי האטה", "אספלט"),
        "חניה ורכב" to listOf("חניה", "חנייה", "חניות", "רכב נטוש", "דוח חניה", "רכב חוסם"),
        "מזיקים" to listOf("עכברים", "עכבר", "חולדה", "חולדות", "ג'וקים", "מקקים", "יתושים", "הדברה", "נחש", "צרעות"),
        "בעלי חיים" to listOf("כלב", "כלבים", "חתול", "חתולים", "צואת", "צואה", "וטרינר"),
        "רעש" to listOf("רעש", "רועש", "מוזיקה", "צעקות"),
        "גינה ומשחקים" to listOf("גינה", "ספסל", "ספסלים", "נדנדה", "מגלשה", "מתקן משחקים", "מתקני"))

    /** Is the word there as a word (with or without one or two of the letters ובכלמשה before it), and not inside another one? */
    fun has(text: String, word: String): Boolean {
        val w = word.trim(); if (w.isEmpty()) return false
        if (w.any { !it.isLetter() && it != ' ' && it != '\'' && it != '"' } || w.length > 3) return text.contains(w, true)
        return Regex("(?<![א-ת])[ובכלמשה]{0,2}${Regex.escape(w)}(?![א-ת])").containsMatchIn(text)
    }
    fun kindOf(text: String): String = SAME.map { (k, l) -> k to l.count { has(text, it) } }.filter { it.second > 0 }.maxByOrNull { it.second }?.first ?: ""

    fun words(t: Fs.Ticket) = listOf(t.summary, t.lastText, t.now, t.note, t.div, t.dep).joinToString(" ")

    /** Off the main thread. The same question again on the same day asks nothing. */
    fun ask(c: Context, q: String, tickets: List<Fs.Ticket>, now: Long = System.currentTimeMillis()): Asked {
        val key = "${q.trim()}|${now / DAY}"
        synchronized(done) { done[key]?.let { return it } }
        val depts = Fs.depts(c) ?: emptyList()
        // what is about a person or a place is looked for on the phone and never leaves it
        val own = ArrayList<Part>(); var masked = q
        val names = tickets.flatMap { t -> (listOf(t.name) + t.aliases).map { WaListener.clean(it) } }.filter { n -> n.length > 2 && n.any { it.isLetter() } }.distinct()
        val name = names.filter { Regex("(?<![א-ת])[ובלמש]{0,2}${Regex.escape(it)}(?![א-ת])").containsMatchIn(q) }.maxByOrNull { it.length }
            ?: names.flatMap { it.split(" ") }.filter { it.length > 2 }.distinct().filter { w -> kindOf(w).isEmpty() && depts.none { it.name.contains(w) } && q.split(Regex("[\\s?,.!]+")).any { it == w || it == "של$w" } && !Words.common(w) }.maxByOrNull { it.length }
        if (name != null) { own.add(Part("name", "שם: $name", listOf(name))); masked = masked.replace(name, "[שם]") }
        for (s in Words.streetsIn(q)) { own.add(Part("place", "רחוב: $s", listOf(s))); masked = masked.replace(s, "[כתובת]") }
        Regex("\\d[\\d-]{5,}").find(q)?.let { own.add(Part("phone", "טלפון: ${it.value}", listOf(it.value.filter { x -> x.isDigit() }))); masked = masked.replace(it.value, "[טלפון]") }
        masked = Filter.mask(masked)
        val j = if (Ai.anyKey(c)) Ai.search(c, masked, now) else null
        val got = if (j != null) read(j, depts, now) else plain(masked, depts, now)
        val a = Asked(q, own + got, j == null)
        if (j != null) synchronized(done) { if (done.size > 30) done.clear(); done[key] = a }
        return a
    }
    private val done = HashMap<String, Asked>()

    private fun day(s: String): Long? = try { SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(s)?.time } catch (_: Exception) { null }
    private fun short(at: Long) = SimpleDateFormat("dd/MM", Locale.US).format(java.util.Date(at))
    private fun dates(from: Long, to: Long, label: String = "") = Part("dates", label.ifEmpty { if (from > 0 && to < Long.MAX_VALUE) "${short(from)} עד ${short(to - 1)}" else if (from > 0) "מ-${short(from)}" else "עד ${short(to - 1)}" }, listOf("$from", "$to"))

    internal fun read(j: JSONObject, depts: List<Fs.Dept>, now: Long): List<Part> {
        fun arr(k: String) = j.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }?.filter { it.isNotEmpty() && !it.contains("[") } ?: emptyList()
        val out = ArrayList<Part>()
        arr("words").distinct().take(12).takeIf { it.isNotEmpty() }?.let { out.add(Part("words", it.first(), it)) }
        arr("dept").mapNotNull { n -> depts.firstOrNull { it.name == n.substringAfterLast("·").trim() }?.name }.distinct().takeIf { it.isNotEmpty() }?.let { out.add(Part("dept", it.joinToString(" או "), it)) }
        status(arr("status"))?.let { out.add(it) }
        val from = day(j.optString("from")) ?: 0; val to = day(j.optString("to"))?.plus(DAY) ?: Long.MAX_VALUE
        if (from in 1..now || to <= now + DAY) out.add(dates(from, to))
        j.optString("source").takeIf { it in setOf("wa", "mail", "call") }?.let { out.add(Part("source", "מ" + Export.srcName(it), listOf(it))) }
        if (j.optBoolean("urgent")) out.add(Part("urgent", "דחוף", emptyList()))
        j.optInt("idle").takeIf { it > 0 }?.let { out.add(Part("idle", "בלי תזוזה $it ימים", listOf("$it"))) }
        return out
    }

    private fun status(l: List<String>): Part? {
        val k = l.flatMap { if (it == "open") Fs.STATUSES.map { s -> s.first } - "closed" else listOf(it) }.filter { s -> Fs.STATUSES.any { it.first == s } }.distinct()
        if (k.isEmpty() || k.size == Fs.STATUSES.size) return null
        return Part("status", if (k.size == Fs.STATUSES.size - 1 && "closed" !in k) "פתוחות" else k.joinToString(" או ") { Fs.ONE[it] ?: it }, k)
    }

    /** Without the AI: departments, statuses, a few dates and words that mean the same. */
    internal fun plain(q: String, depts: List<Fs.Dept>, now: Long): List<Part> {
        val out = ArrayList<Part>()
        val k = SAME.firstOrNull { (_, l) -> l.any { has(q, it) } }
        if (k != null) out.add(Part("words", k.first, k.second))
        depts.map { it.name }.filter { n -> n.length > 2 && has(q, n.removePrefix("אגף ").removePrefix("מחלקת ")) }.maxByOrNull { it.length }?.let { if (k == null || it != k.first) out.add(Part("dept", it, listOf(it))) }
        status(listOf("סגור" to "closed", "נסגר" to "closed", "פתוח" to "open", "בטיפול" to "work", "חדש" to "new", "אצל מחלקה" to "dept", "אצל המחלקה" to "dept", "מחכה לתושב" to "res", "מחכות לתושב" to "res")
            .filter { q.contains(it.first) }.map { it.second })?.let { out.add(it) }
        val mid = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        fun back(f: Calendar.() -> Unit) = (mid.clone() as Calendar).apply(f).timeInMillis
        when {
            q.contains("אתמול") -> out.add(dates(mid.timeInMillis - DAY, mid.timeInMillis, "אתמול"))
            has(q, "היום") -> out.add(dates(mid.timeInMillis, Long.MAX_VALUE, "היום"))
            q.contains("שבוע שעבר") -> back { set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY) }.let { out.add(dates(it - 7 * DAY, it, "בשבוע שעבר")) }
            has(q, "השבוע") || has(q, "שבוע") -> out.add(dates(back { set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY) }, Long.MAX_VALUE, "השבוע"))
            q.contains("חודש שעבר") -> out.add(dates(back { set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, -1) }, back { set(Calendar.DAY_OF_MONTH, 1) }, "בחודש שעבר"))
            has(q, "החודש") || has(q, "חודש") -> out.add(dates(back { set(Calendar.DAY_OF_MONTH, 1) }, Long.MAX_VALUE, "החודש"))
        }
        if (q.contains("דחופ") || has(q, "דחוף")) out.add(Part("urgent", "דחוף", emptyList()))
        if (out.isEmpty()) q.split(Regex("[\\s?,.!\\[\\]]+")).filter { it.length > 2 && !Words.common(it) && it !in setOf("שם", "כתובת", "טלפון", "פניות", "הפניות", "תראה", "תמצא", "אילו", "איזה") }.takeIf { it.isNotEmpty() }?.let { out.add(Part("words", it.joinToString(" "), it)) }
        return out
    }

    private fun fits(t: Fs.Ticket, p: Part): Boolean = when (p.kind) {
        "name" -> (listOf(t.name) + t.aliases).any { it.contains(p.values[0]) }
        "place" -> has(words(t), p.values[0]) || Words.streetsIn(words(t)).any { Words.sameStreet(it, p.values[0]) }
        "phone" -> (t.phone + " " + t.name).filter { it.isDigit() }.contains(p.values[0].removePrefix("0"))
        "words" -> words(t).let { w -> p.values.any { has(w, it) } }
        "dept" -> t.div in p.values || t.dep in p.values
        "status" -> t.status in p.values
        // when it was opened; for those asked as closed, when they last moved
        "dates" -> { val at = if (t.opened > 0) t.opened else Archive.millis(t.updated); val moved = Archive.millis(t.updated)
            (if (t.status == "closed" && closedAsked) moved else at) in p.values[0].toLong() until p.values[1].toLong() }
        "source" -> p.values[0] in t.srcs
        "urgent" -> t.urgent
        "idle" -> t.status != "closed" && t.hours() >= p.values[0].toLong() * 24
        else -> true
    }
    private var closedAsked = false

    @Synchronized fun find(all: List<Fs.Ticket>, parts: List<Part>): List<Fs.Ticket> {
        if (parts.isEmpty()) return emptyList()
        closedAsked = parts.any { it.kind == "status" && it.values == listOf("closed") }
        val topic = parts.filter { it.kind == "words" || it.kind == "dept" }
        val rest = all.filter { t -> (parts - topic.toSet()).all { fits(t, it) } }
        // the subject by its words and by its department; when nothing has both, one of them is enough
        val l = rest.filter { t -> topic.all { fits(t, it) } }.ifEmpty { if (topic.size > 1) rest.filter { t -> topic.any { fits(t, it) } } else emptyList() }
        return l.sortedWith(compareBy<Fs.Ticket> { it.status == "closed" }.thenByDescending { it.urgent }.thenByDescending { it.updated })
    }
}
