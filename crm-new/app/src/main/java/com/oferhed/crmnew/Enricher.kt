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

    fun texts(c: Context, msgs: List<Fs.Line>): List<String> = msgs
        .filter { it.source != "הערה" && it.source != "שיחה" }
        .map { (if (Profile.isMe(c, it.sender)) "אני: " else "תושב: ") + Filter.mask(it.text) }

    /** Call often; it does at most one ticket every 20 seconds, only with a Gemini key. */
    fun step(c: Context, tickets: List<Fs.Ticket>) {
        if (busy || !Ai.anyKey(c) || System.currentTimeMillis() - last < 20_000) return
        val now = System.currentTimeMillis()
        val t = tickets.firstOrNull { it.status != "closed" && it.count != it.sumCount && now - (failed[it.id] ?: 0) > 600_000 } ?: return
        busy = true; last = now
        try {
            val msgs = Fs.ticketMessages(c, t.id) ?: return
            val e = Ai.enrich(c, texts(c, msgs)) ?: run { failed[t.id] = now; return }
            val v = HashMap<String, Any>()
            v["summary"] = e.summary; v["urgent"] = e.urgent; v["sumCount"] = t.count; v["solved"] = e.solved
            if (!t.manual && e.div.isNotBlank()) { v["div"] = e.div; v["dep"] = e.dep }
            Fs.updateTicket(c, t.id, v)
        } catch (_: Exception) {
        } finally { busy = false }
    }
}
