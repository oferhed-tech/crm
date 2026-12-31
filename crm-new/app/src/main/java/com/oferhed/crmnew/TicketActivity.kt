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
    private lateinit var body: LinearLayout
    private var all: List<Fs.Line> = emptyList()
    private var openJournal = false
    private var running = false
    private var wasWaiting = false
    private var hurried = false

    private fun text(size: Float, bold: Boolean = false, color: Int = Style.T.text) = TextView(this).apply {
        textSize = size; setTextColor(color); if (bold) typeface = Style.title(); textDirection = View.TEXT_DIRECTION_RTL
    }

    override fun onResume() { super.onResume(); Undo.showPending(this) { load() }; if (!running) { running = true; seenRev = Later.rev.get(); recs.run(); tick() } }
    override fun onPause() { super.onPause(); running = false; ui.removeCallbacksAndMessages(null) }

    /** While the ticket is open: when the AI finished writing its line or "מצב עכשיו", the screen shows it. */
    private fun tick() {
        if (!running) return
        Thread {
            try { Journal.process(applicationContext) } catch (_: Exception) {}
            val w = Journal.waiting(this, id)
            ui.post { if (running) { if (wasWaiting && !w) load(); wasWaiting = w; ui.postDelayed({ tick() }, 15_000) } }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // back from the contacts, saved or not: the ticket takes the name the number is saved under now
        if (requestCode == Who.ADD) t?.let { tk -> Thread {
            val n = Who.nameTicket(this, tk)
            ui.post { if (n.isNotEmpty()) Toast.makeText(this, "נשמר. הפנייה נקראת עכשיו \"$n\"", Toast.LENGTH_LONG).show(); load() }
        }.start() }
        if (requestCode == Dialogs.PICK_PHONE && resultCode == RESULT_OK) Dialogs.pickedPhone(this, data?.data)
    }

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
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(body); addView(list) }
        scroll = ScrollView(this).apply { addView(page) }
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
            val m = Fs.ticketAll(this, id)
            val allFu = Fs.followUps(this) ?: emptyList()
            val fu = allFu.filter { it.ticket == id }
            val mts = if (tk != null && Meetings.allowed(this)) Meetings.forTab(this, allFu).also { Meetings.link(it, listOf(tk)) }.filter { it.ticket == id } else emptyList()
            val num = tk?.let { Who.nine(Wa.phoneFor(this, it)) }.orEmpty()
            val same = if (num.isEmpty()) emptyList() else (Fs.tickets(this) ?: emptyList()).filter { it.id != id && it.status != "closed" && Who.nine(it.phone.ifBlank { Who.numberIn(it.name) }) == num }
            ui.post {
                follow = fu; meets = mts; twins = same
                if (tk == null) { head.removeAllViews(); body.removeAllViews(); list.removeAllViews(); head.addView(text(14f, color = Style.T.danger).apply { this.text = "אין חיבור, או שהפנייה אוחדה עם אחרת." }); return@post }
                t = tk; all = m ?: emptyList(); msgs = all.filter { it.source != Fs.LOG }
                // a ticket from before the journal gets its "מצב עכשיו" the first time it is opened
                if (m != null && tk.now.isBlank() && !tk.nowManual && tk.status != "closed" && !tk.archived && Ai.anyKey(this)) { Journal.want(this, id); wasWaiting = true }
                // what waits for its quiet minute is written now that the ticket is open
                else if (!hurried && Journal.waiting(this, id)) { Journal.want(this, id, missing = false); wasWaiting = true }
                hurried = true
                showHead(tk); showMsgs(m)
                if (intent.getStringExtra("action") == "mail") { intent.removeExtra("action"); openMail() }
                if (intent.getStringExtra("action") == "remind") { intent.removeExtra("action"); DeptRemind.open(this, tk) { load() } }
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
        head.removeAllViews(); body.removeAllViews()
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Style.back(this) { finish() }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(6) })
        top.addView(text(21f, true).apply { this.text = tk.name }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(TextView(this).apply {
            text = "⋮"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(Style.T.text)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Style.T.soft) }
            setOnClickListener { more(tk) }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        head.addView(top)
        phoneLine(tk)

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
        chips.addView(chip("＋ משימה", color = Style.T.accent) { FollowUps.edit(this, tk.id, tk.name) { load() } })
        chips.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        chips.addView(text(12f, color = Style.T.muted).apply { this.text = tk.srcs.joinToString(" + ") { Export.srcName(it) } })
        head.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })

        if (tk.summary.isNotBlank()) body.addView(text(14f, color = Style.T.sub).apply { this.text = tk.summary; setPadding(0, dp(2), 0, dp(4)) })
        showNow(tk)
        showJournal()
        if (tk.prev.isNotEmpty()) body.addView(note("↩ הייתה לו פנייה קודמת" + (if (tk.prevAbout.isNotBlank()) " בנושא: " + tk.prevAbout else "") + ". לחיצה פותחת אותה.").apply {
            setTextColor(Style.T.accent)
            setOnClickListener { startActivity(android.content.Intent(this@TicketActivity, TicketActivity::class.java).putExtra("id", tk.prev)) }
        })
        for (f in follow.filter { !it.done }.sortedBy { if (it.at > 0) it.at else Long.MAX_VALUE }) body.addView(note("📌 " + f.text + (if (f.at > 0) " · " + FollowUps.whenText(f.at) else "")).apply {
            setOnClickListener { FollowUps.edit(this@TicketActivity, tk.id, tk.name, f) { load() } }
        })
        for (mt in meets) body.addView(note("📅 פגישה: " + mt.title + " · " + Meetings.day(mt) + " " + Meetings.time(mt)))
        if (tk.hazard.isNotEmpty()) body.addView(note("🔗 ${Hazard.titleOf(this, tk.hazard)}: מפגע משותף עם פניות נוספות. לחיצה מציגה אותן.").apply { setTextColor(Style.T.accent)
            setOnClickListener { Thread { val every = Fs.tickets(this@TicketActivity) ?: emptyList(); ui.post { HazardDialog.open(this@TicketActivity, tk.hazard, every) { load() } } }.start() } })
        twin(tk)
        if (tk.archived) body.addView(note("🗄 הפנייה בארכיון. אפשר להחזיר אותה מהתפריט ⋮."))
        if (tk.aliases.isNotEmpty()) body.addView(note("גם בשם: " + tk.aliases.joinToString(", ") + ". הכול בפנייה אחת."))
        Auto.last(this, tk.id)?.takeIf { it.to.optString("status") == tk.status }?.let { m ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Style.T.soft) }
            }
            row.addView(text(14f).apply { this.text = "🔁 " + m.label })
            val links = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            links.addView(link("החזרה") { Thread { val ok = Auto.back(this, tk.id); ui.post { Toast.makeText(this, if (ok) "הוחזר למה שהיה" else "לא הצלחתי להחזיר. נסה שוב.", Toast.LENGTH_SHORT).show(); load() } }.start() })
            if (m.dept) links.addView(link("מחלקה אחרת") { Dialogs.classify(this, tk) { load() } })
            links.addView(link("בסדר, להסתיר") { Auto.forget(this, tk.id); load() })
            row.addView(links)
            body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(4) })
        }
        if (tk.solved && tk.status != "closed") {
            val ask = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setStroke(dp(1), Style.T.accent) }
            }
            ask.addView(text(14f).apply { this.text = "נראה שהטיפול הסתיים. לסגור?" }, LinearLayout.LayoutParams(0, -2, 1f))
            ask.addView(Button(this).apply { this.text = "לסגור"; setOnClickListener { setStatus("closed", "נסגרה אחרי שהטיפול הסתיים") } })
            ask.addView(Button(this).apply { this.text = "עוד לא"; setOnClickListener { Thread { Auto.hideNote(this@TicketActivity, tk.id); Fs.updateTicket(this@TicketActivity, tk.id, mapOf("solved" to false)); ui.post { load() } }.start() } })
            body.addView(ask, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4); bottomMargin = dp(4) })
        }

        Style.paint(body, resources.displayMetrics.density)
        Style.paint(head, resources.displayMetrics.density)
    }

    /** The number, always on the ticket: a tap copies it. A number that is not in the contacts can be added to them; a missing one can be typed. */
    private fun phoneLine(tk: Fs.Ticket) {
        val phone = Wa.phoneFor(this, tk)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(46), dp(2), 0, 0) }
        row.addView(text(14f, color = Style.T.muted).apply {
            this.text = if (phone.isBlank()) "חסר מספר טלפון" else "\u2066" + phone.trim() + "\u2069"
            if (phone.isNotBlank()) setOnClickListener { Wa.copy(this@TicketActivity, phone.trim()); Toast.makeText(this@TicketActivity, "המספר הועתק", Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        if (phone.isBlank()) row.addView(chip("＋ הוספת מספר", color = Style.T.accent) { Dialogs.phone(this, tk) { load() } })
        else if (Who.nameOf(this, phone).isEmpty()) row.addView(chip("הוספה לאנשי קשר", color = Style.T.accent) { addContact(tk, phone) })
        head.addView(row)
    }

    private fun addContact(tk: Fs.Ticket, phone: String) {
        // without this permission the app can't see the name that is saved, so it asks for it first
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            pendingDo = { pickContact(tk, phone) }
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 9); return
        }
        pickContact(tk, phone)
    }
    private fun pickContact(tk: Fs.Ticket, phone: String) {
        AlertDialog.Builder(this, Style.dialogTheme()).setTitle("הוספה לאנשי קשר")
            .setItems(arrayOf("איש קשר חדש", "להוסיף לאיש קשר קיים")) { _, i -> Who.add(this, phone, tk.name, i == 1) }
            .setNegativeButton("ביטול", null).show()
    }

    /** Another open ticket with the same number: offered for joining, never joined alone. */
    private fun twin(tk: Fs.Ticket) {
        val o = twins.firstOrNull() ?: return
        body.addView(note("👥 יש עוד פנייה פתוחה עם אותו מספר: ${o.name}. לחיצה מאחדת אותן.").apply {
            setTextColor(Style.T.accent)
            setOnClickListener { AlertDialog.Builder(this@TicketActivity, Style.dialogTheme()).setTitle("לאחד את הפניות?")
                .setMessage("כל מה שבפנייה של ${o.name} יעבור לפנייה הזאת.")
                .setPositiveButton("לאחד") { _, _ -> Thread {
                    val snap = Undo.takeMerge(this@TicketActivity, o.id, tk.id); val ok = Fs.merge(this@TicketActivity, o, tk)
                    ui.post { if (ok) Undo.offer(this@TicketActivity, "הפניות אוחדו", snap) { load() } else Toast.makeText(this@TicketActivity, "לא הצלחתי לאחד. נסה שוב.", Toast.LENGTH_LONG).show(); load() }
                }.start() }.setNegativeButton("ביטול", null).show() }
        })
    }
    private var twins: List<Fs.Ticket> = emptyList()

    private fun note(s: String) = text(13f).apply {
        this.text = s; setPadding(dp(10), dp(6), dp(10), dp(6))
        background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Style.T.soft) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
    }

    private fun more(tk: Fs.Ticket) {
        val items = arrayOf("משימה חדשה בפנייה", "💡 מה לעשות (הצעות)", "פתיחת הצ'אט", "פתיחת המייל", "טיוטת תשובה", "הערה", "תזכורת", "שינוי סטטוס",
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
            val steps = Ai.nextSteps(this, tk.name, tk.summary, Enricher.texts(this, msgs, tk.name))
            ui.post {
                if (steps.isEmpty()) { Toast.makeText(this, "לא הצלחתי להציע כרגע. נסה שוב עוד רגע.", Toast.LENGTH_LONG).show(); return@post }
                AlertDialog.Builder(this, Style.dialogTheme()).setTitle("מה לעשות? לחיצה הופכת למשימה")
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
            ui.post { if (ok) Dialogs.howClosed(this, tk) { Undo.offer(this, "סומנה כטופל", snap) { load() }; load() } else Toast.makeText(this, "לא נשמר", Toast.LENGTH_SHORT).show() }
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
        Wa.phoneFor(this, tk).let { if (it.isNotBlank()) { then(it); return } }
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
        if (requestCode == 9 && grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) Toast.makeText(this, "בלי הרשאה לאנשי הקשר אי אפשר לראות איך המספר שמור", Toast.LENGTH_LONG).show()
        val p = if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) Wa.phoneOf(this, tk.name) else ""
        if (p.isNotBlank()) Thread { Fs.updateTicket(this, tk.id, mapOf("phone" to p)) }.start()
        f(p)
    }

    private fun openChat(textToType: String) {
        val tk = t ?: return
        withPhone { p -> Wa.open(this, p, textToType, business = tk.business, name = tk.name) }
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
        // notes, missed calls and recorded calls are in the journal
        val talk = m.filter { it.source !in setOf(Fs.LOG, "הערה", "שיחה", "שיחה מוקלטת") }
        val title = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14), 0, 0) }
        title.addView(text(15f, true).apply { this.text = if (talk.isEmpty()) "אין הודעות כתובות בפנייה" else "השיחה · ${talk.size}" }, LinearLayout.LayoutParams(0, -2, 1f))
        if (talk.size > 5) title.addView(text(13f, true, Style.T.accent).apply { this.text = "להודעה האחרונה ↓"; setPadding(dp(8), dp(4), 0, dp(4)); setOnClickListener { scroll.fullScroll(View.FOCUS_DOWN) } })
        list.addView(title)
        var lastDay = ""
        for (x in talk) {
            val day = Export.local(x.at, "dd/MM/yyyy")
            if (day != lastDay) {
                lastDay = day
                list.addView(text(12f, color = Style.T.muted).apply { this.text = day; gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(4)) }, LinearLayout.LayoutParams(-1, -2))
            }
            val mine = Profile.isMe(this, x.sender)
            val bubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(if (mine) Style.T.mine else Style.T.surface) }
            }
            // in a mail conversation someone else can write too
            if (x.kind == "dept" || x.kind == "other" || x.kind == BotIn.KIND) bubble.addView(text(12f, true, Style.T.accent).apply { this.text = x.sender + (if (x.kind == "dept") " (מחלקה)" else "") })
            bubble.addView(text(15f).apply { this.text = x.text })
            bubble.addView(text(10f, color = Style.T.muted).apply { this.text = Export.local(x.at, "HH:mm") + (if (x.source.isNotEmpty()) " · ${x.source}" else "") })
            if (!mine && Words.isVoice(x.text)) bubble.addView(again(x.id) { Later.retryVoice(applicationContext, x.id, x.sender, x.text, pkgOf(x.source), Archive.millis(x.at)) })
            list.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
                bottomMargin = dp(4)
                // in a right-to-left screen, START is the right side
                gravity = if (mine) Gravity.END else Gravity.START
                if (mine) marginStart = dp(40) else marginEnd = dp(40)
            })
        }
    }

    // ---------- "מצב עכשיו" and the journal ----------

    private fun card(line: Int, w: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(13), dp(10), dp(13), dp(10))
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Style.T.surface); setStroke(dp(w), line) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    }
    private fun link(s: String, f: () -> Unit) = text(13f, true, Style.T.accent).apply { text = s; setPadding(dp(4), dp(3), dp(4), dp(3)); setOnClickListener { f() } }

    /** Who wrote it: the AI, or the user (then the AI leaves it alone). */
    private fun tag(edited: Boolean) = text(11.5f, color = if (edited) (if (Style.T.dark) 0xFFA9DDB4.toInt() else 0xFF22633A.toInt()) else (if (Style.T.dark) 0xFFAFC6F2.toInt() else 0xFF2A4580.toInt())).apply {
        text = if (edited) "נערך על ידך" else "נכתב על ידי ג'מיני"; setPadding(dp(7), dp(2), dp(7), dp(2))
        background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(if (edited) (if (Style.T.dark) 0xFF1E3325.toInt() else 0xFFE1EEE2.toInt()) else (if (Style.T.dark) 0xFF1F2A40.toInt() else 0xFFE6EBF6.toInt())) }
    }

    private fun dayName(at: Long): String {
        val f = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.US)
        val d = f.format(java.util.Date(at)); val cal = java.util.Calendar.getInstance()
        if (d == f.format(cal.time)) return "היום"
        cal.add(java.util.Calendar.DAY_OF_MONTH, -1)
        return if (d == f.format(cal.time)) "אתמול" else d
    }
    private fun clock(at: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(at))

    private fun ask(title: String, now: String, save: (String) -> Unit) {
        val e = android.widget.EditText(this).apply { setText(now); textDirection = View.TEXT_DIRECTION_RTL; minLines = 2; gravity = Gravity.TOP or Gravity.START }
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); layoutDirection = View.LAYOUT_DIRECTION_RTL; addView(e) }
        AlertDialog.Builder(this, Style.dialogTheme()).setTitle(title).setView(f)
            .setPositiveButton("שמירה") { _, _ -> val s = e.text.toString().trim(); if (s.isNotEmpty() && s != now) save(s) }
            .setNegativeButton("ביטול", null).show()
        Style.paint(f, resources.displayMetrics.density)
    }
    private fun saved(ok: Boolean) { if (!ok) Toast.makeText(this, "לא נשמר, אין חיבור", Toast.LENGTH_SHORT).show(); load() }

    private fun showNow(tk: Fs.Ticket) {
        val c = card(Style.T.accent, 2)
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(13.5f, true, Style.T.accent).apply { text = "מצב עכשיו" }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(link("✎ עריכה") { ask("מצב עכשיו", tk.now) { s ->
            Thread { val ok = Fs.updateTicket(this, tk.id, mapOf("now" to s, "nowAt" to System.currentTimeMillis(), "nowManual" to true)); if (ok) Journal.nowDone(this, tk.id); ui.post { saved(ok) } }.start() } })
        c.addView(top)
        val waits = Journal.waiting(this, tk.id)
        if (tk.now.isBlank()) c.addView(text(14f, color = Style.T.muted).apply {
            text = if (!Ai.anyKey(this@TicketActivity)) "עוד לא נכתב. אפשר לכתוב לבד, או להוסיף מפתח Gemini בהגדרות." else if (waits) "ג'מיני כותב עכשיו..." else "עוד לא נכתב. אפשר לכתוב לבד." })
        else {
            c.addView(text(16f).apply { text = tk.now; setPadding(0, dp(2), 0, dp(4)) })
            val meta = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            meta.addView(tag(tk.nowManual))
            meta.addView(text(12f, color = Style.T.muted).apply { text = "  " + dayName(tk.nowAt) + " " + clock(tk.nowAt) + (if (tk.nowManual) " · ג'מיני לא ישנה את זה" else if (waits) " · מתעדכן בקרוב" else "") })
            c.addView(meta)
            if (tk.nowManual) c.addView(link("↻ להחזיר לעדכון אוטומטי") {
                Thread { val ok = Fs.updateTicket(this, tk.id, mapOf("nowManual" to false)); if (ok) Journal.want(this, tk.id); ui.post { wasWaiting = ok; saved(ok) } }.start() })
        }
        body.addView(c)
    }

    private fun showJournal() {
        val entries = Journal.entries(all).asReversed()
        if (entries.isEmpty()) return
        val c = card(Style.T.border, 1)
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setOnClickListener { flip() } }
        top.addView(text(15f, true).apply { text = "יומן טיפול" }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(link(if (openJournal) "סגירת ההיסטוריה ▴" else "כל ההיסטוריה (${entries.size}) ▾") { flip() })
        c.addView(top)
        if (!openJournal) c.addView(entry(entries[0], false).apply { setOnClickListener { flip() } })
        else {
            var day = ""
            for (e in entries) {
                val d = Export.local(iso(e.at), "dd/MM/yyyy")
                if (d != day) { day = d; val n = dayName(e.at)
                    c.addView(text(12f, color = Style.T.muted).apply { text = if (n == d) d else "$n · $d"; gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(2)) }, LinearLayout.LayoutParams(-1, -2)) }
                c.addView(View(this).apply { setBackgroundColor(Style.T.border) }, LinearLayout.LayoutParams(-1, dp(1)))
                c.addView(entry(e, true))
            }
        }
        body.addView(c)
    }
    private fun flip() { openJournal = !openJournal; t?.let { showHead(it) } }
    private fun iso(at: Long) = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(at))

    private fun entry(e: Journal.Entry, full: Boolean): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(8)) }
        row.addView(text(17f, color = Style.T.text).apply { text = e.icon; gravity = Gravity.CENTER_HORIZONTAL }, LinearLayout.LayoutParams(dp(28), -2).apply { marginEnd = dp(6) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(15f).apply { text = e.text; if (!full) { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END } })
        val m = e.msg
        if (m != null) {
            val links = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            CallRecs.split(m.text).second?.let { rec -> links.addView(link("▶ הקלטה") { CallRecs.play(this, rec) }) }
            val brief = CallRecs.brief(m.text)
            if ("סיכום: " in brief) links.addView(link("סיכום") { read("סיכום השיחה", brief.substringAfter("סיכום: ")) })
            CallRecs.transcript(m.text).takeIf { it.isNotEmpty() }?.let { x -> links.addView(link("תמלול מלא") { read("תמלול השיחה", x) }) }
            col.addView(links)
            if ("סיכום: " in brief || CallRecs.transcript(m.text).isNotEmpty()) col.addView(link("✎ הסיכום לא מדויק?") { mend(m) })
            if (CallRecs.split(m.text).second != null) col.addView(again(m.id) { Later.retryCall(applicationContext, m) })
        }
        val meta = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        meta.addView(text(12f, color = Style.T.muted).apply { text = (if (full) "" else dayName(e.at) + " ") + clock(e.at) + "  " })
        if (e.ai && full) meta.addView(tag(e.edited))
        col.addView(meta)
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (e.ai && full) row.addView(link("✎") { ask("עריכת השורה", e.text) { s -> Thread { val ok = Journal.reword(this, id, e, s); ui.post { saved(ok) } }.start() } }.apply { contentDescription = "עריכת השורה"; setPadding(dp(12), dp(4), dp(4), dp(12)) })
        return row
    }

    /** "תמלל שנית", and next to it what happens with this recording now. The line changes by itself. */
    private fun again(msg: String, f: () -> Unit): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val line = text(12f, color = Style.T.muted).apply { text = Later.state(applicationContext, msg); visibility = if (text.isEmpty()) View.GONE else View.VISIBLE; setPadding(0, 0, 0, dp(4)) }
        row.addView(link("↻ תמלל שנית") { if (!line.text.startsWith("מתמלל")) { line.text = "מתמלל..."; line.visibility = View.VISIBLE; Thread { f() }.start() } })
        row.addView(line)
        return row
    }

    /** A call's summary that is not right: the user's own words, or written again from the full transcript. The ticket's summary follows. */
    private fun mend(m: Fs.Line) {
        val words = CallRecs.transcript(m.text)
        fun hand() = ask("תיקון סיכום השיחה", CallRecs.brief(m.text).substringAfter("סיכום: ", "").trim()) { s ->
            Thread { val ok = Fs.replaceText(this, m.id, CallRecs.mended(m.text, s)) == 1; if (ok) Later.drop(applicationContext, m.id); ui.post { saved(ok) } }.start() }
        if (words.isEmpty()) { hand(); return }
        AlertDialog.Builder(this, Style.dialogTheme()).setTitle("הסיכום לא מדויק").setItems(arrayOf("לתקן את הסיכום בעצמי", "לכתוב סיכום חדש מהתמלול", "לקרוא את התמלול המלא")) { _, k ->
            when (k) { 0 -> hand(); 1 -> { Toast.makeText(this, "כותב סיכום חדש...", Toast.LENGTH_SHORT).show(); Thread { Later.retryBrief(applicationContext, m) }.start() }; else -> read("תמלול השיחה", words) }
        }.setNegativeButton("ביטול", null).show()
    }

    private fun pkgOf(source: String) = listOf("com.whatsapp.w4b", "com.whatsapp").firstOrNull { Fs.labelOf(it) == source } ?: "com.whatsapp.w4b"

    /** Draws the ticket again when something happened with a recording. */
    private val recs = object : Runnable { override fun run() {
        if (!running) return
        val r = Later.rev.get(); if (r != seenRev) { seenRev = r; load() }
        ui.postDelayed(this, 1_500)
    } }
    private var seenRev = -1

    private fun read(title: String, s: String) {
        AlertDialog.Builder(this, Style.dialogTheme()).setTitle(title).setMessage(s).setPositiveButton("סגירה", null).show()
            .findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }
}
