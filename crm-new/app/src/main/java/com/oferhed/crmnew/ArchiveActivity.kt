package com.oferhed.crmnew

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The archive: the last six months, one summary per month (how many closed, by department and
 * how they were closed), a name search, and the month's tickets on a tap. Older tickets are in the
 * Sheet and in the Excel report.
 */
class ArchiveActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private lateinit var list: LinearLayout
    private lateinit var search: EditText
    private var items: List<Fs.Ticket> = emptyList()
    private var month = ""

    private fun text(size: Float, bold: Boolean = false, color: Int = Style.T.text) = TextView(this).apply {
        textSize = size; setTextColor(color); if (bold) typeface = Style.title(); textDirection = View.TEXT_DIRECTION_RTL
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Style.apply(this, false)
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(24), dp(14), dp(10))
            setBackgroundColor(Style.T.bg); layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Style.back(this) { onBackPressed() }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
        top.addView(text(21f, true).apply { text = "🗄 ארכיון" }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(top)
        root.addView(text(13f, color = Style.T.muted).apply {
            text = "חצי השנה האחרונה. כל הפניות נשמרות לתמיד בגיליון ובדוח לאקסל."; setPadding(0, dp(4), 0, dp(8)) })
        search = EditText(this).apply {
            hint = "חיפוש לפי שם או טלפון"; textSize = 15f; setSingleLine(); setTextColor(Style.T.text); setHintTextColor(Style.T.muted)
            setPadding(dp(12), dp(10), dp(12), dp(10)); textDirection = View.TEXT_DIRECTION_RTL
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Style.T.surface); setStroke(dp(1), Style.T.border) }
            setText(intent.getStringExtra("q") ?: "")
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { render() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(search)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        list.addView(text(14f, color = Style.T.muted).apply { text = "טוען..." })
    }

    override fun onResume() {
        super.onResume()
        Thread {
            val all = Fs.allTickets(this)
            ui.post {
                if (all == null) { list.removeAllViews(); list.addView(text(14f, color = Style.T.danger).apply { text = "אין חיבור כרגע." }); return@post }
                items = Archive.shown(all); render()
            }
        }.start()
    }

    override fun onBackPressed() {
        if (month.isNotEmpty() && search.text.isBlank()) { month = ""; render() } else super.onBackPressed()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Style.T.surface); setStroke(dp(1), Style.T.border) }
    }
    private fun lp() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }

    private fun render() {
        list.removeAllViews()
        val q = search.text.toString().trim()
        if (q.isNotEmpty()) {
            val qd = q.filter { it.isDigit() }
            val hits = items.filter { it.name.contains(q) || it.aliases.any { a -> a.contains(q) } || (qd.length >= 3 && it.phone.filter { c -> c.isDigit() }.contains(qd)) }
            list.addView(text(13f, color = Style.T.muted).apply { text = "${hits.size} תוצאות בארכיון" })
            hits.forEach { row(it) }
            return
        }
        if (items.isEmpty()) { list.addView(text(14f, color = Style.T.muted).apply { text = "הארכיון ריק. פנייה שנסגרה עוברת לכאן אחרי ${Filter.reopenDays(this@ArchiveActivity)} ימים." }); return }
        if (month.isNotEmpty()) {
            list.addView(text(17f, true).apply { text = Archive.monthName(month); setPadding(0, 0, 0, dp(6)) })
            items.filter { Archive.monthKey(it) == month }.forEach { row(it) }
            return
        }
        for ((k, ts) in items.groupBy { Archive.monthKey(it) }.entries.sortedByDescending { it.key }) {
            val c = card()
            c.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(text(17f, true).apply { text = Archive.monthName(k) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(text(17f, true, Style.T.accent).apply { text = "${ts.size} נסגרו" })
            })
            val byDept = ts.groupBy { if (it.div.isBlank()) "בלי מחלקה" else it.div }.entries.sortedByDescending { it.value.size }
            c.addView(text(13.5f, color = Style.T.sub).apply { text = byDept.take(5).joinToString(" · ") { "${it.key} ${it.value.size}" } + (if (byDept.size > 5) " · ועוד" else ""); setPadding(0, dp(4), 0, 0) })
            val reasons = listOf("נפתר", "הופנה", "לא רלוונטי").map { r -> r to ts.count { it.closeReason == r } }.filter { it.second > 0 }
            if (reasons.isNotEmpty()) c.addView(text(13f, color = Style.T.muted).apply { text = reasons.joinToString(" · ") { "${it.first} ${it.second}" } })
            c.setOnClickListener { month = k; render() }
            list.addView(c, lp())
        }
    }

    private fun row(t: Fs.Ticket) {
        val c = card()
        c.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(text(15f, true).apply { text = t.name }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(12f, color = Style.T.muted).apply { text = Export.local(t.updated, "dd/MM/yyyy") })
        })
        val line = listOf(t.div, Archive.reason(t)).filter { it.isNotBlank() }.joinToString(" · ")
        c.addView(text(13f, color = Style.T.sub).apply { text = t.summary.ifBlank { t.lastText }.take(90) })
        c.addView(text(12f, color = Style.T.muted).apply { text = line })
        c.setOnClickListener { startActivity(Intent(this, TicketActivity::class.java).putExtra("id", t.id)) }
        list.addView(c, lp())
    }
}
