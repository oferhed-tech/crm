package com.oferhed.crmnew

import android.content.Context

/**
 * In the background, one ticket at a time: Gemini picks the division and department, writes a
 * one-line summary, marks what is urgent and notices a resident who says it was handled.
 * A department the user picked by hand is never changed.
 */
object Enricher {
    @Volatile private var last = 0L
    @Volatile private var busy = false
    private val failed = HashMap<String, Long>()

    /** The conversation as the AI sees it: masked, and with "[התושב]" in place of the name the resident is saved under. */
    fun texts(c: Context, msgs: List<Fs.Line>, name: String): List<String> = msgs
        .filter { it.source != "הערה" && it.source != "שיחה" && it.source != Fs.LOG }
        .map { role(c, it) + ": " + Journal.hide(CallRecs.brief(it.text), name) }

    /** Who wrote it, for the AI. In a mail conversation someone from a department, or another person, can answer too. */
    fun role(c: Context, m: Fs.Line) = when { Profile.isMe(c, m.sender) -> "אני"; m.kind == "dept" -> "איש מחלקה"; m.kind == "other" -> "אדם אחר"; m.kind == BotIn.KIND -> "עוזר אוטומטי של המשרד"; else -> "תושב" }
    /** Written by the user, or by his WhatsApp assistant: not the resident's words. */
    fun ours(c: Context, m: Fs.Line) = Profile.isMe(c, m.sender) || m.kind == BotIn.KIND

    const val WROTE = 1; const val SKIPPED = 0; const val FAILED = -1

    /** Call often; it does at most one ticket every 12 seconds, only with a Gemini key. */
    fun step(c: Context, tickets: List<Fs.Ticket>) {
        if (busy || !Ai.anyKey(c) || System.currentTimeMillis() - last < 12_000) return
        val now = System.currentTimeMillis()
        // what has just come in is summed up by the journal, a minute after the last message; here is what is left
        // also tickets from before version 17, which never counted their messages (count = sumCount = 0)
        val checked = p(c).getStringSet("reqChecked", emptySet()) ?: emptySet()
        // also, once, every open ticket from before the "שיחה חברית" check
        val waiting = tickets.filter { it.status != "closed" && !it.archived && (it.count != it.sumCount || it.summary.isBlank() || (it.status == "new" && it.id !in checked)) &&
            now - (failed[it.id] ?: 0) > 600_000 && !Journal.waiting(c, it.id) && Later.WAITS !in it.lastText }
        // what looks urgent goes first
        val t = waiting.firstOrNull { it.urgent || URGENT.containsMatchIn(it.lastText) } ?: waiting.firstOrNull() ?: return
        last = now
        if (one(c, t) == FAILED) failed[t.id] = now
    }

