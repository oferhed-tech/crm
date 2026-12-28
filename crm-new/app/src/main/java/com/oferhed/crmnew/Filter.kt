package com.oferhed.crmnew

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/**
 * The smart filter. Every message of someone without an open ticket is first saved on the phone, and only then looked at.
 * After the quiet minutes (Settings; mail at once; each new message restarts them) the whole exchange is judged:
 *   request -> a ticket opens; unclear -> the "לא ברור" list for a week, where ✓ opens a ticket;
 *   no request -> the same list, marked "נפסלה", for two days, and it is judged again together with the person's next message.
 * Only thanks, greetings, stickers and reactions are dropped. An exchange with an ID number is never dropped.
 * Family and friends never open a ticket. A message from someone who already has a ticket joins it at once.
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
    private const val DAY = 86_400_000L
    const val UNCLEAR_MS = 7 * DAY
    const val REJECTED_MS = 2 * DAY
    private const val NEVER = Long.MAX_VALUE / 2
    private const val RETRY_MS = 5 * 60_000L
    private const val TRIES = 3
    /** How long a voice message waits to be written out before it goes on without its words. */
    private const val VOICE_MS = 8 * 60_000L

    private fun prefs(c: Context) = c.getSharedPreferences("crmnew_filter", Context.MODE_PRIVATE)

    /** state: "unclear", or "rejected" (the AI found no request in it). */
    data class Pending(val sender: String, val pkg: String, val msgs: List<Triple<String, Long, String>>,
                       val last: Long, val state: String, val expire: Long, val why: String)

    /** Held only while the saved list is read and written, never while the network or the AI is asked. */
    private val lock = Any()
    private fun load(c: Context): JSONObject = try { JSONObject(prefs(c).getString("pending", "{}")!!) } catch (e: Exception) { JSONObject() }
    private fun store(c: Context, o: JSONObject) = prefs(c).edit().putString("pending", o.toString()).commit()

    // Messages that were already taken in. WhatsApp posts a chat's last messages again with every new one.
    private const val SEEN = 3000
    private fun seenList(c: Context) = (prefs(c).getString("seen", "") ?: "").split(',').filter { it.isNotEmpty() }
    private fun saveSeen(c: Context, l: List<String>) = prefs(c).edit().putString("seen", l.takeLast(SEEN).joinToString(",")).commit()
    /** True the first time this message is met; remembers it. */
    fun firstTime(c: Context, key: String): Boolean = synchronized(lock) {
        val k = Fs.sha(key).take(12); val l = seenList(c)
        if (k in l) false else { saveSeen(c, l + k); true }
    }
    /** The words alone, for a message that is met once as a notification and once on the screen. */
    private fun wordsKey(sender: String, text: String) = Fs.sha("w|" + WaListener.clean(sender) + "|" + Fs.flat(text)).take(12)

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

    /**
     * Called for every real message from the notification listener. It is saved before anything else, so a phone that
     * closes the app in the middle loses nothing. [hold]: a voice message that is being written out now.
     */
    fun incoming(c: Context, sender: String, text: String, pkg: String, at: Long, phoneHint: String = "", group: Boolean = false, hold: Boolean = false) {
        if (isFamily(c, sender) || (phoneHint.isNotBlank() && isFamily(c, phoneHint))) return
        if (!save(c, sender, text, pkg, at, phoneHint, group, hold)) return
        if (join(c, sender)) Fs.flush(c)
    }

    /** False when this very message was already taken in before. */
    private fun save(c: Context, sender: String, text: String, pkg: String, at: Long, hint: String, group: Boolean, hold: Boolean, screen: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val key = Fs.sha("$pkg|$sender|$text|$at").take(12); val words = wordsKey(sender, text)
            val seen = seenList(c)
            if (key in seen || (screen && words in seen)) return false
            val all = load(c)
            val p = all.optJSONObject(sender) ?: JSONObject().put("sender", sender).put("pkg", pkg).put("msgs", JSONArray()).put("state", "wait").put("screen", screen)
            if (p.optString("state") == "rejected") p.put("msgs", recent(p.getJSONArray("msgs"), now))
            val msgs = p.getJSONArray("msgs")
            val m = JSONObject().put("t", text).put("at", at).put("pkg", pkg)
            if (hold) m.put("hold", now + VOICE_MS)
            msgs.put(m)
            if (hint.isNotEmpty()) p.put("hint", hint)
            p.put("group", group).put("tries", 0)
            // what was only seen in an open chat never opens a ticket alone; a notification counts as usual
            p.put("screen", screen)
            when (p.optString("state")) {
                "wait" -> p.put("last", now)
                "unclear", "rejected" -> if (wakes(p, text)) {
                    if (p.optString("state") == "unclear") p.put("wasUnclear", true)
                    p.put("state", "wait").put("last", now)
                }
            }
            all.put(sender, p)
            store(c, all)
            saveSeen(c, seen + key + words)
        }
        if (!screen && Fs.kindOf(pkg) == "wa") WaLog.note(c, sender, "התקבלה, מחכה לבדיקה")
        schedule(c, now + (if (hold) VOICE_MS else waitFor(c, pkg)) + 5_000)
        return true
    }

    private fun recent(a: JSONArray, now: Long) = JSONArray().apply {
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (now - it.optLong("at") < REJECTED_MS) put(it) } }

    /** "תודה" or an emoji after an exchange that was already judged is no reason to judge it again; a picture after words is. */
    private fun wakes(p: JSONObject, text: String): Boolean =
        !Words.isNoise(text) || (Words.isPicture(text) && texts(p).any { !Words.isNoise(it) && it != text })

    /**
     * The person has an open ticket (by name, or by the same phone number under another name): what waits joins it at once.
     * True when something moved to the queue. When the tickets can't be read nothing moves, and it is tried again later.
     */
    private fun join(c: Context, sender: String): Boolean {
        val idx = Fs.indexOrNull(c) ?: return false
        val mine = idx[WaListener.clean(sender)]
        val hint = synchronized(lock) { load(c).optJSONObject(sender)?.optString("hint") } ?: return false
        val to = if (mine != null && mine.status != "closed") "" else openByPhone(c, sender, hint, idx)?.id ?: return false
        return moveTo(c, sender, to, "הצטרפה לפנייה הפתוחה שלו")
    }

    /** Everything of this person that is not being written out now goes to the queue of the ticket [to] ("" = his own). */
    private fun moveTo(c: Context, sender: String, to: String, note: String): Boolean = synchronized(lock) {
        val all = load(c); val p = all.optJSONObject(sender) ?: return@synchronized false
        if (p.optString("state") == "opening") return@synchronized false
        val m = p.getJSONArray("msgs"); val stay = JSONArray(); val go = ArrayList<JSONObject>(); val now = System.currentTimeMillis()
        for (i in 0 until m.length()) m.getJSONObject(i).let { x ->
            if (x.optLong("hold") > now) stay.put(x) else go.add(Fs.item(sender, x.getString("t"), x.optString("pkg", p.optString("pkg")), x.getLong("at"), to)) }
        if (go.isEmpty()) return@synchronized false
        // first into the queue, then off this list: in between it is in both, and the same message is never written twice
        Fs.enqueue(c, go)
        if (stay.length() == 0) all.remove(sender) else all.put(sender, p.put("msgs", stay).put("state", "wait"))
        store(c, all)
        if (Fs.kindOf(p.optString("pkg")) == "wa") WaLog.note(c, sender, note)
        true
    }

    /** A held voice message is written out, or could not be ([words] empty): it goes on like any other. */
    fun voiceDone(c: Context, sender: String, text: String, pkg: String, at: Long, words: String) {
        var found = false
        synchronized(lock) {
            val all = load(c); val p = all.optJSONObject(sender)
            val m = p?.optJSONArray("msgs")
            if (m != null) for (i in 0 until m.length()) m.getJSONObject(i).let { x ->
                if (x.optLong("at") == at && x.optString("t") == text) { found = true; x.remove("hold"); if (words.isNotEmpty()) x.put("t", words) } }
            if (found) {
                // the words came after the exchange was judged without them: once more, with them
                if (words.isNotEmpty() && p!!.optString("state") in setOf("unclear", "rejected")) p.put("wasUnclear", true).put("state", "wait").put("tries", 0)
                store(c, all)
            }
        }
        if (!found) { if (words.isNotEmpty()) incoming(c, sender, words, pkg, at); return }
        if (join(c, sender)) Fs.flush(c)
    }

    // ---------- messages seen in an open chat (off unless the user turns it on) ----------

    fun openChat(c: Context) = prefs(c).getBoolean("openChat", false)
    fun setOpenChat(c: Context, on: Boolean) = prefs(c).edit().putBoolean("openChat", on).apply()

    /** What a person without a ticket wrote in a chat that is open on the screen. A request waits in "לא ברור"; it never opens a ticket alone. */
    fun fromScreen(c: Context, sender: String, msgs: List<Pair<String, Long>>, pkg: String) {
        if (!openChat(c) || Ai.paidPaused(c) || isFamily(c, sender) || Profile.isManager(c, sender)) return
        val now = System.currentTimeMillis()
        // a chat that already waits because of a notification is judged as usual
        if (load(c).optJSONObject(sender)?.optBoolean("screen") == false) return
        for ((t, at) in msgs) if (now - at < DAY && !Words.isNoise(t)) save(c, sender, t, pkg, at, "", group = false, hold = false, screen = true)
    }

    private fun last9(s: String) = s.filter { it.isDigit() }.takeLast(9)

    /**
     * The open ticket with the same phone number as this sender: the number in the title (an unsaved
     * number), the number WhatsApp passed along, or the number saved in the contacts under this name.
     * Names are compared as they are; nothing about them is changed.
     */
    fun openByPhone(c: Context, sender: String, phoneHint: String = "", idx: Map<String, Fs.Idx> = Fs.index(c)): Fs.Idx? {
        val mine = HashSet<String>()
        last9(WaListener.clean(sender)).takeIf { it.length == 9 && WaListener.clean(sender).count { ch -> ch.isDigit() } >= 9 }?.let { mine.add(it) }
        last9(phoneHint).takeIf { it.length == 9 }?.let { mine.add(it) }
        mine.addAll(phonesOf(c, WaListener.clean(sender)))
        if (mine.isEmpty()) return null
        val open = idx.values.filter { it.status != "closed" }.distinctBy { it.id }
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

    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var again = false

    /** Judges everything whose quiet time is over. Off the main thread. One at a time; a call meanwhile makes it look once more. */
    fun process(c: Context) {
        again = true
        while (again) {
            if (!running.compareAndSet(false, true)) return
            try { again = false; round(c) } finally { running.set(false) }
        }
    }

    private fun round(c: Context) {
        var next = Long.MAX_VALUE
        val due = ArrayList<String>()
        synchronized(lock) {
            val now = System.currentTimeMillis(); val all = load(c); var changed = false
            for (sender in all.keys().asSequence().toList()) {
                val p = all.getJSONObject(sender)
                when (p.optString("state")) {
                    "unclear", "rejected" -> if (now > p.optLong("expire")) { all.remove(sender); changed = true }
                    // the app was closed while this one was being opened: open it now
                    "opening" -> if (now - p.optLong("since") > 5 * 60_000L) due.add(sender)
                    else -> {
                        val m = p.getJSONArray("msgs")
                        val held = (0 until m.length()).maxOfOrNull { m.getJSONObject(it).optLong("hold") } ?: 0
                        val at = maxOf(p.optLong("last") + waitFor(c, p.optString("pkg")), held, p.optLong("retryAt"))
                        if (now >= at) due.add(sender) else next = minOf(next, at)
                    }
                }
            }
            if (changed) store(c, all)
        }
        var sent = false
        for (sender in due) try { if (one(c, sender)) sent = true } catch (_: Exception) { next = minOf(next, System.currentTimeMillis() + RETRY_MS) }
        if (sent) Fs.flush(c)
        val now = System.currentTimeMillis()
        load(c).let { all -> all.keys().forEach { k -> all.getJSONObject(k).optLong("retryAt").let { if (it > now) next = minOf(next, it) } } }
        if (next != Long.MAX_VALUE) schedule(c, maxOf(next, System.currentTimeMillis()) + 5_000)
    }

    /** One person's exchange. True when messages moved to the queue. */
    private fun one(c: Context, sender: String): Boolean {
        val p = synchronized(lock) { load(c).optJSONObject(sender) } ?: return false
        val mail = Fs.kindOf(p.optString("pkg")) == "mail"
        fun tell(what: String) { if (mail) MailLog.note(c, "מייל מ-$sender: $what") else if (!p.optBoolean("screen")) WaLog.note(c, sender, what) }
        if (p.optString("state") == "opening") { openNow(c, sender, p); return true }
        if (isFamily(c, sender)) { synchronized(lock) { val all = load(c); all.remove(sender); store(c, all) }; return false }
        // without the list of tickets it is not known who this is: nothing is judged and nothing is thrown away
        val idx = Fs.indexOrNull(c)
        if (idx == null) { change(c, sender) { it.put("retryAt", System.currentTimeMillis() + RETRY_MS) }; tell("אין חיבור כרגע, מחכה בטלפון"); return false }
        if (join(c, sender)) return true
        idx[WaListener.clean(sender)]?.let { p.put("closed", it.id) }
        val texts = texts(p)
        val r = decide(c, sender, p, texts)
        val now = System.currentTimeMillis()
        val seenN = p.getJSONArray("msgs").length()
        return when (r.verdict) {
            "request" -> {
                if (p.optBoolean("screen")) { settle(c, sender, seenN, "unclear", UNCLEAR_MS, "נראתה בקשה בצ'אט פתוח. לפתוח פנייה?", "screen"); return false }
                if (!claim(c, sender, p.optString("closed"), false)) return false
                openNow(c, sender, synchronized(lock) { load(c).optJSONObject(sender) } ?: return false)
                tell("נפתחה פנייה"); true
            }
            "drop" -> { settle(c, sender, seenN, "", 0, "", ""); tell(if (mail) "נבדק, לא נמצאה בקשה, לא נפתחה פנייה" else "תודה, ברכה או תגובה, לא נשמרה"); false }
            "noise" -> {
                // a private chat that was only open on the screen leaves no trace
                if (p.optBoolean("screen")) settle(c, sender, seenN, "", 0, "", "")
                else { settle(c, sender, seenN, "rejected", REJECTED_MS, r.why, r.kind); tell("לא נמצאה בקשה, מחכה יומיים ברשימת \"לא ברור\"") }
                false
            }
            "retry" -> {
                val tries = p.optInt("tries") + 1
                if (tries >= TRIES) { settle(c, sender, seenN, "unclear", UNCLEAR_MS, "הבינה המלאכותית הייתה עמוסה, ולכן ההודעה לא נבדקה", "busy"); tell("הבינה המלאכותית עמוסה, נכנסה לרשימת \"לא ברור\"") }
                else { change(c, sender) { it.put("tries", tries).put("retryAt", now + RETRY_MS) }; tell("הבדיקה לא הצליחה, ניסיון נוסף בעוד 5 דקות") }
                false
            }
            else -> { settle(c, sender, seenN, "unclear", if (r.kind == "id") NEVER else UNCLEAR_MS, r.why, r.kind); tell("לא ברור, נכנסה לרשימת \"לא ברור\""); false }
        }
    }

    private fun change(c: Context, sender: String, f: (JSONObject) -> Unit) = synchronized(lock) {
        val all = load(c); all.optJSONObject(sender)?.let { f(it); store(c, all) }; Unit }

    /** Writes the decision, unless the person wrote again while it was made: then the whole exchange is judged again. [state] "" = leaves the list. */
    private fun settle(c: Context, sender: String, seen: Int, state: String, keep: Long, why: String, kind: String) = synchronized(lock) {
        val all = load(c); val p = all.optJSONObject(sender) ?: return@synchronized
        if (p.getJSONArray("msgs").length() != seen || p.optString("state") != "wait") return@synchronized
        if (state.isEmpty()) all.remove(sender)
        else { p.remove("retryAt"); p.put("state", state).put("expire", if (keep == NEVER) NEVER else System.currentTimeMillis() + keep).put("why", why).put("kind", kind).put("tries", 0) }
        store(c, all); Unit
    }

    private class Said(val verdict: String, val why: String = "", val kind: String = "ai")

    /** request | noise | unclear | retry | drop (only thanks, greetings, stickers). */
    private fun decide(c: Context, sender: String, p: JSONObject, texts: List<String>): Said {
        val mail = Fs.kindOf(p.optString("pkg")) == "mail"
        // in a group nobody is asked to listen to every voice message
        val voice = !p.optBoolean("group") && texts.any { Words.voiceNoWords(it) }
        val words = texts.filter { !Words.isNoise(it) && !Words.voiceNoWords(it) }
        if (words.isEmpty()) return when {
            voice -> Said("unclear", "הודעה קולית שלא תומללה. אפשר להאזין לה בוואטסאפ", "voice")
            texts.any { Words.isPicture(it) || Words.voiceNoWords(it) } -> Said("noise", "תמונה, קובץ או הקלטה בלי מילים", "picture")
            else -> Said("drop")
        }
        if (!Ai.anyKey(c)) return Said("unclear", "אין מפתח של בינה מלאכותית, לכן כל הודעה שאינה רעש מחכה לסימון שלך", "nokey")
        val (v, why) = Ai.judge(c, texts.map { Journal.hide(it, sender) }, recheck = !mail)
        val id = !mail && texts.any { Words.hasId(it) }
        return when {
            v == "noise" && id -> Said("unclear", "נשלח מספר תעודת זהות או מספר דומה", "id")
            v == "noise" && voice -> Said("unclear", "יש גם הודעה קולית שלא תומללה", "voice")
            v == "noise" && p.optBoolean("wasUnclear") -> Said("unclear", why)
            v == "noise" && mail -> Said("drop")
            v == "unclear" && id -> Said("unclear", why, "id")
            else -> Said(v, why)
        }
    }

    private fun texts(p: JSONObject): List<String> {
        val m = p.getJSONArray("msgs")
        return (0 until m.length()).map { m.getJSONObject(it).getString("t") }
    }

    // ---------- someone whose ticket was closed writes again ----------

    /** How many days after closing a ticket can open again on the same matter (Settings). */
    fun reopenDays(c: Context) = prefs(c).getInt("reopenDays", 7)
    fun setReopenDays(c: Context, d: Int) = prefs(c).edit().putInt("reopenDays", d.coerceIn(0, 365)).apply()

    private fun ms(iso: String): Long = try {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US); f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        f.parse(iso.take(19))!!.time
    } catch (e: Exception) { 0L }

    /** Marks an exchange as being opened, so it is not shown, judged or opened twice. */
    private fun claim(c: Context, sender: String, closed: String, keep: Boolean): Boolean = synchronized(lock) {
        val all = load(c); val p = all.optJSONObject(sender) ?: return@synchronized false
        if (p.optString("state") == "opening") return@synchronized false
        p.put("state", "opening").put("since", System.currentTimeMillis()).put("keep", keep)
        if (closed.isNotEmpty()) p.put("closed", closed)
        all.put(sender, p); store(c, all); true
    }

    /**
     * Within the reopen window, the same matter opens the closed ticket again. A different matter,
     * one the AI can't tell, or any message after the window opens a new ticket that shows
     * "הייתה לו פנייה קודמת בנושא ..." with a link to the old one. The old one stays closed.
     * The messages go to the queue here; the caller sends it.
     */
    private fun openNow(c: Context, sender: String, p: JSONObject) {
        val m = p.getJSONArray("msgs"); val n = m.length(); val keep = p.optBoolean("keep")
        val closed = p.optString("closed")
        val old = if (closed.isEmpty()) null else Fs.ticket(c, closed)
        var id = ""; var prev = ""; var about = ""
        if (closed.isNotEmpty() && (old == null || old.status == "closed")) {
            val inWindow = old != null && System.currentTimeMillis() - ms(old.updated) <= reopenDays(c) * DAY
            val place = old?.let { it.div + (if (it.dep.isNotEmpty()) " · " + it.dep else "") } ?: ""
            val same = inWindow && Ai.sameTopic(c, old!!.summary, place, texts(p).map { Journal.hide(it, sender) }) == "same"
            if (!same) {
                id = Fs.sha(sender + "|" + p.optLong("since")); prev = closed
                about = old?.summary?.takeIf { it.isNotBlank() && it != "-" } ?: place.ifBlank { old?.lastText?.take(60) ?: "" }
            }
        }
        Fs.enqueue(c, (0 until n).map { i -> val x = m.getJSONObject(i)
            Fs.item(sender, x.getString("t"), x.optString("pkg", p.optString("pkg")), x.getLong("at"), id, prev, about, keep) })
        synchronized(lock) {
            val all = load(c); val now = all.optJSONObject(sender)
            if (now != null) {
                // what he wrote while this was opened waits for its own turn, and then joins the open ticket
                val a = now.getJSONArray("msgs"); val rest = JSONArray(); for (i in n until a.length()) rest.put(a.get(i))
                if (rest.length() == 0) all.remove(sender)
                else all.put(sender, JSONObject().put("sender", sender).put("pkg", now.optString("pkg")).put("msgs", rest).put("state", "wait")
                    .put("last", System.currentTimeMillis()).put("hint", now.optString("hint")).put("group", now.optBoolean("group")))
                store(c, all)
            }
        }
    }

    // ---------- the "לא ברור" list ----------

    /** What waits for the user's ✓ or ✗: the unclear ones first, then the rejected ones, the newest first. */
    fun unclear(c: Context): List<Pending> {
        val now = System.currentTimeMillis()
        val all = load(c)
        return all.keys().asSequence().mapNotNull { k ->
            val p = all.getJSONObject(k); val st = p.optString("state")
            if ((st != "unclear" && st != "rejected") || now > p.optLong("expire")) return@mapNotNull null
            val m = p.getJSONArray("msgs")
            Pending(k, p.optString("pkg"), (0 until m.length()).map { val x = m.getJSONObject(it); Triple(x.getString("t"), x.getLong("at"), x.optString("pkg")) },
                p.optLong("last"), st, p.optLong("expire"), p.optString("why"))
        }.sortedWith(compareBy<Pending> { it.state != "unclear" }.thenByDescending { it.last }).toList()
    }

    /** The AI learns only from words it really judged, not from a voice message without words or from a time it was busy. */
    private fun teach(c: Context, p: JSONObject, sender: String, answer: String) {
        if (p.optString("kind") in setOf("voice", "busy", "picture", "nokey", "id")) return
        val t = texts(p).filter { !Words.isNoise(it) && !Words.voiceNoWords(it) }
        if (t.isNotEmpty()) Ai.learn(c, "request", t.joinToString(" "), sender, answer)
    }

    /** ✓: open a ticket. Off the main thread. */
    fun accept(c: Context, sender: String) {
        val p = synchronized(lock) { load(c).optJSONObject(sender) } ?: return
        val idx = Fs.indexOrNull(c)
        val mine = idx?.get(WaListener.clean(sender))
        if (!claim(c, sender, if (mine?.status == "closed") mine.id else "", true)) return
        teach(c, p, sender, "request")
        openNow(c, sender, synchronized(lock) { load(c).optJSONObject(sender) } ?: return)
        WaLog.note(c, sender, "אישרת, נפתחה פנייה")
        Fs.flush(c)
    }

    /** ✗: not a request. Off the main thread. */
    fun dismiss(c: Context, sender: String) {
        val p = synchronized(lock) {
            val all = load(c); val x = all.optJSONObject(sender) ?: return
            if (x.optString("state") !in setOf("unclear", "rejected")) return
            all.remove(sender); store(c, all); x
        }
        teach(c, p, sender, "noise")
        if (Fs.kindOf(p.optString("pkg")) == "wa") WaLog.note(c, sender, "סימנת שזו לא פנייה")
    }

    fun waitingCount(c: Context): Int {
        val all = load(c)
        return all.keys().asSequence().count { all.getJSONObject(it).let { p -> p.optString("state") == "wait" && !p.optBoolean("screen") } }
    }

    // ---------- the judgment itself ----------

    /** Before anything goes to the AI: ID numbers, phone numbers, e-mails and addresses are hidden. */
    fun mask(s: String): String = Words.mask(s)
    /** A greeting, a thanks, a reaction, or a picture with nothing else. */
    fun isNoise(t: String): Boolean = Words.isNoise(t)
}

/** Wakes up when a quiet time is over. */
class FilterAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val r = goAsync()
        Thread { try { Filter.process(c.applicationContext) } catch (_: Exception) {} finally { r.finish() } }.start()
    }
}
