package com.oferhed.crmnew

import android.content.Context
import org.json.JSONObject

/** The words of a mail without what is quoted under them, and who wrote each mail of an open conversation. No Android here. */
object MailText {
    private val QUOTE = Regex("(?m)^\\s*(>.*|_{8,}|-{3,}\\s*(Original Message|הודעה מקורית|Forwarded message|הודעה שהועברה).*|(מאת|From|נשלח|Sent)\\s*:.*|(On|ב-?|בתאריך)\\s.{6,120}(wrote|כתב|כתבה|כתב/ה|מאת).*:?\\s*)$", RegexOption.IGNORE_CASE)
    private val SIGN = Regex("(?m)^\\s*(-- ?|נשלח מ.{0,40}|Sent from .{0,40}|Get Outlook for .*|להורדת Outlook.*|קבל את Outlook.*)\\s*$", RegexOption.IGNORE_CASE)

    /** Only what was written now: up to the first quoted mail, without a phone's signature. */
    fun own(s: String): String {
        var x = s.replace("\r", "")
        QUOTE.find(x)?.let { x = x.substring(0, it.range.first) }
        SIGN.find(x)?.let { x = x.substring(0, it.range.first) }
        return x.trim()
    }

    private val FORWARD = Regex("(?m)^\\s*-{3,}\\s*(Forwarded message|הודעה שהועברה)", RegexOption.IGNORE_CASE)
    private val FW = Regex("^\\s*(fw|fwd|הועבר)\\s*:", RegexOption.IGNORE_CASE)
    /** A mail that came in, without the older mails it answers. When it was forwarded, what was forwarded is the point, so all of it stays. */
    fun body(subject: String, s: String): String = if (FW.containsMatchIn(subject) || FORWARD.containsMatchIn(s)) s else own(s).ifEmpty { s }

    private val RE = Regex("^\\s*((re|fw|fwd|השב|הועבר|תשובה|תגובה)\\s*:\\s*)+", RegexOption.IGNORE_CASE)
    /** A subject to compare by: without "השב:" and "RE:". Short ones ("שלום") say nothing. */
    fun subject(s: String): String = Fs.flat(RE.replace(WaListener.clean(s), "")).take(80).takeIf { it.length >= 8 }.orEmpty()

    /** One thing on the screen. [web]: inside the mail's own page. */
    data class Node(val id: String, val text: String, val web: Boolean, val edit: Boolean = false)
    /** [to]: names and addresses in the head of the mail other than the sender. [at] 0 = no time was understood. */
    data class Mail(val from: String, val head: List<String>, val body: String, val at: Long)

    private val ADDRESS = Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+")
    fun address(s: String) = ADDRESS.find(s)?.value?.lowercase().orEmpty()
    private val TO = Regex("^(אל|לכבוד|עותק|To|Cc|Bcc)\\b?\\s*:?\\s", RegexOption.IGNORE_CASE)

    /**
     * The mails whose words are on the screen, each with its own head: what stands above it, after the one before.
     * [known]: is this text the name or address of someone the app knows. A mail without a clear sender has an empty [Mail.from].
     */
    fun read(nodes: List<Node>, now: Long, known: (String) -> Boolean): List<Mail> {
        val out = ArrayList<Mail>(); var head = ArrayList<Node>(); val body = ArrayList<String>()
        fun close() {
            val words = own(body.fold(ArrayList<String>()) { a, x -> if (a.lastOrNull() != x) a.add(x); a }.joinToString("\n"))
            if (body.isNotEmpty() && words.length >= 2) {
                val marked = head.lastOrNull { n -> Regex("sender|from", RegexOption.IGNORE_CASE).containsMatchIn(n.id) && n.text.length in 2..80 && !TO.containsMatchIn(n.text) }?.text
                val from = marked ?: head.firstOrNull { !TO.containsMatchIn(it.text) && known(it.text) }?.text ?: ""
                out.add(Mail(from, head.map { it.text }.filter { it != from }, words, time(head.map { it.text }, now)))
            }
            head = ArrayList(); body.clear()
        }
        for (n in nodes) {
            if (n.edit) continue
            val t = WaListener.clean(n.text); if (t.isEmpty()) continue
            if (n.web) body.add(t) else { if (body.isNotEmpty()) close(); head.add(n.copy(text = t)) }
        }
        close()
        return out
    }

