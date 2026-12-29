package com.oferhed.crmnew

import android.content.Context
import android.provider.ContactsContract

/**
 * Names of people the app knows (tickets, contacts, the departments' people, the manager), so that they are taken out of a
 * text before it goes to the AI. Only a full name of two or three words: a first name alone is too often an ordinary word.
 * A name that holds a word of an office or a place ("ועד הבית", "גן אורן") is not a person and stays.
 */
object People {
    const val HIDDEN = "[שם]"
    private const val LIVE = 60 * 60_000L
    private val NOT_PERSON = setOf("מחלקת", "מחלקה", "אגף", "עיריית", "עירייה", "עיריה", "מוקד", "המוקד", "בית", "ספר", "גן", "גני", "חברת", "חברה", "ועד", "הבית", "משרד", "מרכז", "מנהל", "מנהלת", "מזכירות", "מזכירה",
        "לשכת", "לשכה", "קבוצת", "צוות", "מרפאת", "מרפאה", "קופת", "חולים", "בנק", "דואר", "משטרת", "משטרה", "כיבוי", "רכב", "גינון", "חינוך", "ארנונה", "תברואה", "פיקוח", "הנדסה", "רווחה", "חניה", "תשתיות", "ביטחון",
        "תל", "בת", "ים", "רמת", "גבעת", "קרית", "קריית", "פתח", "תקווה", "ראש", "העיר", "סגן", "מוניות", "מסעדת", "חשמלאי", "אינסטלטור", "עורך", "דין", "ביטוח", "לאומי", "שירות", "לקוחות", "תושב", "תושבים", "הורים", "עבודה")

    @Volatile private var known: Map<String, List<List<String>>> = emptyMap()
    private var from: Any? = null; private var phone: Set<String> = emptySet(); private var phoneAt = 0L
    @Volatile private var staff: Set<String> = emptySet()

    fun setStaff(d: List<Fs.Dept>) { val s = d.flatMap { x -> x.contacts.map { it.first } }.toSet(); if (s != staff) { staff = s; from = null } }

    private fun split(n: String) = Filter.familyKey(n).split(" ").filter { it.isNotEmpty() }
    private fun person(w: List<String>) = w.size in 2..3 && w.all { x -> x.length > 1 && x.all { it.isLetter() } && x !in NOT_PERSON && !Words.common(x) }

    /** Reads the names again when the tickets changed, or once an hour. Off the main thread, and never from the network. */
    @Synchronized fun load(c: Context) {
        val now = System.currentTimeMillis(); val idx = Fs.peekIndex()
        if (from != null && from === idx && now - phoneAt < LIVE) return
        if (now - phoneAt >= LIVE) { phone = contacts(c); phoneAt = now }
        known = (idx?.keys.orEmpty() + staff + Profile.manager(c).name + phone).map { split(it) }.filter { person(it) }.distinct().groupBy { it[0] }
            .mapValues { (_, l) -> l.sortedByDescending { it.size } }
        from = idx
    }
    fun clear() { known = emptyMap(); from = null; phone = emptySet(); phoneAt = 0; staff = emptySet() }

    private fun contacts(c: Context): Set<String> {
        if (c.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return emptySet()
        return try {
            val out = HashSet<String>()
            c.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts.DISPLAY_NAME), null, null, null)?.use { cur ->
                while (cur.moveToNext()) cur.getString(0)?.let { out.add(it) } }
            out
        } catch (_: Exception) { emptySet() }
    }

    private val WORD = Regex("[\\p{L}\\p{N}\"'׳״]+")
    fun hide(s: String): String {
        val names = known; if (names.isEmpty()) return s
        val w = WORD.findAll(s).toList(); val out = StringBuilder(); var pos = 0; var i = 0
        fun word(k: Int) = w[k].value.lowercase().trim('"', '\'', '׳', '״')
        while (i < w.size) {
            var hit = 0; var pre = 0
            for (cut in 0..2) {
                val x = word(i); if (cut > 0 && (x.length - cut < 2 || x[cut - 1] !in "ולבמשהכ")) break
                val l = names[x.drop(cut)]?.firstOrNull { n -> i + n.size <= w.size && (1 until n.size).all { k -> word(i + k) == n[k] && s.substring(w[i + k - 1].range.last + 1, w[i + k].range.first).let { g -> g.length in 1..2 && g.all { it == ' ' || it == '-' || it == '־' } } } }
                if (l != null) { hit = l.size; pre = cut; break }
            }
            if (hit == 0) { i++; continue }
            out.append(s, pos, w[i].range.first + pre).append(HIDDEN); pos = w[i + hit - 1].range.last + 1; i += hit
        }
        return out.append(s, pos, s.length).toString()
    }
}
