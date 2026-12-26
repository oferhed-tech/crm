package com.oferhed.crmnew

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

/**
 * One ticket: status, division and department, what happened by itself, the actions
 * (chat, mail, transfer, draft, note, reminder, merge, export) and the whole conversation.
 */
class TicketActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private lateinit var head: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private var t: Fs.Ticket? = null
    private var msgs: List<Fs.Line> = emptyList()
    private var follow: List<Fs.FollowUp> = emptyList()
    private var meets: List<Meetings.Meeting> = emptyList()
    private var id = ""
    private var pendingChat = false

    private fun text(size: Float, bold: Boolean = false, color: Int = Style.T.text) = TextView(this).apply {
        textSize = size; setTextColor(color); if (bold) typeface = Style.title(); textDirection = View.TEXT_DIRECTION_RTL
    }

    override fun onResume() { super.onResume(); Undo.showPending(this) { load() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        Style.apply(this, false)
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra("id")?.takeIf { it.isNotEmpty() } ?: intent.getStringExtra("name")?.let { Fs.sha(it) } ?: return finish()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(24), dp(14), dp(10))
            setBackgroundColor(Style.T.bg)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(head)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        // only two buttons; everything else is in the ⋮ menu
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(4)) }
        bar.addView(TextView(this).apply {
            text = "✓ טופל"; textSize = 16f; typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(Style.T.onAccent); setPadding(0, dp(13), 0, dp(13))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Style.T.accent) }
            setOnClickListener { done() }
        }, LinearLayout.LayoutParams(0, -2, 1.3f).apply { marginEnd = dp(8) })
        bar.addView(TextView(this).apply {
            text = "העבר למחלקה"; textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(Style.T.text); setPadding(0, dp(13), 0, dp(13))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Style.T.soft) }
            setOnClickListener { t?.let { tk -> Dialogs.transfer(this@TicketActivity, tk) { load() } } }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        setContentView(root)
        head.addView(text(14f, color = Style.T.muted).apply { this.text = "טוען..." })
        load()
    }

    private fun load() {
        Thread {
            val tk = Fs.ticket(this, id)
            val m = Fs.ticketMessages(this, id)
            val allFu = Fs.followUps(this) ?: emptyList()
            val fu = allFu.filter { it.ticket == id }
            val mts = if (tk != null && Meetings.allowed(this)) Meetings.forTab(this, allFu).also { Meetings.link(it, listOf(tk)) }.filter { it.ticket == id } else emptyList()
            ui.post {
                follow = fu; meets = mts
                if (tk == null) { head.removeAllViews(); head.addView(text(14f, color = Style.T.danger).apply { this.text = "אין חיבור, או שהפנייה אוחדה עם אחרת." }); return@post }
                t = tk; msgs = m ?: emptyList()
                showHead(tk); showMsgs(m)
                if (intent.getStringExtra("action") == "mail") { intent.removeExtra("action"); openMail() }
            }
        }.start()
    }

    private fun chip(label: String, on: Boolean = false, color: Int = Style.T.text, click: (() -> Unit)? = null) = TextView(this).apply {
        text = label; textSize = 13f; setTextColor(if (on) Style.T.onAccent else color)
        setPadding(dp(10), dp(5), dp(10), dp(5))
        background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); if (on) setColor(Style.T.accent) else { setColor(Style.T.soft) } }
        if (click != null) setOnClickListener { click() }
    }

    private fun showHead(tk: Fs.Ticket) {
        head.removeAllViews()
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Style.back(this) { finish() }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(6) })
        top.addView(text(21f, true).apply { this.text = tk.name }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(TextView(this).apply {
            text = "⋮"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(Style.T.text)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Style.T.soft) }
            setOnClickListener { more(tk) }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        head.addView(top)

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(4)) }
        chips.addView(chip("● " + (Fs.ONE[tk.status] ?: tk.status), color = Style.statusColor(tk.status)) { statusMenu(tk) })
        chips.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        chips.addView(chip((if (tk.div.isEmpty()) "בלי מחלקה" else tk.div + (if (tk.dep.isEmpty()) "" else " · ${tk.dep}")) + " ✎") {
            Dialogs.classify(this, tk) { load() } })
        chips.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        chips.addView(chip(if (tk.urgent) "דחוף" else "לא דחוף", on = false, color = if (tk.urgent) Style.T.danger else Style.T.muted) {
            Thread { Fs.updateTicket(this, tk.id, mapOf("urgent" to !tk.urgent)); ui.post { load() } }.start() })
        chips.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        chips.addView(chip("💡 מה לעשות", color = Style.T.accent) { suggest(tk) })
        chips.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        chips.addView(chip("＋ מטלת המשך", color = Style.T.accent) { FollowUps.edit(this, tk.id, tk.name) { load() } })
        chips.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        chips.addView(text(12f, color = Style.T.muted).apply { this.text = tk.srcs.joinToString(" + ") { Export.srcName(it) } })
        head.addView(android.widget.HorizontalScrollView(this).apply { addView(chips) })

        if (tk.summary.isNotBlank()) head.addView(text(14f, color = Style.T.sub).apply { this.text = tk.summary; setPadding(0, dp(2), 0, dp(4)) })
        if (tk.prev.isNotEmpty()) head.addView(note("↩ הייתה לו פנייה קודמת" + (if (tk.prevAbout.isNotBlank()) " בנושא: " + tk.prevAbout else "") + ". לחיצה פותחת אותה.").apply {
            setTextColor(Style.T.accent)
            setOnClickListener { startActivity(android.content.Intent(this@TicketActivity, TicketActivity::class.java).putExtra("id", tk.prev)) }
        })
        for (f in follow.filter { !it.done }.sortedBy { if (it.at > 0) it.at else Long.MAX_VALUE }) head.addView(note("📌 " + f.text + (if (f.at > 0) " · " + FollowUps.whenText(f.at) else "")).apply {
            setOnClickListener { FollowUps.edit(this@TicketActivity, tk.id, tk.name, f) { load() } }
        })
        for (mt in meets) head.addView(note("📅 פגישה: " + mt.title + " · " + Meetings.day(mt) + " " + Meetings.time(mt)))
        if (tk.archived) head.addView(note("🗄 הפנייה בארכיון. אפשר להחזיר אותה מהתפריט ⋮."))
        if (tk.aliases.isNotEmpty()) head.addView(note("גם בשם: " + tk.aliases.joinToString(", ") + ". הכול בפנייה אחת."))
        if (tk.note.isNotBlank()) head.addView(note(tk.note))
        if (tk.calls > 0) head.addView(note("📞 ${tk.calls} שיחות שלא נענו נרשמו כאן"))
        if (tk.solved && tk.status != "closed") {
            val ask = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setStroke(dp(1), Style.T.accent) }
            }
            ask.addView(text(14f).apply { this.text = "נראה שטופל. לסגור?" }, LinearLayout.LayoutParams(0, -2, 1f))
            ask.addView(Button(this).apply { this.text = "לסגור"; setOnClickListener { setStatus("closed", "נסגרה אחרי שהתושב כתב שטופל") } })
            ask.addView(Button(this).apply { this.text = "לא"; setOnClickListener { Thread { Fs.updateTicket(this@TicketActivity, tk.id, mapOf("solved" to false)); ui.post { load() } }.start() } })
            head.addView(ask, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(4) })
        }

        Style.paint(head, resources.displayMetrics.density)
    }

    private fun note(s: String) = text(13f).apply {
        this.text = s; setPadding(dp(10), dp(6), dp(10), dp(6))
        background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Style.T.soft) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
    }

    private fun more(tk: Fs.Ticket) {
        val items = arrayOf("מטלת המשך", "💡 מה לעשות (הצעות)", "פתיחת הצ'אט", "פתיחת המייל", "טיוטת תשובה", "הערה", "תזכורת", "שינוי סטטוס",
            "פניות קודמות של האדם", "איחוד עם פנייה אחרת (אותו אדם)", "ייצוא השיחה לאקסל", "מספר טלפון", "הוספה למשפחה וחברים",
            if (tk.archived) "החזרה מהארכיון" else "העברה לארכיון")
        AlertDialog.Builder(this, Style.dialogTheme()).setItems(items) { _, i ->
            when (i) {
                0 -> FollowUps.edit(this, tk.id, tk.name) { load() }
                1 -> suggest(tk)
                2 -> openChat("")
                3 -> openMail()
                4 -> withPhone { p -> Dialogs.draft(this, tk, p) { load() } }
                5 -> Dialogs.note(this, tk) { load() }
                6 -> Dialogs.reminder(this, tk) { load() }
                7 -> statusMenu(tk)
                8 -> history(tk)
                9 -> Dialogs.merge(this, tk) { load() }
                10 -> Export.person(this, tk, msgs)
                11 -> Dialogs.phone(this, tk) { load() }
                12 -> { Filter.setFamily(this, Filter.family(this) + tk.name); Toast.makeText(this, "נוסף. הודעות ממנו לא ייפתחו כפניות.", Toast.LENGTH_LONG).show() }
                13 -> if (tk.archived) Thread { val snap = Undo.take(this, tk.id); val ok = Archive.restore(this, tk); ui.post { if (ok) Undo.offer(this, "הוחזרה מהארכיון", snap) { load() }
                        Toast.makeText(this, if (ok) "הפנייה חזרה לרשימה, בסטטוס בטיפול" else "לא הצלחתי להחזיר. נסה שוב.", Toast.LENGTH_LONG).show(); load() } }.start()
                    else AlertDialog.Builder(this, Style.dialogTheme()).setTitle("להעביר לארכיון?")
                        .setMessage("הפנייה תיסגר ותוסתר מהרשימה. שום דבר לא נמחק: היא נשמרת בגיליון ואפשר להחזיר אותה.")
                        .setPositiveButton("העברה לארכיון") { _, _ -> Thread { val snap = Undo.take(this, tk.id); val line = Archive.moveNow(this, tk); Undo.later("עברה לארכיון", snap); ui.post { Toast.makeText(this, line, Toast.LENGTH_LONG).show(); finish() } }.start() }
                        .setNegativeButton("ביטול", null).show()
            }
        }.show()
    }

    /** "מה לעשות": the AI reads the conversation and offers 2 or 3 next steps; one tap makes a follow-up. */
    private fun suggest(tk: Fs.Ticket) {
        if (!Ai.anyKey(this)) { Toast.makeText(this, "צריך מפתח Gemini בהגדרות", Toast.LENGTH_LONG).show(); return }
        Toast.makeText(this, "חושב מה לעשות...", Toast.LENGTH_SHORT).show()
        Thread {
            val steps = Ai.nextSteps(this, tk.name, tk.summary, msgs.filter { it.source != "note" }.map { it.sender + ": " + it.text })
            ui.post {
                if (steps.isEmpty()) { Toast.makeText(this, "לא הצלחתי להציע כרגע. נסה שוב עוד רגע.", Toast.LENGTH_LONG).show(); return@post }
                AlertDialog.Builder(this, Style.dialogTheme()).setTitle("מה לעשות? לחיצה הופכת למטלה")
                    .setItems(steps.toTypedArray()) { _, i -> FollowUps.edit(this, tk.id, tk.name, null, "", steps[i]) { load() } }
                    .setNegativeButton("סגירה", null).show()
            }
        }.start()
    }

    /** All the earlier tickets of the same person, from the whole history. */
    private fun history(tk: Fs.Ticket) {
        Toast.makeText(this, "מחפש פניות קודמות...", Toast.LENGTH_SHORT).show()
        Thread {
            val all = Fs.allTickets(this)
            val mine = all?.filter { it.id != tk.id && Archive.samePerson(tk, it) }?.sortedByDescending { Archive.millis(it.updated) }
            ui.post {
                if (mine == null) { Toast.makeText(this, "אין חיבור כרגע", Toast.LENGTH_LONG).show(); return@post }
                if (mine.isEmpty()) { AlertDialog.Builder(this, Style.dialogTheme()).setTitle("פניות קודמות").setMessage("אין לו פניות קודמות.").setPositiveButton("סגירה", null).show(); return@post }
                val rows = mine.map { o -> Export.local(o.updated, "dd/MM/yyyy") + " · " + (Fs.ONE[o.status] ?: o.status) + (if (o.archived) " · בארכיון" else "") + "\n" + o.summary.ifBlank { o.lastText }.take(80) }
                AlertDialog.Builder(this, Style.dialogTheme()).setTitle("פניות קודמות של ${tk.name} (${mine.size})")
                    .setItems(rows.toTypedArray()) { _, i -> startActivity(android.content.Intent(this, TicketActivity::class.java).putExtra("id", mine[i].id)) }
                    .setNegativeButton("סגירה", null).show()
            }
        }.start()
    }

    private fun statusMenu(tk: Fs.Ticket) {
        val keys = Fs.STATUSES.map { it.first }
        AlertDialog.Builder(this, Style.dialogTheme()).setTitle("סטטוס")
            .setSingleChoiceItems(keys.map { Fs.ONE[it] }.toTypedArray(), keys.indexOf(tk.status)) { d, i ->
                d.dismiss(); if (keys[i] != tk.status) setStatus(keys[i], "שינית ל\"${Fs.ONE[keys[i]]}\"")
            }.show()
    }

    /** "טופל": closed, then an optional word on how. */
    private fun done() {
        val tk = t ?: return
        Thread {
            val snap = Undo.take(this, tk.id)
            val ok = Fs.updateTicket(this, tk.id, mapOf("status" to "closed", "note" to "סומנה כטופל"))
            ui.post { if (ok) { Undo.offer(this, "סומנה כטופל", snap) { load() }; Dialogs.howClosed(this, tk) { load() } } else Toast.makeText(this, "לא נשמר", Toast.LENGTH_SHORT).show() }
        }.start()
    }

    private fun setStatus(s: String, why: String) {
        val tk = t ?: return
        Thread { val snap = Undo.take(this, tk.id); val ok = Fs.updateTicket(this, tk.id, mapOf("status" to s, "note" to why))
            ui.post { if (!ok) Toast.makeText(this, "לא נשמר", Toast.LENGTH_SHORT).show() else Undo.offer(this, "הסטטוס שונה ל\"${Fs.ONE[s] ?: s}\"", snap) { load() }; load() } }.start()
    }

    /** The resident's number: saved on the ticket, or found once in the phone's contacts (with permission). */
    private fun withPhone(then: (String) -> Unit) {
        val tk = t ?: return
        if (tk.phone.isNotBlank()) { then(tk.phone); return }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            pendingDo = then
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 9); return
        }
        val p = Wa.phoneOf(this, tk.name)
        if (p.isNotBlank()) Thread { Fs.updateTicket(this, tk.id, mapOf("phone" to p)) }.start()
        then(p)
    }
    private var pendingDo: ((String) -> Unit)? = null

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val f = pendingDo ?: return
        pendingDo = null
        val tk = t ?: return
        val p = if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) Wa.phoneOf(this, tk.name) else ""
        if (p.isNotBlank()) Thread { Fs.updateTicket(this, tk.id, mapOf("phone" to p)) }.start()
        f(p)
    }

    private fun openChat(textToType: String) {
        val tk = t ?: return
        withPhone { p -> Wa.open(this, p, textToType, business = tk.source.contains("עסקי") || tk.source.isEmpty() || !tk.source.contains("וואטסאפ")) }
    }

    private fun openMail() {
        val tk = t ?: return
        val mail = msgs.lastOrNull { it.source.contains("ג'ימייל") || it.source.contains("אאוטלוק") || it.text.startsWith("מייל:") }
        if (mail == null) { Toast.makeText(this, "אין מייל בפנייה הזאת", Toast.LENGTH_SHORT).show(); return }
        val subject = mail.text.removePrefix("מייל:").trim().lineSequence().firstOrNull().orEmpty().take(80)
        Wa.openMail(this, mail.sender.ifBlank { tk.name }, subject, gmail = mail.source.contains("ג'ימייל"))
    }

    private fun showMsgs(m: List<Fs.Line>?) {
        list.removeAllViews()
        if (m == null) { list.addView(text(13f, color = Style.T.muted).apply { this.text = "אין חיבור כרגע. נסה שוב בעוד רגע." }); return }
        var lastDay = ""
        for (x in m) {
            val day = Export.local(x.at, "dd/MM/yyyy")
            if (day != lastDay) {
                lastDay = day
                list.addView(text(12f, color = Style.T.muted).apply { this.text = day; gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(4)) }, LinearLayout.LayoutParams(-1, -2))
            }
            if (x.source == "הערה" || x.source == "שיחה") {
                list.addView(text(13f, color = Style.T.sub).apply {
                    this.text = (if (x.source == "הערה") "📝 " else "") + x.text + " · " + Export.local(x.at, "HH:mm")
                    gravity = Gravity.CENTER; setPadding(dp(10), dp(4), dp(10), dp(4))
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
                continue
            }
            if (x.source == "שיחה מוקלטת") {
                val (shown, rec) = CallRecs.split(x.text)
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8))
                    background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Style.T.soft); setStroke(dp(1), Style.GOLD) }
                }
                box.addView(text(14.5f).apply { this.text = shown })
                box.addView(text(10f, color = Style.T.muted).apply { this.text = Export.local(x.at, "HH:mm") })
                if (rec != null) box.addView(text(13.5f, true, Style.T.accent).apply { this.text = "▶ שמע הקלטה"; setPadding(0, dp(4), 0, 0); setOnClickListener { CallRecs.play(this@TicketActivity, rec) } })
                list.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
                continue
            }
            val mine = Profile.isMe(this, x.sender)
            val bubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(if (mine) Style.T.mine else Style.T.surface) }
            }
            bubble.addView(text(15f).apply { this.text = x.text })
            bubble.addView(text(10f, color = Style.T.muted).apply { this.text = Export.local(x.at, "HH:mm") + (if (x.source.isNotEmpty()) " · ${x.source}" else "") })
            list.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
                bottomMargin = dp(4)
                // in a right-to-left screen, START is the right side
                gravity = if (mine) Gravity.END else Gravity.START
                if (mine) marginStart = dp(40) else marginEnd = dp(40)
            })
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }
}
