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
 * "בטל" after an action on a ticket: a bar at the bottom for a few seconds. A tap writes the ticket
 * (or both tickets of a merge) back exactly as it was. A WhatsApp that already went out stays sent.
 */
object Undo {
    class Snap(val tickets: List<Pair<String, JSONObject?>>, val msgs: List<String> = emptyList(), val msgsTo: String = "", /** Another way to take it back, for a change of many tickets. */ val own: (() -> Boolean)? = null)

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
        for ((id, f) in s.tickets) if (f != null) ok = Fs.putRaw(a, id, f) && ok
        if (s.msgs.isNotEmpty()) ok = Fs.moveMessages(a, s.msgs, s.msgsTo) && ok
        return ok
    }

    /** Shows the bar now. */
    fun offer(a: Activity, label: String, s: Snap, undone: () -> Unit = {}, after: () -> Unit) {
        if ((s.own == null && s.tickets.all { it.second == null }) || a.isFinishing) return
        pending = null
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
