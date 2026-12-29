package com.oferhed.crmnew

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/**
 * "בטל" after an action on a ticket: a bar at the bottom for a few seconds. A tap puts back only what
 * the action changed in the ticket (or in both tickets of a merge); what came in since then stays. A WhatsApp that already went out stays sent.
 */
object Undo {
    class Snap(val tickets: List<Pair<String, JSONObject?>>, val msgs: List<String> = emptyList(), val msgsTo: String = "", /** Another way to take it back, for a change of many tickets. */ val own: (() -> Boolean)? = null) {
        /** The tickets right after the action: the difference is what the action did. */
        @Volatile internal var after: Map<String, JSONObject>? = null
    }

    /** Off the main thread, right after the action. */
    private fun seeAfter(a: android.content.Context, s: Snap) { if (s.own == null && s.after == null) s.after = s.tickets.mapNotNull { (id, _) -> Fs.rawTicket(a, id)?.let { id to it } }.toMap() }

    /** What belongs to the messages and not to an action of the user. */
    private val OF_MESSAGES = setOf("lastText", "count", "srcs", "source", "waPkg", "sumCount")
    private fun num(o: JSONObject?) = o?.optString("integerValue")?.toLongOrNull()

    /** The fields to write so that the action is taken back. A field that changed again since the action is left alone. */
    internal fun back(before: JSONObject, after: JSONObject?, now: JSONObject, merge: Boolean): Map<String, Any?> {
        val out = HashMap<String, Any?>(); val then = after ?: now
        for (k in (before.keys().asSequence() + then.keys().asSequence()).toSet()) {
            val b = before.optJSONObject(k); val t = then.optJSONObject(k); val n = now.optJSONObject(k)
            if (b?.toString() == t?.toString() || !merge && k in OF_MESSAGES) continue
            if (n?.toString() == t?.toString()) out[k] = b
            // messages that came in after the merge stay counted
            else if (merge && k == "count" && num(n) != null && num(t) != null) out[k] = JSONObject().put("integerValue", (num(n)!! - num(t)!! + (num(b) ?: 0)).toString())
        }
        return out
    }

    private const val SHOW_MS = 7_000L
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var pending: Triple<String, Snap, Long>? = null

    /** Off the main thread, before the action. */
    fun take(a: Activity, vararg ids: String) = Snap(ids.map { it to Fs.rawTicket(a, it) })

    /** A merge: both tickets as they are, and which messages belong to the one that goes away. */
    fun takeMerge(a: Activity, fromId: String, intoId: String) =
        Snap(listOf(fromId to Fs.rawTicket(a, fromId), intoId to Fs.rawTicket(a, intoId)), Fs.messageNames(a, fromId) ?: emptyList(), fromId)

    private fun restore(a: Activity, s: Snap): Boolean {
        s.own?.let { return it() }
        var ok = true
        for ((id, f) in s.tickets) if (f != null) {
            val now = Fs.rawTicket(a, id)
            // the ticket went away in the merge: it is made again. Without a connection nothing is written
            ok = (if (now != null) Fs.putFields(a, id, back(f, s.after?.get(id), now, s.msgsTo.isNotEmpty())) else if (Fs.exists(a, id)) false else Fs.putRaw(a, id, f)) && ok
        }
        if (s.msgs.isNotEmpty()) ok = Fs.moveMessages(a, s.msgs, s.msgsTo) && ok
        return ok
    }

    /** Shows the bar now. */
    fun offer(a: Activity, label: String, s: Snap, undone: () -> Unit = {}, after: () -> Unit) {
        if ((s.own == null && s.tickets.all { it.second == null }) || a.isFinishing) return
        pending = null
        val app = a.applicationContext; Thread { seeAfter(app, s) }.start()
        val root = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        root.findViewWithTag<android.view.View>("undo")?.let { root.removeView(it) }
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val bar = LinearLayout(a).apply {
            tag = "undo"; orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(10), dp(10)); elevation = dp(8).toFloat()
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xF0203040.toInt()) }
        }
        bar.addView(TextView(a).apply { text = label; textSize = 14f; setTextColor(0xFFFFFFFF.toInt()) }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(TextView(a).apply {
            text = "בטל"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFFE2A23B.toInt()); setPadding(dp(14), dp(6), dp(8), dp(6))
            setOnClickListener {
                root.removeView(bar)
                Thread { val ok = restore(a, s)
                    // the journal keeps the lines that were written, and says that the action was taken back
                    if (ok) undone()
                    if (ok && s.own == null) s.tickets.last().first.let { id -> if (Fs.putLog(a, id, Fs.newId(), "undo", "בוטל: $label", System.currentTimeMillis())) Journal.mark(a, id) }
                    ui.post {
                    Toast.makeText(a, if (ok) if (s.own != null) "בוטל. פנייה שהשתנתה בינתיים לא נגעתי בה" else "בוטל, הפנייה חזרה למה שהייתה" else "הביטול לא הצליח, אין חיבור", Toast.LENGTH_SHORT).show()
                    after() } }.start()
            }
        })
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(84)) })
        ui.postDelayed({ root.removeView(bar) }, SHOW_MS)
    }

    /** The screen closes or another app opens: the bar shows on the next screen that opens within a minute. */
    fun later(label: String, s: Snap) { pending = Triple(label, s, System.currentTimeMillis()) }

    fun showPending(a: Activity, after: () -> Unit) {
        val p = pending ?: return
        if (System.currentTimeMillis() - p.third > 60_000) { pending = null; return }
        ui.postDelayed({ offer(a, p.first, p.second, after = after) }, 400)
    }
}
