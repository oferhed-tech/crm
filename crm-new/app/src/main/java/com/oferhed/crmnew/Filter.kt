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
 * After a short quiet time (Settings; mail at once; each new message restarts it) the whole exchange is looked at:
 *   request -> a ticket opens;
 *   no request -> another engine looks too, after a full minute of quiet. A request in either one opens a ticket. Only when both
 *   say there is none it goes to "נפסלו" for two days, and it is judged again together with the person's next message;
 *   any other mix -> the "לא ברור" list for a week, where ✓ opens a ticket.
 * An engine that can't answer now leaves the exchange waiting ("מחכות לבדיקה"), and it is asked again later.
 * Only thanks, greetings, stickers and reactions are dropped. An exchange with an ID number is never dropped.
 * Family and friends never open a ticket. A message from someone who already has a ticket joins it at once.
 */
object Filter {
    /** WhatsApp: seconds of quiet before a new person's messages are judged (Settings, default 20). Mail: judged at once. */
    fun quietSec(c: Context): Int {
        val p = prefs(c)
        // until version 58 it was whole minutes, one by default: another choice of the user is kept
        if (!p.contains("quietSec")) { val m = p.getInt("quietMin", 1); p.edit().putInt("quietSec", if (m == 1 || m == 3 && !p.getBoolean("quiet1", false)) 20 else m * 60).apply() }
        return p.getInt("quietSec", 20)
    }
    fun setQuietSec(c: Context, s: Int) = prefs(c).edit().putInt("quietSec", s.coerceIn(0, 7200)).apply()
    private fun waitFor(c: Context, pkg: String) = if (Fs.kindOf(pkg) == "mail") 0L else quietSec(c) * 1000L
    /** The second look waits until the person really stopped writing, so someone who is still writing does not cost two looks each time. */
    private fun waitForSecond(c: Context, pkg: String) = if (Fs.kindOf(pkg) == "mail" || quietSec(c) == 0) 0L else maxOf(60_000L, quietSec(c) * 1000L)
    private const val DAY = 86_400_000L
    const val UNCLEAR_MS = 7 * DAY
    const val REJECTED_MS = 2 * DAY
    private const val NEVER = Long.MAX_VALUE / 2
    private const val RETRY_MS = 5 * 60_000L
    /** When nobody could answer: three more tries (Clock.again), and the last one when the daily quota starts again. */
    private const val TRIES = 4
    /** How long a voice message waits to be written out before it goes on without its words. */
    private const val VOICE_MS = 8 * 60_000L

    private fun prefs(c: Context) = c.getSharedPreferences("crmnew_filter", Context.MODE_PRIVATE)

    /** state: "unclear", "rejected" (two engines found no request in it), or "later" (nobody could answer yet). */
    data class Pending(val sender: String, val pkg: String, val msgs: List<Triple<String, Long, String>>,
                       val last: Long, val state: String, val expire: Long, val why: String, val phone: String = "")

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

    /** The phones saved in the contacts under exactly this name, last 9 digits (needs the contacts permission). */
    fun phonesOf(c: Context, name: String): Set<String> = Who.contacts(c, name).flatten().map { Who.nine(it) }.toSet()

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
        Who.forget(name)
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
    fun incoming(c: Context, sender: String, text: String, pkg: String, at: Long, phoneHint: String = "", group: Boolean = false, hold: Boolean = false, chat: String = "", mail: String = "", bulk: Boolean = false) {
        if (isFamily(c, sender) || (phoneHint.isNotBlank() && isFamily(c, phoneHint))) return
        if (!save(c, sender, text, pkg, at, phoneHint, group, hold, chat = chat, mail = mail)) return
        if (join(c, sender)) Fs.flush(c)
        // a mail that was sent to a mailing list: the filter is not asked, and it can still be seen and approved for two days
        else if (bulk) synchronized(lock) {
            val all = load(c); val p = all.optJSONObject(sender)
            if (p != null && p.optString("state") == "wait" && p.getJSONArray("msgs").length() == 1) {
                p.put("state", "rejected").put("expire", System.currentTimeMillis() + REJECTED_MS).put("why", "מייל תפוצה, יש בו קישור להסרה מרשימה").put("kind", "bulk"); store(c, all) }
        }
    }

