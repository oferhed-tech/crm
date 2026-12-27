package com.oferhed.crmnew

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/**
 * The smart filter. A message from someone without a ticket waits on the phone.
 * After the quiet minutes (Settings, default 3; mail at once) (each new message restarts them) the whole exchange is judged:
 *   request -> a ticket opens; noise -> nothing; unclear -> the "לא ברור" list, where ✓ opens a ticket.
 * Unclear items not marked disappear after 2 days. Family and friends never open a ticket.
 * A message from someone who already has a ticket joins it at once.
 */
object Filter {
    /** WhatsApp: minutes of quiet before a new person's messages are judged (Settings, default 3). Mail: judged at once. */
    fun quietMin(c: Context): Int {
        val p = prefs(c)
        // the default was 3 minutes; it is now 1 (once: a value of 3 left from the old default becomes 1)
        if (!p.getBoolean("quiet1", false)) { if (p.getInt("quietMin", 1) == 3) p.edit().putInt("quietMin", 1).apply(); p.edit().putBoolean("quiet1", true).apply() }
        return p.getInt("quietMin", 1)
    }
    fun setQuietMin(c: Context, m: Int) = prefs(c).edit().putInt("quietMin", m.coerceIn(0, 120)).apply()
    fun quietMs(c: Context) = quietMin(c) * 60_000L
    private fun waitFor(c: Context, pkg: String) = if (Fs.kindOf(pkg) == "mail") 0L else quietMs(c)
    const val UNCLEAR_MS = 2 * 24 * 60 * 60_000L

    private fun prefs(c: Context) = c.getSharedPreferences("crmnew_filter", Context.MODE_PRIVATE)

    data class Pending(val sender: String, val pkg: String, val msgs: List<Triple<String, Long, String>>,
                       val last: Long, val state: String, val expire: Long, val why: String)

    private fun load(c: Context): JSONObject = try { JSONObject(prefs(c).getString("pending", "{}")) } catch (e: Exception) { JSONObject() }
    private fun store(c: Context, o: JSONObject) = prefs(c).edit().putString("pending", o.toString()).apply()

    // ---------- family and friends ----------

    fun family(c: Context): Set<String> = prefs(c).getStringSet("family", emptySet()) ?: emptySet()
    fun setFamily(c: Context, names: Set<String>) = prefs(c).edit().putStringSet("family", names.map { WaListener.clean(it) }.filter { it.isNotEmpty() }.toSet()).apply()
    /** Phone numbers of family and friends (last 9 digits), from the contacts picked. */
    fun familyPhones(c: Context): Set<String> = prefs(c).getStringSet("familyPhones", emptySet()) ?: emptySet()
    fun addFamilyPhones(c: Context, phones: Collection<String>) {
        val add = phones.map { it.filter { ch -> ch.isDigit() }.takeLast(9) }.filter { it.length == 9 }
        if (add.isNotEmpty()) prefs(c).edit().putStringSet("familyPhones", familyPhones(c) + add).apply()
    }
    fun removeFamilyPhones(c: Context, phones: Collection<String>) {
        val rm = phones.map { it.filter { ch -> ch.isDigit() }.takeLast(9) }.toSet()
        prefs(c).edit().putStringSet("familyPhones", familyPhones(c) - rm).apply()
    }

    /**
     * Only for comparing names with the family list: no emoji, @, marks or extra spaces, any case.
     * Names are never stored or shown this way, and normal intake does not use it.
     */
    fun familyKey(s: String): String = WaListener.clean(s).lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private val phoneCache = HashMap<String, Pair<Long, Set<String>>>()

    /** The phones saved in the contacts under exactly this name, last 9 digits (needs the contacts permission). */
    fun phonesOf(c: Context, name: String): Set<String> {
        synchronized(phoneCache) { phoneCache[name]?.let { if (System.currentTimeMillis() - it.first < 600_000) return it.second } }
        if (c.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return emptySet()
        val out = HashSet<String>()
        try {
            c.contentResolver.query(android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER),
                android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + "=?", arrayOf(name), null)?.use { cur ->
                while (cur.moveToNext()) cur.getString(0)?.filter { it.isDigit() }?.takeLast(9)?.takeIf { it.length == 9 }?.let { out.add(it) }
            }
        } catch (_: Exception) {}
        synchronized(phoneCache) { if (phoneCache.size > 2000) phoneCache.clear(); phoneCache[name] = System.currentTimeMillis() to out }
        return out
    }

