package com.oferhed.crmnew

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Dialogs shared by the list and the ticket screen. Nothing in them sends anything by itself. */
object Dialogs {
    private val ui = Handler(Looper.getMainLooper())

    /** After "טופל": how it was closed and what happened, in one window. Both are optional; they go to the journal. */
    fun howClosed(a: Activity, t: Fs.Ticket, done: () -> Unit) {
        val items = listOf("נפתר", "הופנה", "לא רלוונטי")
        val f = box(a)
        val group = android.widget.RadioGroup(a).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        items.forEachIndexed { i, l -> group.addView(android.widget.RadioButton(a).apply {
            id = i + 1; text = l; textSize = 16f; setTextColor(Style.T.text); setPadding(dp(a, 8), dp(a, 8), dp(a, 8), dp(a, 8))
            buttonTintList = android.content.res.ColorStateList.valueOf(Style.T.accent)
        }, android.widget.RadioGroup.LayoutParams(-1, -2)) }
        val what = EditText(a).apply {
            textDirection = View.TEXT_DIRECTION_RTL; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; maxLines = 4
        }
        f.addView(group); f.addView(label(a, "מה קרה? (לא חובה)")); f.addView(what)
        Style.paint(what, a.resources.displayMetrics.density)
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("טופל. איך נסגר?").setView(ScrollView(a).apply { addView(f) })
            .setPositiveButton("שמירה") { _, _ ->
                val how = items.getOrNull(group.checkedRadioButtonId - 1) ?: ""
                val txt = what.text.toString().trim()
                if (how.isEmpty() && txt.isEmpty()) { done(); return@setPositiveButton }
                Thread {
                    val line = if (how.isEmpty()) "נסגרה: $txt" else "איך נסגר: $how" + (if (txt.isEmpty()) "" else ". $txt")
                    val ok = (how.isEmpty() || Fs.updateTicket(a, t.id, mapOf("closeReason" to how))) and Fs.addNote(a, t.id, line)
                    ui.post { if (!ok) Toast.makeText(a, "הפנייה נסגרה, אבל הסיבה לא נשמרה. אין חיבור.", Toast.LENGTH_LONG).show(); done() }
                }.start()
            }
            .setNegativeButton("דלג") { _, _ -> done() }
            .setOnCancelListener { done() }.show()
    }
    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()
    private fun hhmm() = SimpleDateFormat("HH:mm", Locale.US).format(Date())