    /** One ticket. [WROTE]: the summary, and "מצב עכשיו" with it. [SKIPPED]: nothing new that needs the AI. */
    fun one(c: Context, t: Fs.Ticket): Int {
        synchronized(this) { if (busy) return FAILED; busy = true }
        try {
            val checked = p(c).getStringSet("reqChecked", emptySet()) ?: emptySet()
            val all = Fs.ticketAll(c, t.id) ?: return FAILED
            val msgs = all.filter { it.source != Fs.LOG }
            // only thanks, stickers, the user's own notes or replies since the last time: nothing to ask the AI
            val fresh = (t.count - t.sumCount).toInt()
            if (t.sumCount > 0 && fresh in 1..msgs.size && t.summary.isNotBlank() && !(t.status == "new" && t.id !in checked) &&
                msgs.takeLast(fresh).all { it.source == "הערה" || it.source == "שיחה" || ours(c, it) || Filter.isNoise(it.text) }) {
                Fs.updateTicket(c, t.id, mapOf("sumCount" to t.count)); return SKIPPED
            }
            val e = Ai.enrich(c, texts(c, msgs, t.name), Journal.forAi(Journal.entries(all), t.name)) ?: return FAILED
            val v = HashMap<String, Any>()
            // the user's last answer already said that it is over: without new words of the resident that stays
            val his = msgs.lastOrNull { it.source != "הערה" && it.source != "שיחה" }?.let { !ours(c, it) } ?: true
            v["summary"] = e.summary.ifBlank { "-" }; v["urgent"] = e.urgent; v["sumCount"] = t.count; v["solved"] = e.solved || (t.solved && !his)
            if (!t.manual && (t.status != "dept" || t.div.isEmpty()) && e.div.isNotBlank()) { v["div"] = e.div; v["dep"] = e.dep }
            // a voice message nobody wrote out may hold a request: such a ticket is never archived without the user
            if (msgs.any { Words.voiceNoWords(it.text) || Words.orders(it.text) }) Archive.protect(c, t.id)
            Fs.updateTicket(c, t.id, v, mark = false)
            if (e.now.isNotBlank() && Fs.setNow(c, t.id, Journal.back(e.now, t.name))) Journal.nowDone(c, t.id)
            p(c).edit().putStringSet("reqChecked", (checked + t.id).toList().takeLast(3000).toSet()).apply()
            // a friendly chat with no request for the office: to the archive by itself (nothing deleted);
            // a real request from the same person later opens a normal ticket
            val friendly = !e.request || FRIENDLY.containsMatchIn(e.summary)
            if (friendly && t.status == "new" && !e.urgent && t.id !in Archive.restored(c)) {
                Fs.updateTicket(c, t.id, mapOf("closeReason" to "שיחה חברית"))
                Archive.queue(c, t, "שיחה חברית, בלי בקשה")
            }
            return WROTE
        } catch (_: Exception) { return FAILED
        } finally { busy = false }
    }

    private val URGENT = Regex("דחוף|בדחיפות|סכנה|מסוכן|מיידי|הצפה|קצר חשמלי")
    private val FRIENDLY = Regex("שיחה חברית|שיחה אישית|ללא בקשה|בלי בקשה|אין בקשה|ללא טקסט|בלי טקסט|רק תמונ|תמונות בלבד|תמונה בלבד|סטיקר|ללא תוכן|בלי תוכן")

    /** New tickets whose summary already says it is a friendly chat with no request: to the archive. */
    fun sweepFriendly(c: Context, tickets: List<Fs.Ticket>): Int {
        var n = 0
        for (t in tickets) {
            if (t.archived || t.status != "new" || t.urgent || !FRIENDLY.containsMatchIn(t.summary) || Words.voiceNoWords(t.lastText) || t.id in Archive.restored(c)) continue
            Fs.updateTicket(c, t.id, mapOf("closeReason" to "שיחה חברית"))
            if (Archive.queue(c, t, "שיחה חברית, בלי בקשה")) n++
        }
        return n
    }

    // ---------- once: tickets that opened before the smart filter ----------

    private fun p(c: Context) = c.getSharedPreferences("crmnew_filter", Context.MODE_PRIVATE)

    /**
     * Once per install: a new ticket whose resident wrote only pictures, greetings or thanks
     * (opened before the filter existed) moves to "סגורות" with a note. Nothing is deleted,
     * and it can be opened again from the ticket.
     */
    fun sweepOnce(c: Context, tickets: List<Fs.Ticket>) {
        if (p(c).getBoolean("sweep23", false)) return
        p(c).edit().putBoolean("sweep23", true).apply()
        var moved = 0
        for (t in tickets) {
            if (t.status != "new" || t.manual) continue
            val msgs = Fs.ticketMessages(c, t.id) ?: continue
            val theirs = msgs.filter { it.source != "הערה" && it.source != "שיחה" && !ours(c, it) }.map { it.text }
            if (theirs.isEmpty() || !theirs.all { Filter.isNoise(it) }) continue
            if (Fs.updateTicket(c, t.id, mapOf("status" to "closed", "note" to "הועברה לסגורות כי היו בה רק תמונות או ברכות, מלפני הסינון. אפשר לפתוח שוב."))) moved++
        }
        if (moved > 0) WaListener.lastSeen = "$moved פניות של תמונות וברכות הועברו לסגורות"
    }
}