    /**
     * Family and friends: the same name once emoji, @ and marks are left out, or the same phone number.
     * A group's title like "קבוצה: שם" is checked by the sender's part too.
     */
    fun isFamily(c: Context, sender: String): Boolean {
        val names = family(c); val phones = familyPhones(c)
        if (names.isEmpty() && phones.isEmpty()) return false
        val keys = names.map { familyKey(it) }.filter { it.isNotEmpty() }.toSet()
        val raw = WaListener.clean(sender)
        val parts = listOf(raw) + (if (raw.contains(": ")) listOf(raw.substringAfterLast(": "), raw.substringBefore(": ")) else emptyList())
        for (p in parts) {
            val k = familyKey(p)
            if (k.isNotEmpty() && k in keys) return true
            val d = p.filter { it.isDigit() }
            if (d.length >= 9 && d.takeLast(9) in phones) return true
        }
        if (phones.isNotEmpty() && phonesOf(c, raw).any { it in phones }) return true
        return false
    }

    /** Takes a name off the list, with the phones saved for it in the contacts. */
    fun removeFamily(c: Context, name: String) {
        setFamily(c, family(c) - name)
        synchronized(phoneCache) { phoneCache.remove(name) }
        removeFamilyPhones(c, phonesOf(c, name))
    }

    /** Open tickets of family and friends go to the archive (closed, nothing deleted). Returns how many. */
    fun familySweep(c: Context, tickets: List<Fs.Ticket>): Int {
        if (family(c).isEmpty() && familyPhones(c).isEmpty()) return 0
        var n = 0
        for (t in tickets) {
            if (t.archived || t.status == "closed" || t.id in Archive.restored(c)) continue
            val ph = t.phone.filter { it.isDigit() }
            val fam = isFamily(c, t.name) || t.aliases.any { isFamily(c, it) } || (ph.length >= 9 && ph.takeLast(9) in familyPhones(c))
            if (fam && Archive.queue(c, t, "משפחה וחברים")) n++
        }
        return n
    }

    // ---------- intake ----------

    /** Called for every real message from the notification listener. */
    @Synchronized
    fun incoming(c: Context, sender: String, text: String, pkg: String, at: Long, phoneHint: String = "") {
        if (isFamily(c, sender) || (phoneHint.isNotBlank() && isFamily(c, phoneHint))) return
        val idx = Fs.index(c)[WaListener.clean(sender)]
        // an open ticket: the message joins it at once
        if (idx != null && idx.status != "closed") { Fs.add(c, sender, text, pkg, at); return }
        // the same phone number as an open ticket, even under another name: joins that ticket
        openByPhone(c, sender, phoneHint)?.let { Fs.add(c, sender, text, pkg, at, it.id); return }
        // no ticket, or only a closed one: wait for the quiet time and judge (a closed one: same matter or new?)
        val all = load(c)
        val p = all.optJSONObject(sender) ?: JSONObject().put("sender", sender).put("pkg", pkg).put("msgs", JSONArray()).put("state", "wait")
        if (idx != null) p.put("closed", idx.id)
        val msgs = p.getJSONArray("msgs")
        for (i in 0 until msgs.length()) { val m = msgs.getJSONObject(i); if (m.getString("t") == text && m.getLong("at") == at) return }
        msgs.put(JSONObject().put("t", text).put("at", at).put("pkg", pkg))
        p.put("last", System.currentTimeMillis())
        if (p.optString("state") == "unclear") p.put("state", "wait") // a new message: judge again after the quiet time
        all.put(sender, p)
        store(c, all)
        schedule(c, System.currentTimeMillis() + waitFor(c, pkg) + 5_000)
    }

    private fun last9(s: String) = s.filter { it.isDigit() }.takeLast(9)