    private fun box(a: Activity) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(a, 20), dp(a, 8), dp(a, 20), 0)
        layoutDirection = View.LAYOUT_DIRECTION_RTL
    }

    private fun label(a: Activity, t: String) = TextView(a).apply {
        text = t; textSize = 12f; setTextColor(Style.T.muted); setPadding(0, dp(a, 8), 0, 0); textDirection = View.TEXT_DIRECTION_RTL
    }

    private fun spinner(a: Activity, items: List<String>, pick: Int, onPick: (Int) -> Unit) = Spinner(a).apply {
        adapter = ArrayAdapter(a, android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(pick.coerceIn(0, maxOf(0, items.size - 1)))
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onPick(pos)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    /** "אגף · מחלקה" for every place a ticket can belong to. */
    fun places(d: List<Fs.Dept>): List<Pair<String, String>> {
        val ids = d.map { it.id }.toSet()
        val out = ArrayList<Pair<String, String>>()
        for (top in d.filter { it.parent.isEmpty() || it.parent !in ids }) {
            val kids = d.filter { it.parent == top.id }
            if (kids.isEmpty()) out.add(top.name to "") else kids.forEach { out.add(top.name to it.name) }
        }
        return out
    }

    /** Pick the division and department by hand. Gemini will not change it after that. */
    fun classify(a: Activity, t: Fs.Ticket, done: () -> Unit) {
        Thread {
            val d = Fs.depts(a) ?: emptyList()
            ui.post {
                val opts = places(d)
                if (opts.isEmpty()) { Toast.makeText(a, "אין עדיין מחלקות. אפשר להוסיף בלשונית מחלקות.", Toast.LENGTH_LONG).show(); return@post }
                val names = opts.map { if (it.second.isEmpty()) it.first else "${it.first} · ${it.second}" }.toTypedArray()
                AlertDialog.Builder(a, Style.dialogTheme()).setTitle("לאיזו מחלקה?")
                    .setItems(names) { _, i ->
                        Thread {
                            val snap = Undo.take(a, t.id)
                            val ok = Fs.updateTicket(a, t.id, mapOf("div" to opts[i].first, "dep" to opts[i].second, "divManual" to true))
                            val what = t.summary.takeIf { it.isNotBlank() && it != "-" } ?: t.lastText
                            // the correction teaches the AI where such a request belongs
                            if (ok && (opts[i].first != t.div || opts[i].second != t.dep)) Ai.learn(a, "dept", what, t.name, names[i])
                            ui.post { if (ok) { Undo.offer(a, "המחלקה שונתה", snap, { Ai.unlearn(a, "dept", what, t.name) }) { done() }; done() } else Toast.makeText(a, "לא נשמר", Toast.LENGTH_SHORT).show() }
                        }.start()
                    }.setNegativeButton("ביטול", null).show()
            }
        }.start()
    }

    /** Transfer to a department: a short note is ready, WhatsApp opens to the contact, the user presses Send. */
    fun transfer(a: Activity, t: Fs.Ticket, preDept: String = "", done: () -> Unit) {
        Thread {
            val d = Fs.depts(a) ?: emptyList()
            ui.post { transferForm(a, t, d, preDept, done) }
        }.start()
    }

    private fun transferForm(a: Activity, t: Fs.Ticket, d: List<Fs.Dept>, preDept: String, done: () -> Unit) {
        // every department is listed, also one without a contact yet, so the ticket's own department is the one chosen
        val all = d
        val withPeople = all.filter { it.contacts.any { c -> c.second.isNotBlank() } }
        if (withPeople.isEmpty()) {
            Toast.makeText(a, "אין עדיין אנשי קשר עם טלפון במחלקות. אפשר להוסיף במחלקות שבשלוש הנקודות.", Toast.LENGTH_LONG).show(); return
        }
        fun norm(x: String) = WaListener.clean(x).replace("״", "\"").replace("׳", "'").trim()
        val dep = norm(preDept.ifEmpty { t.dep }); val div = norm(t.div)
        val byName = { n: String -> if (n.isEmpty()) null else all.firstOrNull { norm(it.name) == n } }
        val divRec = byName(div)
        val found = byName(dep)
            ?: all.firstOrNull { dep.isNotEmpty() && divRec != null && it.parent == divRec.id && norm(it.name).contains(dep) }
            ?: all.firstOrNull { dep.isNotEmpty() && norm(it.name).contains(dep) }
            ?: divRec?.let { dv -> all.firstOrNull { it.parent == dv.id && it.contacts.any { c -> c.second.isNotBlank() } } ?: dv }
        var dept = found ?: withPeople[0]
        var person = 0
        val form = box(a)
        val msg = EditText(a).apply {
            setText("שלום, פנייה מתושב: " + t.summary.ifBlank { t.lastText.take(300) } + "\nאשמח לטיפולכם ולעדכון. תודה")
            minLines = 4; gravity = Gravity.TOP or Gravity.START; textDirection = View.TEXT_DIRECTION_RTL
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val peopleBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun fillPeople() {
            peopleBox.removeAllViews(); person = 0
            val ppl = dept.contacts.filter { it.second.isNotBlank() }
            if (ppl.isEmpty()) peopleBox.addView(TextView(a).apply { text = "למחלקה הזו אין עדיין איש קשר עם טלפון. מוסיפים במחלקות שבשלוש הנקודות."; textSize = 13f; setTextColor(Style.T.text) })
            else peopleBox.addView(spinner(a, ppl.map { "${it.first} · ${it.second}" }, 0) { person = it })
        }
        form.addView(label(a, "מחלקה"))
        if (found == null) form.addView(TextView(a).apply { text = "לא מצאתי את המחלקה של הפנייה (${t.dep.ifEmpty { t.div }.ifEmpty { "בלי מחלקה" }}). בחר מהרשימה."; textSize = 12.5f; setTextColor(Style.T.muted) })
        form.addView(spinner(a, all.map { if (it.contacts.any { c -> c.second.isNotBlank() }) it.name else it.name + " (אין איש קשר)" }, all.indexOf(dept)) { dept = all[it]; fillPeople() })
        form.addView(label(a, "למי"))
        form.addView(peopleBox)
        fillPeople()
        form.addView(label(a, "ההודעה (אפשר לערוך)"))
        form.addView(msg)
        val hint = TextView(a).apply { textSize = 12f; setTextColor(Style.T.muted); textDirection = View.TEXT_DIRECTION_RTL }
        form.addView(hint)
        if (Ai.anyKey(a)) {
            hint.text = "ג'מיני מנסח סיכום..."
            Thread {
                val m = Fs.ticketMessages(a, t.id)
                val note = if (m != null) Ai.transferNote(a, Enricher.texts(a, m, t.name), dept.name)?.replace("[התושב]", "התושב") else null
                ui.post { if (note != null) msg.setText(note); hint.text = if (note != null) "הסיכום של ג'מיני. אפשר לערוך." else "" }
            }.start()
        }
        val dlg = AlertDialog.Builder(a, Style.dialogTheme()).setTitle("העברה למחלקה")
            .setView(ScrollView(a).apply { addView(form) })
            .setPositiveButton("פתח וואטסאפ") { _, _ ->
                val c = dept.contacts.filter { it.second.isNotBlank() }.getOrNull(person)
                    ?: run { Toast.makeText(a, "אין איש קשר עם טלפון ב${dept.name}. מוסיפים במחלקות שבשלוש הנקודות.", Toast.LENGTH_LONG).show(); return@setPositiveButton }
                Wa.open(a, c.second, msg.text.toString(), business = true)
                Thread {
                    // the WhatsApp to the department has gone out; undo returns only the ticket to how it was
                    Undo.later("הועברה ל${dept.name}", Undo.take(a, t.id))
                    Fs.updateTicket(a, t.id, mapOf("status" to "dept", "note" to "הועברה ל${dept.name} (${c.first}) ב-${hhmm()}",
                        "deptAt" to System.currentTimeMillis(), "deptId" to dept.id, "deptName" to dept.name, "deptWho" to c.first, "deptPhone" to c.second))
                    Fs.addNote(a, t.id, "הועבר ל${dept.name} (${c.first}): ${msg.text.toString().take(500)}")
                    ui.post { done() }
                }.start()
            }
            .setNegativeButton("ביטול", null).create()
        dlg.show()
        Style.paint(form, a.resources.displayMetrics.density)
    }

    /** Gemini writes a reply; the user edits it and WhatsApp opens with it typed in. */
    fun draft(a: Activity, t: Fs.Ticket, phone: String, done: () -> Unit) {
        val form = box(a)
        val text = EditText(a).apply {
            hint = "כותב טיוטה..."; minLines = 4; gravity = Gravity.TOP or Gravity.START; textDirection = View.TEXT_DIRECTION_RTL
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        form.addView(label(a, "שום דבר לא יוצא בלי שתלחץ שלח בוואטסאפ."))
        form.addView(text)
        val first = WaListener.clean(t.name).split(" ").firstOrNull().orEmpty()
        if (!Ai.anyKey(a)) text.setText("שלום $first, קיבלתי את פנייתך ואני מטפל בה. אעדכן בהקדם.")
        else Thread {
            val m = Fs.ticketMessages(a, t.id)
            val d = if (m != null) Ai.draft(a, Enricher.texts(a, m, t.name), first) else null
            ui.post { text.setText(d ?: "שלום $first, קיבלתי את פנייתך ואני מטפל בה. אעדכן בהקדם.") }
        }.start()
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("טיוטת תשובה")
            .setView(form)
            .setPositiveButton("פתח בוואטסאפ") { _, _ ->
                Wa.open(a, phone, text.text.toString(), business = t.business, name = t.name)
                if (t.status == "new") Thread {
                    Fs.updateTicket(a, t.id, mapOf("status" to "work", "note" to "עברה ל\"בטיפול\" כשפתחת תשובה ב-${hhmm()}"))
                    ui.post { done() }
                }.start()
            }
            .setNegativeButton("ביטול", null).show()
        Style.paint(form, a.resources.displayMetrics.density)
    }

    /** A note typed by the user. */
    fun note(a: Activity, t: Fs.Ticket, done: () -> Unit) {
        val e = EditText(a).apply { hint = "מה לרשום"; textDirection = View.TEXT_DIRECTION_RTL; minLines = 2 }
        val f = box(a).apply { addView(e) }
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("הערה").setView(f)
            .setPositiveButton("שמירה") { _, _ ->
                val s = e.text.toString().trim(); if (s.isEmpty()) return@setPositiveButton
                Thread { val ok = Fs.addNote(a, t.id, s); ui.post { if (ok) done() else Toast.makeText(a, "לא נשמר", Toast.LENGTH_SHORT).show() } }.start()
            }.setNegativeButton("ביטול", null).show()
        Style.paint(f, a.resources.displayMetrics.density)
    }

    /** A reminder: "מחר ב-9", "בעוד שעתיים". */
    fun reminder(a: Activity, t: Fs.Ticket, done: () -> Unit) {
        val w = EditText(a).apply { hint = "מתי? למשל: מחר ב-9"; textDirection = View.TEXT_DIRECTION_RTL }
        val e = EditText(a).apply { hint = "על מה (לא חובה)"; textDirection = View.TEXT_DIRECTION_RTL }
        val f = box(a).apply { addView(w); addView(e) }
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("תזכורת").setView(f)
            .setPositiveButton("קביעה") { _, _ ->
                val at = Notify.parseWhen(w.text.toString())
                if (at == null) { Toast.makeText(a, "לא הבנתי מתי. למשל: מחר ב-9", Toast.LENGTH_LONG).show(); return@setPositiveButton }
                val what = e.text.toString().trim()
                Notify.remind(a, at, "תזכורת: ${t.name}", what.ifBlank { t.summary.ifBlank { t.lastText } }, t.id)
                Thread {
                    Fs.addNote(a, t.id, "תזכורת ל-" + SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date(at)) + (if (what.isNotBlank()) ": $what" else ""))
                    ui.post { Toast.makeText(a, "התזכורת נקבעה", Toast.LENGTH_SHORT).show(); done() }
                }.start()
            }.setNegativeButton("ביטול", null).show()
        Style.paint(f, a.resources.displayMetrics.density)
    }

    /** One person in two tickets (WhatsApp and mail): pick the other ticket, everything moves here. */
    fun merge(a: Activity, t: Fs.Ticket, done: () -> Unit) {
        Thread {
            val all = (Fs.tickets(a) ?: emptyList()).filter { it.id != t.id }
            ui.post {
                if (all.isEmpty()) { Toast.makeText(a, "אין פנייה אחרת לאחד איתה", Toast.LENGTH_SHORT).show(); return@post }
                val names = all.map { "${it.name} · ${Export.local(it.updated, "dd/MM")}" }.toTypedArray()
                AlertDialog.Builder(a, Style.dialogTheme()).setTitle("לאחד עם הפנייה של...")
                    .setItems(names) { _, i ->
                        val other = all[i]
                        AlertDialog.Builder(a, Style.dialogTheme())
                            .setMessage("כל ההודעות של \"${other.name}\" יעברו לפנייה של \"${t.name}\", והודעות חדשות משני השמות ייכנסו לכאן.")
                            .setPositiveButton("איחוד") { _, _ ->
                                Thread { val snap = Undo.takeMerge(a, other.id, t.id); val ok = Fs.merge(a, other, t)
                                    ui.post { Toast.makeText(a, if (ok) "אוחד" else "האיחוד לא הצליח", Toast.LENGTH_SHORT).show(); if (ok) Undo.offer(a, "אוחד", snap) { done() }; done() } }.start()
                            }.setNegativeButton("ביטול", null).show()
                    }.setNegativeButton("ביטול", null).show()
            }
        }.start()
    }

    // ---------- a phone number from the contacts ----------

    const val PICK_PHONE = 7
    private var picking: ((String, String) -> Unit)? = null

    /** "מאנשי הקשר" next to a phone field: the phone's own contacts open, and [got] receives the name and the number. */
    fun contactButton(a: Activity, got: (String, String) -> Unit) = android.widget.Button(a).apply {
        text = "מאנשי הקשר"; isAllCaps = false
        setOnClickListener {
            picking = got
            try { a.startActivityForResult(android.content.Intent(android.content.Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI), PICK_PHONE) }
            catch (e: Exception) { Toast.makeText(a, "אנשי הקשר לא נפתחו", Toast.LENGTH_SHORT).show() }
        }
    }

    /** Call from onActivityResult with [PICK_PHONE]. */
    fun pickedPhone(a: Activity, uri: android.net.Uri?) {
        val f = picking ?: return
        picking = null
        try {
            a.contentResolver.query(uri ?: return, arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c -> if (c.moveToFirst()) f(c.getString(0) ?: "", c.getString(1) ?: "") }
        } catch (_: Exception) { Toast.makeText(a, "לא הצלחתי לקרוא את איש הקשר", Toast.LENGTH_SHORT).show() }
    }

    /** The resident's phone number, saved on the ticket (used to open the right chat). */
    fun phone(a: Activity, t: Fs.Ticket, done: () -> Unit) {
        val e = EditText(a).apply { setText(t.phone); hint = "05X-XXXXXXX"; inputType = InputType.TYPE_CLASS_PHONE }
        val f = box(a).apply { addView(e); addView(contactButton(a) { _, p -> e.setText(p) }) }
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("מספר הטלפון של ${t.name}").setView(f)
            .setPositiveButton("שמירה") { _, _ -> Thread { Fs.updateTicket(a, t.id, mapOf("phone" to e.text.toString().trim())); ui.post { done() } }.start() }
            .setNegativeButton("ביטול", null).show()
        Style.paint(f, a.resources.displayMetrics.density)
    }
}