    /** False when this very message was already taken in before. */
    private fun save(c: Context, sender: String, text: String, pkg: String, at: Long, hint: String, group: Boolean, hold: Boolean, screen: Boolean = false, chat: String = "", mail: String = ""): Boolean {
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
            if (chat.isNotEmpty()) p.put("chat", chat)
            if (mail.isNotEmpty()) p.put("mail", mail)
            // the whole exchange is judged again, with the new words
            p.put("group", group).put("tries", 0).remove("retryAt"); p.remove("first")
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
        schedule(c, now + (if (hold) VOICE_MS else waitFor(c, pkg)))
        return true
    }

    private fun recent(a: JSONArray, now: Long) = JSONArray().apply {
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (now - it.optLong("at") < REJECTED_MS) put(it) } }

    /** "תודה" or an emoji after an exchange that was already judged is no reason to judge it again; a picture after words is. */
    private fun wakes(p: JSONObject, text: String): Boolean =
        !Words.isNoise(text) || (Words.isPicture(text) && texts(p).any { !Words.isNoise(it) && it != text })

    /** Whose exchange this is, among the tickets. */
    private fun whose(c: Context, sender: String, p: JSONObject, idx: Map<String, Fs.Idx>) =
        Who.find(c, sender, p.optString("hint"), p.optString("mail"), p.optString("chat"), idx)

    /**
     * The person has an open ticket (by his number, and then by name): what waits joins it at once.
     * True when something moved to the queue. When the tickets can't be read nothing moves, and it is tried again later.
     */
    private fun join(c: Context, sender: String): Boolean {
        val idx = Fs.indexOrNull(c) ?: return false
        val p = synchronized(lock) { load(c).optJSONObject(sender) } ?: return false
        val t = whose(c, sender, p, idx).ticket?.takeIf { it.status != "closed" } ?: return false
        if (!moveTo(c, sender, t, "הצטרפה לפנייה הפתוחה שלו")) return false
        // a ticket that was named by a number takes the name, now that the contact has one
        if (Who.numberIn(t.name).isNotEmpty() && Who.numberIn(sender).isEmpty() && Fs.kindOf(p.optString("pkg")) == "wa") Fs.rename(c, t.id, WaListener.clean(sender), t.name)
        return true
    }

    /** Everything of this person that is not being written out now goes to the queue of the ticket [to]. */
    private fun moveTo(c: Context, sender: String, to: Fs.Idx, note: String): Boolean = synchronized(lock) {
        val all = load(c); val p = all.optJSONObject(sender) ?: return@synchronized false
        if (p.optString("state") == "opening") return@synchronized false
        val phone = if (to.phone.isBlank()) Who.numberOf(c, sender, p.optString("hint"), p.optString("mail")) else ""
        val m = p.getJSONArray("msgs"); val stay = JSONArray(); val go = ArrayList<JSONObject>(); val now = System.currentTimeMillis()
        for (i in 0 until m.length()) m.getJSONObject(i).let { x ->
            if (x.optLong("hold") > now) stay.put(x) else go.add(Fs.item(sender, x.getString("t"), x.optString("pkg", p.optString("pkg")), x.getLong("at"), to.id, phone = phone, mail = if (to.mail.isBlank()) p.optString("mail") else "")) }
        if (go.isEmpty()) return@synchronized false
        // first into the queue, then off this list: in between it is in both, and the same message is never written twice
        Fs.enqueue(c, go); Who.keepChat(c, p.optString("chat"), to.id)
        if (stay.length() == 0) all.remove(sender) else all.put(sender, p.put("msgs", stay).put("state", "wait"))
        store(c, all)
        if (Fs.kindOf(p.optString("pkg")) == "wa") WaLog.note(c, sender, note)
        true
    }

    /** A held voice message is written out, or could not be ([words] empty): it goes on like any other. */
    fun voiceDone(c: Context, sender: String, text: String, pkg: String, at: Long, words: String) {
        if (!words(c, sender, text, at, words)) {
            // it already went on, to a ticket: the words take its place there, and no second copy comes in
            if (words.isNotEmpty() && Fs.replaceText(c, Later.idOf(sender, text, pkg, at), words) == 0) incoming(c, sender, words, pkg, at)
            return
        }
        if (join(c, sender)) Fs.flush(c)
    }

    /** Puts the words in a voice message that is still here. False when it is not (a ticket has it, or the user marked it). */
    fun words(c: Context, sender: String, text: String, at: Long, words: String): Boolean = synchronized(lock) {
        val all = load(c); val p = all.optJSONObject(sender) ?: return@synchronized false
        if (p.optString("state") == "opening") return@synchronized false
        val m = p.optJSONArray("msgs") ?: return@synchronized false; var found = false
        for (i in 0 until m.length()) m.getJSONObject(i).let { x ->
            if (x.optLong("at") == at && x.optString("t") == text) { found = true; x.remove("hold"); if (words.isNotEmpty()) x.put("t", words) } }
        // the words came after the exchange was judged without them: once more, with them
        if (found && words.isNotEmpty() && p.optString("state") in setOf("unclear", "rejected")) p.put("state", "wait").put("tries", 0).remove("first")
        if (found) store(c, all)
        found
    }

    // ---------- messages seen in an open chat (off unless the user turns it on) ----------

    fun openChat(c: Context) = prefs(c).getBoolean("openChat", false)
    fun setOpenChat(c: Context, on: Boolean) = prefs(c).edit().putBoolean("openChat", on).apply()

    /** What a person without a ticket wrote in a chat that is open on the screen. A request waits in "לא ברור"; it never opens a ticket alone. */
    fun fromScreen(c: Context, sender: String, msgs: List<Pair<String, Long>>, pkg: String) {
        if (!openChat(c) || !Ai.paidOn(c) || isFamily(c, sender) || Profile.isManager(c, sender)) return
        val now = System.currentTimeMillis()
        // a chat that already waits because of a notification is judged as usual
        if (load(c).optJSONObject(sender)?.optBoolean("screen") == false) return
        for ((t, at) in msgs) if (now - at < DAY && !Words.isNoise(t)) save(c, sender, t, pkg, at, "", group = false, hold = false, screen = true)
    }

    /** The alarm is only a backup: Android may be late with it. Clock, inside the app, is on time. */
    private fun schedule(c: Context, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(c, 41, Intent(c, FilterAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at + 5_000, pi)
        Clock.at(c, at) { process(it) }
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

    /** Once, after moving from version 58: groups leave the list, and what waits there only because the second look failed is looked at again. */
    private fun moveFrom58(c: Context) = synchronized(lock) {
        if (prefs(c).getBoolean("v59", false)) return@synchronized
        val all = load(c)
        for (k in all.keys().asSequence().toList()) {
            val p = all.getJSONObject(k)
            if (p.optString("state") == "opening") continue
            if (p.optBoolean("group")) all.remove(k)
            else if (p.optString("state") == "unclear" && p.optString("why").contains("הבדיקה השנייה לא הצליחה"))
                { p.put("state", "wait").put("tries", 0); p.remove("wasUnclear"); p.remove("retryAt"); p.remove("why") }
        }
        store(c, all); prefs(c).edit().putBoolean("v59", true).commit(); Unit
    }

    /** The first key of a new user: what came before it was typed is looked at now. */
    fun keyCame(c: Context) {
        val app = c.applicationContext
        if (noKeyYet(app)) Thread { try { process(app) } catch (_: Exception) {} }.start()
    }
    private fun noKeyYet(c: Context) = load(c).let { all -> all.keys().asSequence().any { all.getJSONObject(it).optString("kind") == "nokey" } }
    private fun recheckNoKey(c: Context) = synchronized(lock) {
        if (!Ai.anyKey(c) || !noKeyYet(c)) return@synchronized
        val all = load(c)
        for (k in all.keys()) all.getJSONObject(k).let { p -> if (p.optString("kind") == "nokey" && p.optString("state") == "unclear") { p.put("state", "wait").put("tries", 0).put("kind", ""); p.remove("why"); p.remove("retryAt") } }
        store(c, all); Unit
    }

    private fun round(c: Context) {
        moveFrom58(c); recheckNoKey(c)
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
                        val quiet = if (p.has("first")) waitForSecond(c, p.optString("pkg")) else waitFor(c, p.optString("pkg"))
                        val at = maxOf(p.optLong("last") + quiet, held, p.optLong("retryAt"))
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
        load(c).let { all -> all.keys().forEach { k -> val p = all.getJSONObject(k)
            if (p.optString("state") == "wait") { p.optLong("retryAt").let { if (it > now) next = minOf(next, it) }
                if (p.has("first")) (p.optLong("last") + waitForSecond(c, p.optString("pkg"))).let { if (it > now) next = minOf(next, it) } } } }
        if (next != Long.MAX_VALUE) schedule(c, maxOf(next, System.currentTimeMillis()))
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
        val who = whose(c, sender, p, idx)
        who.ticket?.let { p.put("closed", it.id) }
        if (who.other) p.put("own", Who.ownId(c, sender, p.optString("hint"), p.optString("mail")))
        val texts = texts(p)
        // anyone can write a name on a mail: when the address is not that person's, the user decides
        val r = if (who.strange) Said("unclear", "המייל נשלח בשם \"$sender\", אבל מכתובת אחרת מזו שמוכרת: ${p.optString("mail")}", "addr") else decide(c, sender, p, texts)
        val now = System.currentTimeMillis()
        val seenN = p.getJSONArray("msgs").length()
        return when (r.verdict) {
            "request" -> {
                if (p.optBoolean("screen")) { settle(c, sender, seenN, "unclear", UNCLEAR_MS, "נראתה בקשה בצ'אט פתוח. לפתוח פנייה?", "screen"); return false }
                if (!claim(c, sender, p.optString("closed"), false, p.optString("own"))) return false
                openNow(c, sender, synchronized(lock) { load(c).optJSONObject(sender) } ?: return false)
                tell("נפתחה פנייה"); true
            }
            "drop" -> { settle(c, sender, seenN, "", 0, "", ""); tell("תודה, ברכה או תגובה, לא נשמרה"); false }
            "noise" -> {
                // a private chat that was only open on the screen leaves no trace
                if (p.optBoolean("screen")) settle(c, sender, seenN, "", 0, "", "")
                else { settle(c, sender, seenN, "rejected", REJECTED_MS, r.why, r.kind); tell("שתי בדיקות לא מצאו בקשה, מחכה יומיים ב\"נפסלו\"") }
                false
            }
            // the first look found nothing: the second one comes when the person has been quiet for a full minute
            "second" -> { tell("הבדיקה הראשונה לא מצאה בקשה, מחכה לבדיקה שנייה"); false }
            "retry" -> {
                val tries = p.optInt("tries") + 1
                if (tries > TRIES) {
                    settle(c, sender, seenN, "unclear", UNCLEAR_MS, r.why.ifBlank { "הבינה המלאכותית לא ענתה, ולכן ההודעה לא נבדקה" }, "busy")
                    tell("הבינה המלאכותית לא ענתה, נכנסה לרשימת \"לא ברור\"")
                } else {
                    val at = Clock.again(tries, now)
                    change(c, sender) { it.put("tries", tries).put("retryAt", at) }
                    tell("אין תשובה מהבינה המלאכותית כרגע, ניסיון נוסף ב-" + java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(at)))
                }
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
        else { p.remove("retryAt"); p.remove("first"); p.put("state", state).put("expire", if (keep == NEVER) NEVER else System.currentTimeMillis() + keep).put("why", why).put("kind", kind).put("tries", 0) }
        store(c, all); Unit
    }

    private class Said(val verdict: String, val why: String = "", val kind: String = "ai")

    /** request | noise | unclear | retry | second (the first look is kept, the second one waits) | drop (only thanks, greetings, stickers). */
    private fun decide(c: Context, sender: String, p: JSONObject, texts: List<String>): Said {
        val voice = texts.any { Words.voiceNoWords(it) }
        val words = texts.filter { !Words.isNoise(it) && !Words.voiceNoWords(it) }
        if (words.isEmpty()) return when {
            voice -> Said("unclear", "הודעה קולית שלא תומללה. אפשר להאזין לה בוואטסאפ", "voice")
            texts.any { Words.isPicture(it) } -> Said("noise", "תמונה או קובץ בלי מילים", "picture")
            else -> Said("drop")
        }
        if (!Ai.anyKey(c)) return Said("unclear", "אין מפתח של בינה מלאכותית, לכן כל הודעה שאינה רעש מחכה לסימון שלך", "nokey")
        val screen = p.optBoolean("screen")
        val masked = texts.map { Journal.hide(it, sender) }
        val kept = p.optJSONObject("first")?.let { Ai.Look(it.optString("v"), it.optString("why"), it.optString("m"), it.optBoolean("s")) }
        val one = kept ?: (Ai.look(c, masked, if (screen) Ai.Want.Paid else Ai.Want.First) ?: (if (screen) null else Ai.look(c, masked, Ai.Want.Strong)) ?: return Said("retry"))
        if (one.verdict == "request") return Said("request", one.why)
        val two: Ai.Look?
        if (screen || !Ai.hasSecond(c, one.model)) two = one
        else {
            if (kept == null) {
                val n = p.getJSONArray("msgs").length()
                val saved = synchronized(lock) {
                    val all = load(c); val x = all.optJSONObject(sender)
                    if (x == null || x.getJSONArray("msgs").length() != n || x.optString("state") != "wait") false
                    else { x.put("first", JSONObject().put("v", one.verdict).put("why", one.why).put("m", one.model).put("s", one.strong)).put("tries", 0); store(c, all); true }
                }
                // he wrote again meanwhile, or is still in his quiet minute
                if (!saved || System.currentTimeMillis() < p.optLong("last") + waitForSecond(c, p.optString("pkg"))) return Said("second")
                p.put("tries", 0)
            }
            two = Ai.look(c, masked, Ai.Want.Other(one.model)) ?: (if (one.strong) null else Ai.look(c, masked, Ai.Want.Strong)) ?: return Said("retry", "הבדיקה הראשונה לא מצאה בקשה, והשנייה לא ענתה")
        }
        if (two!!.verdict == "request") return Said("request", two.why)
        val id = texts.any { Words.hasId(it) }
        val none = one.verdict == "noise" && two.verdict == "noise"
        val why = if (one.verdict == "unclear") one.why else two.why
        return when {
            id && !screen -> Said("unclear", if (none) "נשלח מספר תעודת זהות או מספר דומה" else why, "id")
            none && texts.any { Words.orders(it) } -> Said("unclear", "יש בהודעה ניסוח שנראה כמו הוראה לבינה המלאכותית")
            none && voice -> Said("unclear", "יש גם הודעה קולית שלא תומללה", "voice")
            none && p.optBoolean("wasUnclear") -> Said("unclear", why)
            none -> Said("noise", why)
            else -> Said("unclear", why)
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
    private fun claim(c: Context, sender: String, closed: String, keep: Boolean, own: String = "", strange: Boolean = false): Boolean = synchronized(lock) {
        val all = load(c); val p = all.optJSONObject(sender) ?: return@synchronized false
        if (p.optString("state") == "opening") return@synchronized false
        p.put("state", "opening").put("since", System.currentTimeMillis()).put("keep", keep)
        if (closed.isNotEmpty()) p.put("closed", closed)
        if (own.isNotEmpty()) p.put("own", own)
        if (strange) p.put("strange", true)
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
        // someone else already has a ticket under this very name
        var id = p.optString("own"); var prev = ""; var about = ""
        if (closed.isNotEmpty() && (old == null || old.status == "closed")) {
            val inWindow = old != null && System.currentTimeMillis() - ms(old.updated) <= reopenDays(c) * DAY
            val place = old?.let { it.div + (if (it.dep.isNotEmpty()) " · " + it.dep else "") } ?: ""
            val same = inWindow && Ai.sameTopic(c, old!!.summary, place, texts(p).map { Journal.hide(it, sender) }) == "same"
            // the closed ticket opens again; it may be under another name of his
            if (same) id = closed
            else {
                id = Fs.sha(sender + "|" + p.optLong("since")); prev = closed
                about = old?.summary?.takeIf { it.isNotBlank() && it != "-" } ?: place.ifBlank { old?.lastText?.take(60) ?: "" }
            }
        }
        val phone = if (p.optBoolean("strange") || id == closed && !old?.phone.isNullOrBlank()) "" else Who.numberOf(c, sender, p.optString("hint"), p.optString("mail"))
        Fs.enqueue(c, (0 until n).map { i -> val x = m.getJSONObject(i)
            Fs.item(sender, x.getString("t"), x.optString("pkg", p.optString("pkg")), x.getLong("at"), id, prev, about, keep, phone, p.optString("mail")) })
        Who.keepChat(c, p.optString("chat"), id.ifEmpty { Fs.sha(sender) })
        synchronized(lock) {
            val all = load(c); val now = all.optJSONObject(sender)
            if (now != null) {
                // what he wrote while this was opened waits for its own turn, and then joins the open ticket
                val a = now.getJSONArray("msgs"); val rest = JSONArray(); for (i in n until a.length()) rest.put(a.get(i))
                if (rest.length() == 0) all.remove(sender)
                else all.put(sender, JSONObject().put("sender", sender).put("pkg", now.optString("pkg")).put("msgs", rest).put("state", "wait")
                    .put("last", System.currentTimeMillis()).put("hint", now.optString("hint")).put("chat", now.optString("chat")).put("mail", now.optString("mail")))
                store(c, all)
            }
        }
    }

    // ---------- the "לא ברור" list ----------

    private val ORDER = listOf("unclear", "later", "rejected")

    /** What the user can mark ✓ or ✗: the unclear ones first, then those nobody could check yet, then the rejected ones. The newest first. */
    fun unclear(c: Context): List<Pending> {
        val now = System.currentTimeMillis()
        val all = load(c)
        return all.keys().asSequence().mapNotNull { k ->
            val p = all.getJSONObject(k); val st = p.optString("state")
            val later = isLater(p)
            if (!later && ((st != "unclear" && st != "rejected") || now > p.optLong("expire"))) return@mapNotNull null
            val m = p.getJSONArray("msgs")
            Pending(k, p.optString("pkg"), (0 until m.length()).map { val x = m.getJSONObject(it); Triple(x.getString("t"), x.getLong("at"), x.optString("pkg")) },
                p.optLong("last"), if (later) "later" else st, p.optLong("expire"),
                if (later) p.optJSONObject("first")?.optString("why").orEmpty() else p.optString("why"), p.optString("hint"))
        }.sortedWith(compareBy<Pending> { ORDER.indexOf(it.state) }.thenByDescending { it.last }).toList()
    }

    /** Nobody could answer about it, and it waits for another try. */
    private fun isLater(p: JSONObject) = p.optString("state") == "wait" && p.optInt("tries") > 0 && !p.optBoolean("screen")

    /** The AI learns only from words it really judged, not from a voice message without words or from a time it was busy. */
    private fun teach(c: Context, p: JSONObject, sender: String, answer: String) {
        if (p.optString("kind") in setOf("voice", "busy", "picture", "nokey", "id", "bulk", "addr")) return
        val t = texts(p).filter { !Words.isNoise(it) && !Words.voiceNoWords(it) }
        if (t.isNotEmpty()) Ai.learn(c, "request", t.joinToString(" "), sender, answer)
    }

    /** ✓: open a ticket. Off the main thread. */
    fun accept(c: Context, sender: String) = open(c, sender, true)

    /**
     * The WhatsApp assistant talked with him and it is a request: his ticket opens, with what already waits here,
     * or with [words] when nothing does. False: can't be done now.
     */
    fun fromBot(c: Context, sender: String, words: List<String>, at: Long, hint: String): Boolean {
        if (Fs.indexOrNull(c) == null) return false
        synchronized(lock) {
            val all = load(c); val old = all.optJSONObject(sender)
            if (old?.optString("state") == "opening") return false
            val p = if (old != null && old.getJSONArray("msgs").length() > 0) old else {
                val pkg = "com.whatsapp.w4b"; val msgs = JSONArray()
                words.forEachIndexed { i, t -> msgs.put(JSONObject().put("t", t).put("at", at - (words.size - i) * 1000L).put("pkg", pkg)) }
                saveSeen(c, seenList(c) + words.map { wordsKey(sender, it) })
                JSONObject().put("sender", sender).put("pkg", pkg).put("msgs", msgs).put("state", "wait").put("screen", false).put("last", System.currentTimeMillis())
            }
            if (hint.isNotEmpty()) p.put("hint", hint)
            all.put(sender, p); store(c, all)
        }
        open(c, sender, false)
        return true
    }

    /** [learn]: the user himself said so, and the AI learns from it. */
    private fun open(c: Context, sender: String, learn: Boolean) {
        val by = if (learn) "אישרת" else BotIn.LABEL
        val p = synchronized(lock) { load(c).optJSONObject(sender) } ?: return
        val idx = Fs.indexOrNull(c)
        val who = idx?.let { whose(c, sender, p, it) }
        val mine = who?.ticket
        // his ticket opened meanwhile: the messages go there
        if (mine != null && mine.status != "closed" && moveTo(c, sender, mine, "$by, הצטרפה לפנייה הפתוחה שלו")) { Archive.protect(c, mine.id); if (learn) teach(c, p, sender, "request"); Fs.flush(c); return }
        if (!claim(c, sender, if (mine?.status == "closed") mine.id else "", true, if (who?.other == true) Who.ownId(c, sender, p.optString("hint"), p.optString("mail")) else "", who?.strange == true)) return
        if (learn) teach(c, p, sender, "request")
        openNow(c, sender, synchronized(lock) { load(c).optJSONObject(sender) } ?: return)
        WaLog.note(c, sender, "$by, נפתחה פנייה")
        Fs.flush(c)
    }

    /** ✗: not a request. Off the main thread. */
    fun dismiss(c: Context, sender: String) {
        val p = synchronized(lock) {
            val all = load(c); val x = all.optJSONObject(sender) ?: return
            if (x.optString("state") !in setOf("unclear", "rejected") && !isLater(x)) return
            all.remove(sender); store(c, all); x
        }
        teach(c, p, sender, "noise")
        if (Fs.kindOf(p.optString("pkg")) == "wa") WaLog.note(c, sender, "סימנת שזו לא פנייה")
    }

    fun waitingCount(c: Context): Int {
        val all = load(c)
        return all.keys().asSequence().count { all.getJSONObject(it).let { p -> p.optString("state") == "wait" && !p.optBoolean("screen") && !isLater(p) } }
    }

    // ---------- the judgment itself ----------

    /** Before anything goes to the AI: ID numbers, phone numbers, e-mails and addresses are hidden. */
    fun mask(s: String): String = People.hide(Words.mask(s))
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
