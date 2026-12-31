package com.oferhed.crmnew

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the WhatsApp assistant (a MacroDroid macro on this phone) sends: the talk it had with a resident, and its summary.
 * Every message carries the code from Settings; without it nothing is taken. It is saved on the phone first, and then goes
 * into the person's ticket. The assistant never moves a ticket that is being handled, and never closes one.
 */
object BotIn {
    const val ACTION = "com.oferhed.crmnew.BOT"
    const val LABEL = "העוזר הדיגיטלי"
    const val KIND = "bot"
    private const val END = "¦#"
    private const val MAX = 200
    private const val DAYS = 3 * 86_400_000L
    private val lock = Any()
    private val going = Any()

    private fun p(c: Context) = c.getSharedPreferences("crmnew_bot", Context.MODE_PRIVATE)
    private fun list(c: Context, k: String) = try { JSONArray(p(c).getString(k, "[]")) } catch (_: Exception) { JSONArray() }

    fun code(c: Context): String = synchronized(lock) {
        p(c).getString("code", "").orEmpty().ifEmpty { newCode(c) }
    }
    fun newCode(c: Context): String {
        val abc = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"; val r = java.security.SecureRandom()
        val v = (1..24).map { abc[r.nextInt(abc.length)] }.joinToString("")
        p(c).edit().putString("code", v).commit()
        return v
    }

    /** When the assistant last sent something, for the line in Settings. */
    fun lastAt(c: Context) = p(c).getLong("last", 0)

    private fun mark(text: String) = Fs.sha(Fs.flat(text)).take(16)
    /** Words the assistant wrote: the phone shows them as the user's own, and they are not his. */
    fun wrote(c: Context, text: String): Boolean {
        if (Fs.flat(text).length < 8) return false
        val k = mark(text); val a = synchronized(lock) { list(c, "texts") }
        return (0 until a.length()).any { a.optString(it) == k }
    }

    /** Checks the code and saves. False: not from the assistant, or nothing in it. */
    fun take(c: Context, given: Map<String, String>): Boolean {
        val mine = p(c).getString("code", "").orEmpty()
        if (mine.isEmpty() || !java.security.MessageDigest.isEqual(mine.toByteArray(), given["code"].orEmpty().trim().toByteArray())) return false
        val name = WaListener.clean(given["name"].orEmpty()).take(80); val what = given["what"].orEmpty()
        if (name.isEmpty() || what !in setOf("ASK", "DONE", "CALL")) return false
        val o = JSONObject().put("at", System.currentTimeMillis()).put("what", what).put("name", name)
        for (k in listOf("phone", "topic", "person", "summary", "missing", "reply")) o.put(k, WaListener.clean(given[k].orEmpty()).take(3000))
        o.put("talk", given["talk"].orEmpty().take(20_000))
        synchronized(lock) {
            val t = list(c, "texts"); val q = list(c, "queue")
            for (x in talk(o).filter { it.first } .map { it.second } + o.getString("reply")) if (x.isNotBlank()) t.put(mark(x))
            while (t.length() > 400) t.remove(0)
            q.put(o); while (q.length() > MAX) q.remove(0)
            p(c).edit().putString("texts", t.toString()).putString("queue", q.toString()).putLong("last", System.currentTimeMillis()).commit()
        }
        return true
    }

    /** The talk, oldest first: (did the assistant write it, the words). */
    private fun talk(o: JSONObject): List<Pair<Boolean, String>> = o.optString("talk").split(END).mapNotNull { x ->
        val s = x.trim()
        when {
            s.startsWith("תושב: ") -> false to WaListener.clean(s.removePrefix("תושב: "))
            s.startsWith("עוזר: ") -> true to WaListener.clean(s.removePrefix("עוזר: "))
            else -> null
        }?.takeIf { it.second.isNotEmpty() }
    }

    fun go(c: Context) { if (list(c, "queue").length() > 0) Thread { try { process(c) } catch (_: Exception) {} }.start() }