    /**
     * The open ticket with the same phone number as this sender: the number in the title (an unsaved
     * number), the number WhatsApp passed along, or the number saved in the contacts under this name.
     * Names are compared as they are; nothing about them is changed.
     */
    fun openByPhone(c: Context, sender: String, phoneHint: String = ""): Fs.Idx? {
        val mine = HashSet<String>()
        last9(WaListener.clean(sender)).takeIf { it.length == 9 && WaListener.clean(sender).count { ch -> ch.isDigit() } >= 9 }?.let { mine.add(it) }
        last9(phoneHint).takeIf { it.length == 9 }?.let { mine.add(it) }
        mine.addAll(phonesOf(c, WaListener.clean(sender)))
        if (mine.isEmpty()) return null
        val open = Fs.index(c).values.filter { it.status != "closed" }.distinctBy { it.id }
        return open.filter { t ->
            val tp = HashSet<String>()
            last9(t.phone).takeIf { it.length == 9 }?.let { tp.add(it) }
            if (tp.none { it in mine }) tp.addAll(phonesOf(c, t.name))
            tp.any { it in mine }
        }.maxByOrNull { it.updated }
    }

    private fun schedule(c: Context, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(c, 41, Intent(c, FilterAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    // ---------- judging ----------

    /** Judges everything whose quiet time is over, and drops unclear items older than 2 days. Runs off the main thread. */
    @Synchronized
    fun process(c: Context) {
        val now = System.currentTimeMillis()
        val all = load(c)
        var next = Long.MAX_VALUE
        for (sender in all.keys().asSequence().toList()) {
            val p = all.getJSONObject(sender)
            when (p.optString("state")) {
                "unclear" -> if (now > p.optLong("expire")) all.remove(sender)
                "wait" -> {
                    val due = p.optLong("last") + waitFor(c, p.optString("pkg"))
                    if (now < due) { next = minOf(next, due); continue }
                    if (isFamily(c, sender)) { all.remove(sender); continue }
                    // someone who opened a ticket meanwhile (by share or ✓) just joins it
                    val idx = Fs.index(c)[WaListener.clean(sender)]
                    val hasOpen = idx != null && idx.status != "closed"
                    val samePhone = if (hasOpen) null else openByPhone(c, sender)
                    val texts = texts(p)
                    val (verdict, why) = if (hasOpen || samePhone != null) "request" to "" else judge(c, sender, texts)
                    // a mail: the line in Settings tells what became of it after the quiet time
                    if (Fs.kindOf(p.optString("pkg")) == "mail") MailLog.note(c, "מייל מ-$sender: " + when (verdict) {
                        "request" -> "נפתחה פנייה"
                        "noise" -> "נבדק, לא נמצאה בקשה, לא נפתחה פנייה"
                        "retry" -> "הבדיקה לא הצליחה, ינסה שוב בעוד 5 דקות"
                        else -> "לא ברור, נכנס לרשימת \"לא ברור\""
                    })
                    when (verdict) {
                        "request" -> { if (hasOpen) open(c, p) else if (samePhone != null) open(c, p, samePhone.id) else openOrNew(c, p, texts); all.remove(sender) }
                        "noise" -> all.remove(sender)
                        "retry" -> { p.put("last", now - waitFor(c, p.optString("pkg")) + 5 * 60_000L); next = minOf(next, now + 5 * 60_000L) }
                        else -> { p.put("state", "unclear").put("expire", now + UNCLEAR_MS).put("why", why) }
                    }
                }
            }
        }
        store(c, all)
        if (next != Long.MAX_VALUE) schedule(c, next + 5_000)
    }

    private fun texts(p: JSONObject): List<String> {
        val m = p.getJSONArray("msgs")
        return (0 until m.length()).map { m.getJSONObject(it).getString("t") }
    }

    /** Opens the ticket: every waiting message goes to Firebase as usual (ticket: a new ticket's id, or the person's). */
    private fun open(c: Context, p: JSONObject, ticket: String = "") {
        val m = p.getJSONArray("msgs")
        for (i in 0 until m.length()) {
            val x = m.getJSONObject(i)
            Fs.add(c, p.getString("sender"), x.getString("t"), x.optString("pkg", p.optString("pkg")), x.getLong("at"), ticket)
        }
    }

    // ---------- someone whose ticket was closed writes again ----------

    /** How many days after closing a ticket can open again on the same matter (Settings). */
    fun reopenDays(c: Context) = prefs(c).getInt("reopenDays", 7)
    fun setReopenDays(c: Context, d: Int) = prefs(c).edit().putInt("reopenDays", d.coerceIn(0, 365)).apply()

    private fun ms(iso: String): Long = try {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US); f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        f.parse(iso.take(19))!!.time
    } catch (e: Exception) { 0L }

    /**
     * Within the reopen window, the same matter opens the closed ticket again. A different matter,
     * one the AI can't tell, or any message after the window opens a new ticket that shows
     * "הייתה לו פנייה קודמת בנושא ..." with a link to the old one. The old one stays closed.
     */
    private fun openOrNew(c: Context, p: JSONObject, texts: List<String>) {
        val closed = p.optString("closed")
        if (closed.isEmpty()) { open(c, p); return }
        val old = Fs.ticket(c, closed)
        if (old != null && old.status != "closed") { open(c, p); return }
        val inWindow = old != null && System.currentTimeMillis() - ms(old.updated) <= reopenDays(c) * 86_400_000L
        val place = old?.let { it.div + (if (it.dep.isNotEmpty()) " · " + it.dep else "") } ?: ""
        val topic = if (inWindow) Ai.sameTopic(c, old!!.summary, place, texts.map { mask(it) }) else "new"
        if (topic == "same") { open(c, p); return }
        val about = old?.summary?.takeIf { it.isNotBlank() && it != "-" } ?: place.ifBlank { old?.lastText?.take(60) ?: "" }
        val id = Fs.sha(p.getString("sender") + "|" + System.currentTimeMillis())
        val m = p.getJSONArray("msgs")
        for (i in 0 until m.length()) {
            val x = m.getJSONObject(i)
            Fs.add(c, p.getString("sender"), x.getString("t"), x.optString("pkg", p.optString("pkg")), x.getLong("at"), id, closed, about)
        }
    }

    // ---------- the "לא ברור" list ----------

    fun unclear(c: Context): List<Pending> {
        val now = System.currentTimeMillis()
        val all = load(c)
        return all.keys().asSequence().mapNotNull { k ->
            val p = all.getJSONObject(k)
            if (p.optString("state") != "unclear" || now > p.optLong("expire")) return@mapNotNull null
            val m = p.getJSONArray("msgs")
            Pending(k, p.optString("pkg"), (0 until m.length()).map { val x = m.getJSONObject(it); Triple(x.getString("t"), x.getLong("at"), x.optString("pkg")) },
                p.optLong("last"), "unclear", p.optLong("expire"), p.optString("why"))
        }.sortedByDescending { it.last }.toList()
    }

    /** ✓: open a ticket. */
    @Synchronized fun accept(c: Context, sender: String) {
        val all = load(c); val p = all.optJSONObject(sender) ?: return
        Ai.learn(c, "request", texts(p).joinToString(" "), sender, "request")
        openOrNew(c, p, texts(p)); all.remove(sender); store(c, all)
    }

    /** ✗: not a request. */
    @Synchronized fun dismiss(c: Context, sender: String) {
        val all = load(c)
        all.optJSONObject(sender)?.let { Ai.learn(c, "request", texts(it).joinToString(" "), sender, "noise") }
        all.remove(sender); store(c, all)
    }

    fun waitingCount(c: Context): Int {
        val all = load(c)
        return all.keys().asSequence().count { all.getJSONObject(it).optString("state") == "wait" }
    }

    // ---------- the judgment itself ----------

    private val ID = Regex("(?<!\\d)\\d{9}(?!\\d)")
    private val PHONE = Regex("(?<!\\d)(\\+?972[- ]?|0)(5\\d|[2-489]|7\\d)[- ]?\\d{3}[- ]?\\d{4}(?!\\d)")
    private val STREET = Regex(
        "(ב?(רחוב|רח['׳]|רח\\.|שדרות|שדר['׳]|שד['׳]|שד\\.|סמטת|סמ['׳]|דרך|כיכר|ככר|שכונת|שכ['׳]))\\s+[א-ת\"'׳״\\-]+(\\s+[א-ת\"'׳״\\-]+){0,3}(\\s*\\d{1,4}[א-ת]?)?")
    private val NUMBERED = Regex("(?<![\\d])([א-ת][א-ת\"'׳״\\-]{1,20}(\\s+[א-ת][א-ת\"'׳״\\-]{1,20}){0,2})\\s+\\d{1,4}[א-ת]?(\\s*/\\s*\\d{1,4})?(?=[\\s,.]|$)")
    private val NOT_STREET = setOf("בשעה", "שעה", "עד", "גיל", "בגיל", "בן", "בת", "יש", "עם", "תוך", "אחרי", "לפני", "כבר", "רק",
        "מעל", "מתחת", "בערך", "כמעט", "לי", "לו", "לה", "לנו", "להם", "של", "שילמתי", "שילמנו", "מחיר", "סכום", "כיתה", "בכיתה", "מתוך", "פי")
    private val UNIT = Regex("(דירה|דירת|קומה|כניסה|בניין|בנין|מספר בית|ת\\.?ד\\.?)\\s*[א-ת]?\\d{0,4}[א-ת]?")
    private val EMAIL = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")

    /** Before anything goes to the AI: ID numbers, phone numbers, e-mails and addresses are hidden. */
    fun mask(s: String): String {
        var x = ID.replace(s, "*********")
        x = PHONE.replace(x, "[טלפון]")
        x = EMAIL.replace(x, "[מייל]")
        x = STREET.replace(x, "[כתובת]")
        x = UNIT.replace(x) { if (it.value.any { c -> c.isDigit() }) "[כתובת]" else it.value }
        // "הרצל 10" / "בן גוריון 5/3": a Hebrew word or two followed by a house number
        x = NUMBERED.replace(x) { m ->
            val last = m.groupValues[1].split(" ").last()
            if (last in NOT_STREET) m.value else "[כתובת]"
        }
        return x
    }

    private val NOISE_LINE = Regex(
        "^(תודה( רבה)?|תודה לך|תודות|אוקי+|אוקיי|אוקי תודה|סבבה|בסדר|מעולה|יופי|אחלה|שבת שלום|בוקר טוב|ערב טוב|לילה טוב|שבוע טוב|חג שמח|" +
        "שנה טובה|מזל טוב|בהצלחה|כן|לא|👍|🙏|❤️|ok|okay|thanks|thank you|thx)[!. ]*$", RegexOption.IGNORE_CASE)
    private val MEDIA_ONLY = Regex("^(📷|🎥|🎤|📄|🎵|👾)?\\s*(תמונה|סרטון|וידאו|סטיקר|GIF|קובץ|הודעה קולית|Photo|Video|Sticker|GIF|Audio|Voice message|Document)\\s*$", RegexOption.IGNORE_CASE)
    private val REACTION = Regex("(הגיב|הגיבה|הגיב/ה|Reacted|reacted) .{1,4} (ל|to)")
    private val ONLY_EMOJI = Regex("^[\\p{So}\\p{Sk}\\p{Cs}\\u200d\\ufe0f\\s]+$")

    /** "נשלחה תמונה", "נשלחו 4 תמונות" and the like, as the reader and some phones write a picture. */
    private val SENT_MEDIA = Regex("^(נשלח|נשלחה|נשלחו)\\s+(\\d+\\s+)?(תמונה|תמונות|סרטון|סרטונים|קובץ|קבצים|סטיקר|הודעה קולית)$")
    private val EDGE_EMOJI = Regex("^[\\p{So}\\p{Sk}\\p{Cs}\\u200d\\ufe0f\\s]+|[\\p{So}\\p{Sk}\\p{Cs}\\u200d\\ufe0f\\s]+$")

    /** A greeting, a thanks, a reaction, or a picture with nothing else (also "📷 שבת שלום 🍷"). */
    fun isNoise(t: String): Boolean {
        val x = WaListener.clean(t)
        if (x.isEmpty() || REACTION.containsMatchIn(x) || ONLY_EMOJI.matches(x) || MEDIA_ONLY.matches(x)) return true
        val core = EDGE_EMOJI.replace(x, "").trim()
        return core.isEmpty() || NOISE_LINE.matches(core) || MEDIA_ONLY.matches(core) || SENT_MEDIA.matches(core)
    }

    /** "request", "noise", "unclear", or "retry" (the AI could not be reached), with a short reason. */
    fun judge(c: Context, sender: String, texts: List<String>): Pair<String, String> {
        if (texts.all { isNoise(it) }) return "noise" to ""
        if (!Ai.anyKey(c)) return "unclear" to "אין מפתח של בינה מלאכותית, לכן כל הודעה שאינה רעש מחכה לסימון שלך"
        return Ai.judge(c, sender, texts.map { mask(it) })
    }
}

/** Wakes up when a quiet time is over. */
class FilterAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val r = goAsync()
        Thread { try { Filter.process(c.applicationContext) } catch (_: Exception) {} finally { r.finish() } }.start()
    }
}
