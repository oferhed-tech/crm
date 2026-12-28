package com.oferhed.crmnew

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** The windows of a shared hazard: confirming a suggestion, one update for all, and an answer to each resident. */
object HazardDialog {
    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()
    private fun box(a: Activity) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL; setPadding(dp(a, 20), dp(a, 8), dp(a, 20), dp(a, 8)) }
    private fun words(a: Activity, s: String, color: Int = Style.T.text, size: Float = 14.5f, click: (() -> Unit)? = null) = TextView(a).apply {
        text = s; textSize = size; setTextColor(color); textDirection = View.TEXT_DIRECTION_RTL; setPadding(0, dp(a, 6), 0, dp(a, 6)); if (click != null) setOnClickListener { click() } }
    private fun about(t: Fs.Ticket) = t.name + ": " + (t.summary.takeIf { it.isNotBlank() && it != "-" } ?: t.lastText).take(80)
    private fun ticket(a: Activity, t: Fs.Ticket) = a.startActivity(Intent(a, TicketActivity::class.java).putExtra("id", t.id))
    private fun toast(a: Activity, s: String) = Toast.makeText(a, s, Toast.LENGTH_LONG).show()
    private fun failed(l: List<Fs.Ticket>) = "לא נשמר אצל: " + l.joinToString(", ") { it.name } + ". אפשר לנסות שוב."

    /** A suggestion: the user marks who really belongs. Those he leaves out are not offered with the others again. */
    fun suggest(a: Activity, g: Hazard.Group, done: () -> Unit) {
        val f = box(a)
        f.addView(words(a, "נראה שאלה דיווחים על אותו דבר: ${g.title}. מסמנים רק את מי ששייך. הפניות נשארות נפרדות, ואף תושב לא רואה פרטים של אחר.", Style.T.muted, 13f))
        if (g.noStreet) f.addView(words(a, "לא בכל הפניות כתוב רחוב, כדאי לבדוק.", Style.T.warn, 13f))
        val marks = g.fresh.map { t -> t to CheckBox(a).apply { text = about(t); isChecked = true; textDirection = View.TEXT_DIRECTION_RTL; setTextColor(Style.T.text) } }
        if (g.hazard.isNotEmpty()) g.tickets.filter { it.hazard.isNotEmpty() }.forEach { f.addView(words(a, "✓ " + about(it))) }
        for ((t, m) in marks) { f.addView(m); f.addView(words(a, "לפתוח את הפנייה", Style.T.accent, 12.5f) { ticket(a, t) }) }
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("אותו מפגע?").setView(ScrollView(a).apply { addView(f) })
            .setPositiveButton("כן, המסומנות") { _, _ ->
                val yes = marks.filter { it.second.isChecked }.map { it.first }; val no = marks.filter { !it.second.isChecked }.map { it.first }
                val old = g.tickets.filter { it.hazard.isNotEmpty() }
                if (yes.isEmpty() || (old.isEmpty() && yes.size < 2)) { toast(a, "צריך לסמן לפחות שתי פניות"); return@setPositiveButton }
                Thread {
                    if (no.isNotEmpty()) Hazard.refuse(a, no.map { it.id }, (yes + old).map { it.id })
                    val bad = Hazard.confirm(a, yes, g.title, g.hazard)
                    a.runOnUiThread { toast(a, if (bad.isEmpty()) "קושרו למפגע אחד" else failed(bad)); done() }
                }.start()
            }
            .setNeutralButton("לא קשורות") { _, _ -> Thread { Hazard.refuse(a, g.fresh.map { it.id }, g.tickets.map { it.id }); a.runOnUiThread { done() } }.start() }
            .setNegativeButton("ביטול", null).show()
    }

    /** A confirmed hazard. [all]: every ticket, to add one by hand. */
    fun open(a: Activity, h: String, all: List<Fs.Ticket>, done: () -> Unit) {
        val l = all.filter { it.hazard == h && it.status != "closed" && !it.archived }
        if (l.isEmpty()) { toast(a, "אין פניות פתוחות במפגע הזה"); return }
        val f = box(a); var dlg: AlertDialog? = null
        fun go(x: () -> Unit) { dlg?.dismiss(); x() }
        for (t in l) {
            f.addView(words(a, about(t) + " · " + (Fs.ONE[t.status] ?: "")) { ticket(a, t) })
            f.addView(words(a, "להפריד מהמפגע", Style.T.accent, 12.5f) { go { Thread { val ok = Hazard.leave(a, t); if (ok) Hazard.refuse(a, listOf(t.id), l.map { it.id })
                a.runOnUiThread { toast(a, if (ok) "${t.name} הופרד" else "לא נשמר, אין חיבור"); done() } }.start() } })
        }
        f.addView(words(a, "＋ הוספת פנייה למפגע", Style.T.accent) { go { add(a, h, all, done) } })
        dlg = AlertDialog.Builder(a, Style.dialogTheme()).setTitle(Hazard.titleOf(a, h) + " · ${l.size}").setView(ScrollView(a).apply { addView(f) })
            .setPositiveButton("עדכון לכולם") { _, _ -> change(a, l, done) }.setNeutralButton("תשובה לכל תושב") { _, _ -> answer(a, l, h) }.setNegativeButton("סגירה", null).show()
    }

    private fun add(a: Activity, h: String, all: List<Fs.Ticket>, done: () -> Unit) {
        val l = all.filter { it.hazard != h && it.status != "closed" && !it.archived }.sortedByDescending { it.updated }
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("איזו פנייה להוסיף?").setItems(l.map { about(it) }.toTypedArray()) { _, i ->
            Thread { val bad = Hazard.confirm(a, listOf(l[i]), Hazard.titleOf(a, h), h); a.runOnUiThread { toast(a, if (bad.isEmpty()) "נוספה" else failed(bad)); done() } }.start()
        }.setNegativeButton("ביטול", null).show()
    }

    private fun change(a: Activity, l: List<Fs.Ticket>, done: () -> Unit) {
        val items = Fs.STATUSES.filter { it.first != "closed" && it.first != "dept" }.map { "סטטוס: ${Fs.ONE[it.first]}" to it.first } + listOf("הועבר למחלקה" to "dept", "הערה לכולן" to "note", "סגירת כולן" to "closed")
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("עדכון ל-${l.size} פניות").setItems(items.map { it.first }.toTypedArray()) { _, i ->
            when (val k = items[i].second) {
                "note" -> note(a, l, done)
                "dept" -> Thread { val d = Fs.depts(a) ?: emptyList(); a.runOnUiThread { dept(a, l, d, done) } }.start()
                "closed" -> AlertDialog.Builder(a, Style.dialogTheme()).setTitle("לסגור ${l.size} פניות?").setMessage(l.joinToString("\n") { it.name })
                    .setPositiveButton("סגירה") { _, _ -> run(a, l, mapOf("status" to "closed", "solved" to false, "note" to "סומנה כטופל, מפגע משותף"), "", "", "נסגרו ${l.size} פניות", done) }.setNegativeButton("ביטול", null).show()
                else -> run(a, l, mapOf("status" to k, "note" to "שינית לכל הפניות של המפגע"), "", "מפגע משותף, הפנייה ${Fs.ONE[k]}", "${l.size} פניות עברו ל\"${Fs.ONE[k]}\"", done)
            }
        }.setNegativeButton("ביטול", null).show()
    }

    private fun note(a: Activity, l: List<Fs.Ticket>, done: () -> Unit) {
        val e = EditText(a).apply { hint = "מה לרשום בכל הפניות?"; minLines = 2; textDirection = View.TEXT_DIRECTION_RTL; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("הערה לכולן").setView(box(a).apply { addView(e) }).setPositiveButton("שמירה") { _, _ ->
            val s = e.text.toString().trim(); if (s.isNotEmpty()) run(a, l, emptyMap(), s, s, "ההערה נרשמה ב-${l.size} פניות", done) }.setNegativeButton("ביטול", null).show()
    }

    private fun dept(a: Activity, l: List<Fs.Ticket>, d: List<Fs.Dept>, done: () -> Unit) {
        val names = d.map { x -> val top = d.firstOrNull { it.id == x.parent }; Triple(top?.name ?: x.name, if (top == null) "" else x.name, x) }
        if (names.isEmpty()) { toast(a, "אין מחלקות, או שאין חיבור"); return }
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("לאיזו מחלקה הועבר?").setItems(names.map { it.first + (if (it.second.isEmpty()) "" else " · " + it.second) }.toTypedArray()) { _, i ->
            val (div, dep, x) = names[i]; val n = div + (if (dep.isEmpty()) "" else " · $dep")
            run(a, l, mapOf("status" to "dept", "div" to div, "dep" to dep, "divManual" to true, "note" to "הועברה ל$n", "deptAt" to System.currentTimeMillis(), "deptId" to x.id, "deptName" to x.name, "deptWho" to "", "deptPhone" to ""),
                "", "מפגע משותף, הועבר ל$n", "${l.size} פניות סומנו אצל $n", done)
        }.setNegativeButton("ביטול", null).show()
    }

    private fun run(a: Activity, l: List<Fs.Ticket>, v: Map<String, Any>, note: String, now: String, label: String, done: () -> Unit) {
        Thread {
            val r = Hazard.update(a.applicationContext, l, v, note, now)
            a.runOnUiThread {
                if (r.failed.isNotEmpty()) AlertDialog.Builder(a, Style.dialogTheme()).setMessage(failed(r.failed)).setPositiveButton("לנסות שוב") { _, _ -> run(a, r.failed, v, note, now, label, done) }.setNegativeButton("סגירה", null).show()
                if (r.failed.size < l.size) Undo.offer(a, label, Undo.Snap(emptyList(), own = r.undo)) { done() }
                done()
            }
        }.start()
    }

    /** One wording for all, without anyone's name; the phone puts in each first name. WhatsApp opens for one resident at a time, and the user presses Send. */
    private fun answer(a: Activity, l: List<Fs.Ticket>, h: String) {
        val f = box(a)
        val text = EditText(a).apply { hint = "כותב טיוטה..."; minLines = 4; gravity = Gravity.TOP or Gravity.START; textDirection = View.TEXT_DIRECTION_RTL; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        f.addView(words(a, "במקום ${Hazard.WHO} ייכנס השם הפרטי של כל תושב. שום דבר לא יוצא בלי שתלחץ שלח בוואטסאפ.", Style.T.muted, 13f)); f.addView(text)
        for (t in l) {
            val phone = Wa.phoneFor(a, t)
            f.addView(if (phone.isEmpty()) words(a, "${t.name}: אין מספר טלפון", Style.T.muted) else words(a, "לפתוח בוואטסאפ: ${t.name}", Style.T.accent) {
                val s = Hazard.wordsFor(text.text.toString(), t); Hazard.opened(a, t, s); Wa.open(a, phone, s, business = t.business, name = t.name) })
        }
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("תשובה לכל תושב").setView(ScrollView(a).apply { addView(f) }).setPositiveButton("סיום", null).show()
        Thread { val d = if (Ai.anyKey(a)) Ai.sharedDraft(a, Hazard.titleOf(a, h), l.map { it.summary.ifBlank { it.lastText } }) else null
            a.runOnUiThread { if (text.text.isEmpty()) text.setText(d ?: Hazard.READY) } }.start()
    }
}