    private val CLOCK = Regex("(?<!\\d)([01]?\\d|2[0-3]):([0-5]\\d)(?!\\d)")
    /** When the mail was written, as its head says ("היום, 14:20", "28/12/2026 09:10", "יום ב' 10:15"). 0 when it can't be told. */
    fun time(head: List<String>, now: Long): Long {
        for (h in head.asReversed()) {
            val m = CLOCK.find(h) ?: continue
            if (h.length > 60) continue
            val rest = h.replace(m.value, " ").replace(Regex("[,·|]|\\bב-?$|\\bat\\b"), " ").replace(Regex("\\s+"), " ").trim().trim('-', ' ')
            val day = if (rest.isEmpty()) ChatRows.date("היום", now) else ChatRows.date(rest, now) ?: rest.split(" ").firstNotNullOfOrNull { ChatRows.date(it, now) }
            val at = (day ?: continue) + (m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()) * 60_000L
            return if (at <= now + 5 * 60_000L) at else 0
        }
        return 0
    }
}

/** What the user wrote to a resident, or someone of a department wrote about him, wherever the app met it: saved in the ticket, once. */
object Said {
    private fun p(c: Context) = c.getSharedPreferences("crmnew_mailsubj", Context.MODE_PRIVATE)

    /** The subject of a mail that is in a ticket, to know an answer to it by. On the phone only. */
    fun keepSubject(c: Context, text: String, ticket: String) {
        if (!text.startsWith("מייל:") || ticket.isEmpty()) return
        val s = MailText.subject(text.removePrefix("מייל:").trim().lineSequence().firstOrNull().orEmpty()); if (s.isEmpty()) return
        synchronized(this) {
            val o = try { JSONObject(p(c).getString("s", "{}")!!) } catch (_: Exception) { JSONObject() }
            while (o.length() > 400) o.remove(o.keys().next())
            p(c).edit().putString("s", o.put(Fs.sha(s).take(12), ticket).toString()).apply()
        }
    }
    fun bySubject(c: Context, subject: String): String {
        val s = MailText.subject(subject); if (s.isEmpty()) return ""
        return try { JSONObject(p(c).getString("s", "{}")!!).optString(Fs.sha(s).take(12)) } catch (_: Exception) { "" }
    }

    private fun vague(c: Context, m: Fs.Shared) = !Profile.isMe(c, m.sender) && (Words.voiceNoWords(m.text) || Words.isPicture(m.text))

    /** Someone saved in the app's departments, by name, address or number. */
    fun ofDept(depts: List<Fs.Dept>, who: String, mail: String = ""): Boolean {
        val n = WaListener.clean(who).substringBefore("<").trim(); val from = mail.ifBlank { Profile.addressIn(who) }
        return depts.any { d -> d.contacts.any { (name, how) ->
            val his = Profile.addressIn(how)
            // both addresses are known: the name says nothing
            if (from.isNotEmpty() && his.isNotEmpty()) from.equals(his, true) else n.length > 1 && WaListener.clean(name).equals(n, true) } }
    }

    /**
     * Saves into the open ticket [t] what is not there yet. [told]: happened now, so the ticket moves and the AI reads where it is heading;
     * otherwise (an old mail, or its time is not known) the words are only kept. Returns how many were new, -1 when not saved.
     */
    fun save(c: Context, t: Fs.Idx, msgs: List<Fs.Shared>, source: String, mail: Boolean, told: Boolean = true): Int {
        val have = Fs.ticketTexts(c, t.id) ?: return -1
        var add = msgs.filter { m -> val f = Fs.flat(m.text); f !in have && !(mail && f.length > 40 && have.any { it.contains(f) }) }
        // what the WhatsApp assistant wrote looks like the user's own words, and is not: the assistant sends it by itself
        add = add.filter { m -> !(Profile.isMe(c, m.sender) && BotIn.wrote(c, m.text)) }
        // the screen shows only that a recording or a picture is there. The notification of the same minute may have brought it already, with its words
        if (!mail && add.any { vague(c, it) }) {
            val here = Fs.ticketMessages(c, t.id) ?: return -1
            add = add.filter { m -> !vague(c, m) || here.none { x -> kotlin.math.abs(Archive.millis(x.at) - m.at) <= 2 * 60_000L && !Profile.isMe(c, x.sender) &&
                (if (Words.isVoice(m.text)) Words.isVoice(x.text) else Words.isPicture(x.text)) } }
        }
        if (add.isEmpty()) return 0
        val n = Fs.saveTo(c, t.id, add, source, if (mail) "mail" else "wa", moves = told)
        if (n <= 0) return -1
        if (told) {
            // an answer that the app wrote for a shared hazard and went out as it is: what it says is known
            val his = add.filter { !Hazard.isReady(c, t.id, it.text) }.filter { Profile.isMe(c, it.sender) || it.kind == "dept" }
            if (his.isNotEmpty()) Journal.sent(c, t.id, his, mail)
            else if (add.any { !Words.isNoise(it.text) && !Hazard.isReady(c, t.id, it.text) }) Journal.mark(c, t.id)
        }
        return n
    }
}
