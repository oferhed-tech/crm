package com.oferhed.crmnew

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONObject

/**
 * Where a ticket is heading by the user's own answer (WhatsApp or mail): "מחכה לתושב" and a department are set by themselves,
 * each with a way back that stays on the ticket. Closing is only offered. Nothing is sent to anyone.
 * When the AI is not sure, or the user changed the status himself after he wrote, nothing changes.
 */
object Auto {
    private fun p(c: Context) = c.getSharedPreferences("crmnew_auto", Context.MODE_PRIVATE)
    private val KEEP = listOf("status", "div", "dep", "deptAt", "deptId", "deptName", "deptWho", "deptPhone")
    const val BY = "לפי התשובה שלך"

    /** What was changed by itself on this ticket and can still be taken back. */
    class Move(val label: String, val dept: Boolean, val from: JSONObject, val to: JSONObject, val words: String, val said: Long)
    fun last(c: Context, id: String): Move? = try {
        p(c).getString("m_$id", null)?.let { JSONObject(it) }?.let { Move(it.getString("label"), it.optBoolean("dept"), it.getJSONObject("from"), it.getJSONObject("to"), it.optString("words"), it.optLong("said")) }
    } catch (_: Exception) { null }
    fun forget(c: Context, id: String) = p(c).edit().remove("m_$id").apply()

    private fun fields(t: Fs.Ticket) = JSONObject().put("status", t.status).put("div", t.div).put("dep", t.dep).put("deptAt", t.deptAt)
        .put("deptId", t.deptId).put("deptName", t.deptName).put("deptWho", t.deptWho).put("deptPhone", t.deptPhone)
    private fun norm(x: String) = WaListener.clean(x).replace("״", "\"").replace("׳", "'").replace(Regex("^(אגף|מחלקת|מחלקה)\\s+"), "").trim()

    /** The one saved department with this name, as (division, department, record). Null when none fits, or more than one. */
    fun place(all: List<Fs.Dept>, name: String): Triple<String, String, Fs.Dept>? {
        val n = norm(name.substringAfterLast("·"))
        if (n.isEmpty()) return null
        val d = all.filter { norm(it.name) == n }.singleOrNull() ?: return null
        val top = all.firstOrNull { it.id == d.parent } ?: return Triple(d.name, "", d)
        return Triple(top.name, d.name, d)
    }

    /** [state]: what the AI read in the talk whose last word of the user was at [said]. [words]: what he wrote. */
    fun apply(c: Context, t: Fs.Ticket, all: List<Fs.Line>, said: Long, words: String, state: String, dept: String) {
        if (t.status == "closed" || t.archived) return
        // he changed the status himself after he wrote: his word counts
        val his = all.any { Archive.millis(it.at) > said && ((it.source == Fs.LOG && it.kind == "status" && listOf(BY, "ענית לתושב", "התושב ענה").none { w -> w in it.text }) ||
            (it.source == "הערה" && it.text.startsWith("הועבר ל"))) }
        // he took back what was set by these very words
        val refused = p(c).getLong("no_${t.id}", 0) >= said
        if (state != "done") withdraw(c, t)
        when (state) {
            "wait" -> if (!his && !refused && t.status in setOf("new", "work")) move(c, t, mapOf("status" to "res", "note" to "עברה לבד ל\"מחכה לתושב\" $BY"), "עברה ל\"מחכה לתושב\" $BY", false, words, said)
            "dept" -> {
                val (div, dep, d) = place(Fs.depts(c) ?: return, dept) ?: return
                val name = div + (if (dep.isEmpty()) "" else " · $dep")
                val same = t.div == div && t.dep == dep
                if (his || refused || (t.status == "dept" && same)) return
                if (t.manual && !same && t.div.isNotEmpty()) {
                    Fs.putLog(c, t.id, Fs.sha("autodept|${t.id}|$said"), "dept", "מהתשובה שלך נראה שזה עבר ל$name. המחלקה לא שונתה, כי בחרת אותה בעצמך", System.currentTimeMillis(), ai = true)
                    return
                }
                move(c, t, mapOf("status" to "dept", "div" to div, "dep" to dep, "note" to "הועברה ל$name $BY", "deptAt" to System.currentTimeMillis(),
                    "deptId" to d.id, "deptName" to d.name, "deptWho" to "", "deptPhone" to ""), "הועברה ל$name $BY", true, words, said)
            }
            "done" -> if (!his && !t.solved) offerClose(c, t)
        }
    }