    /** Sends what is waiting. What can't be done now stays for the next time, up to three days. */
    fun process(c: Context) = synchronized(going) {
        val a = synchronized(lock) { list(c, "queue") }
        val stuck = HashSet<String>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i); val who = o.optString("name")
            // the order of one person's messages is kept
            if (who in stuck) continue
            val done = System.currentTimeMillis() - o.optLong("at") > DAYS || try { one(c, o) } catch (_: Exception) { false }
            if (!done) { stuck.add(who); continue }
            synchronized(lock) {
                val now = list(c, "queue"); val left = JSONArray()
                for (j in 0 until now.length()) if (now.getJSONObject(j).toString() != o.toString()) left.put(now.get(j))
                p(c).edit().putString("queue", left.toString()).commit()
            }
        }
    }

    private fun one(c: Context, o: JSONObject): Boolean {
        val name = o.getString("name"); val phone = o.optString("phone").filter { it.isDigit() }.let { if (it.isEmpty()) "" else "+$it" }
        if (Filter.isFamily(c, name) || phone.isNotEmpty() && Filter.isFamily(c, phone) || Profile.isManager(c, name)) return true
        if (Fs.indexOrNull(c) == null) return false
        val what = o.getString("what"); val at = o.getLong("at")
        val said = (talk(o) + (true to o.optString("reply"))).filter { it.second.isNotEmpty() }.distinctBy { Fs.flat(it.second) }
        var found = Fs.openTicketOf(c, name, phone)
        // his ticket may be on its way to the cloud
        if (found == null && Fs.pending(c) > 0) {
            Fs.flush(c); Fs.dropIndex(); found = Fs.openTicketOf(c, name, phone)
            if (found == null && Fs.pending(c) > 0) return false
        }
        if (found == null) {
            // a missed call alone opens nothing, like everywhere in the app
            if (what == "CALL") return true
            val words = said.filter { !it.first }.map { it.second }
            if (words.isEmpty()) return true
            if (!Filter.fromBot(c, name, words, at, phone)) return false
            Fs.dropIndex()
            found = Fs.openTicketOf(c, name, phone)
        }
        val t: Fs.Idx = found ?: return false
        val n = said.size
        val msgs = said.mapIndexed { i, (bot, text) -> Fs.Shared(if (bot) LABEL else t.name, text, at - (n - i) * 1000L, if (bot) KIND else "") }
        if (Said.save(c, t, msgs, LABEL, mail = false, told = false) < 0) return false
        if (what == "CALL") return true

        val asking = p(c).getStringSet("asking", emptySet()).orEmpty(); val ours = t.id in asking
        val to = when {
            what == "ASK" -> if (t.status in setOf("new", "res") || ours && t.status == "work") "res" else ""
            ours && t.status in setOf("res", "work") -> "new"
            else -> ""
        }
        if (to.isNotEmpty() && to != t.status && !Fs.updateTicket(c, t.id, mapOf("status" to to,
                "note" to if (to == "res") "$LABEL שאל את התושב על פרטים שחסרים" else "$LABEL סיים לאסוף פרטים"))) return false
        p(c).edit().putStringSet("asking", if (what == "ASK" && to.isNotEmpty()) asking + t.id else asking - t.id).commit()
        if (what == "DONE") {
            fun line(k: String, v: String) = v.trim().trim('-').trim().let { if (it.isEmpty()) "" else "\n$k: $it" }
            val note = "סיכום של $LABEL" + line("שם", o.optString("person")) + line("טלפון", phone) + line("נושא", o.optString("topic")) +
                line("הפנייה", o.optString("summary")) + line("חסר", o.optString("missing"))
            if (!Fs.addNote(c, t.id, note)) return false
        }
        WaLog.note(c, name, if (what == "DONE") "$LABEL סיים לאסוף פרטים" else "$LABEL אוסף פרטים")
        return true
    }
}

/** The door for the macro. Anyone can knock, and only the code opens. */
class BotReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != BotIn.ACTION) return
        val app = c.applicationContext
        val given = try { listOf("code", "what", "name", "phone", "topic", "person", "summary", "missing", "reply", "talk").associateWith { i.getStringExtra(it).orEmpty() } } catch (_: Exception) { return }
        if (!BotIn.take(app, given)) return
        val r = goAsync()
        Thread { try { BotIn.process(app) } catch (_: Exception) {} finally { try { r?.finish() } catch (_: Exception) {} } }.start()
    }
}