    private fun move(c: Context, t: Fs.Ticket, v: Map<String, Any>, label: String, dept: Boolean, words: String, said: Long) {
        if (!Fs.updateTicket(c, t.id, v, mark = false)) return
        val to = JSONObject(); for (k in KEEP) v[k]?.let { to.put(k, it) }
        p(c).edit().putString("m_${t.id}", JSONObject().put("label", label).put("dept", dept).put("from", fields(t)).put("to", to)
            .put("words", Journal.hide(words.take(400), t.name)).put("said", said).toString()).apply()
    }

    /** "החזרה": only what was set by itself goes back, and only if it did not change since. The same words do not move it again. */
    fun back(c: Context, id: String): Boolean {
        val m = last(c, id) ?: return false
        val t = Fs.ticket(c, id) ?: return false
        val now = fields(t); val v = HashMap<String, Any>()
        if (t.status == m.to.optString("status")) for (k in KEEP) if (k !in setOf("div", "dep") && m.to.has(k)) v[k] = m.from.get(k)
        if (m.dept && now.optString("div") == m.to.optString("div") && now.optString("dep") == m.to.optString("dep")) { v["div"] = m.from.optString("div"); v["dep"] = m.from.optString("dep") }
        if (v.isNotEmpty()) { v["note"] = "הוחזרה: ${m.label}"; if (!Fs.updateTicket(c, id, v)) return false }
        p(c).edit().putLong("no_$id", m.said).remove("m_$id").apply()
        Ai.learn(c, "move", m.words, t.name, if (m.dept) "לא הועבר למחלקה" else "לא מחכים לתושב")
        return true
    }

    // ---------- closing: only by the user's tap ----------

    private fun noteId(id: String) = ("close|$id").hashCode()

    private fun offerClose(c: Context, t: Fs.Ticket) {
        if (!Fs.updateTicket(c, t.id, mapOf("solved" to true))) return
        fun act(what: String, n: Int) = android.app.PendingIntent.getBroadcast(c, noteId(t.id) + n, Intent(c, AutoAct::class.java).setAction(what).putExtra("id", t.id),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        Notify.show(c, t.name, "נראה שהטיפול הסתיים. לסגור?", noteId(t.id), t.id, buttons = listOf("לסגור" to act("close", 1), "עוד לא" to act("no", 2)))
    }

    /** The talk went on, or he answered: the question goes away. */
    fun withdraw(c: Context, t: Fs.Ticket) {
        Notify.cancel(c, noteId(t.id))
        if (t.solved) Fs.updateTicket(c, t.id, mapOf("solved" to false))
    }
    fun hideNote(c: Context, id: String) = Notify.cancel(c, noteId(id))
}

/** The two buttons of "נראה שהטיפול הסתיים. לסגור?". */
class AutoAct : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getStringExtra("id") ?: return; val app = c.applicationContext
        Auto.hideNote(app, id)
        val r = goAsync()
        Thread { try {
            val ok = Fs.updateTicket(app, id, if (i.action == "close") mapOf("status" to "closed", "solved" to false, "note" to "סומנה כטופל מההתראה") else mapOf("solved" to false))
            if (!ok) Notify.show(app, "לא נשמר", "אין חיבור כרגע. אפשר לסגור את הפנייה מהאפליקציה.", ("fail|$id").hashCode(), id)
        } catch (_: Exception) {} finally { r.finish() } }.start()
    }
}
