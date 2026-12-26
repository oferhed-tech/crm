package com.oferhed.crmnew

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.provider.ContactsContract
import android.text.InputType
import android.widget.EditText
import android.widget.Switch
import android.widget.Toast
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat

/** Stage 1 screen: is intake on, this phone's ID, and the tickets that reached Firebase. */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var access: TextView
    private lateinit var openAccess: Button
    private lateinit var readLine: TextView
    private lateinit var openRead: Button
    private lateinit var status: TextView
    private lateinit var idLine: TextView
    private lateinit var list: LinearLayout
    private var running = false
    private lateinit var tabInbox: TextView
    private lateinit var tabDepts: TextView
    private lateinit var inboxBox: LinearLayout
    private lateinit var deptBox: LinearLayout
    private lateinit var deptList: LinearLayout
    private var onDepts = false
    private var onSettings = false
    private lateinit var tabSettings: TextView
    private lateinit var setBox: LinearLayout
    private lateinit var unclearBox: LinearLayout
    private var pickTarget: Pair<EditText, EditText>? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(size: Float, bold: Boolean = false, color: Int = Style.T.text) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        if (bold) typeface = Style.title()
        textDirection = View.TEXT_DIRECTION_RTL
        gravity = Gravity.START
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Style.apply(this, false)
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(28), dp(18), dp(18))
            setBackgroundColor(Style.T.bg)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(text(24f, true).apply { this.text = "CRM חדש" })

        // tabs: פניות | מחלקות
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(6))
        }
        tabInbox = tab("פניות") { showTab(false) }
        tabDepts = tab("מחלקות") { showTab(true) }
        tabSettings = tab("הגדרות") { showSettings() }
        tabs.addView(tabInbox, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) })
        tabs.addView(tabDepts, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) })
        tabs.addView(tabSettings, LinearLayout.LayoutParams(0, dp(38), 1f))
        root.addView(tabs)

        inboxBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        access = text(15f).apply { setPadding(0, dp(8), 0, dp(4)) }
        inboxBox.addView(access)
        openAccess = Button(this).apply {
            this.text = "לתת הרשאת התראות"
            isAllCaps = false
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        inboxBox.addView(openAccess)
        readLine = text(15f).apply { setPadding(0, dp(8), 0, dp(4)) }
        inboxBox.addView(readLine)
        openRead = Button(this).apply {
            this.text = "להפעיל קריאת צ'אט (נגישות)"
            isAllCaps = false
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        inboxBox.addView(openRead)
        status = text(14f, color = Style.T.sub).apply { setPadding(0, dp(6), 0, 0) }
        inboxBox.addView(status)
        idLine = text(12f, color = Style.T.muted).apply { setTextIsSelectable(true); setPadding(0, dp(4), 0, dp(12)) }
        inboxBox.addView(idLine)
        unclearBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inboxBox.addView(unclearBox)
        inboxBox.addView(text(18f, true).apply { this.text = "פניות שהגיעו" })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inboxBox.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(inboxBox, LinearLayout.LayoutParams(-1, 0, 1f))

        deptBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        deptBox.addView(text(13f, color = Style.T.muted).apply {
            this.text = "אנשי קשר במחלקות. מכאן ההעברה תדע למי לשלוח."
            setPadding(0, dp(4), 0, dp(8))
        })
        deptList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val deptInner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        deptInner.addView(deptList)
        deptInner.addView(Button(this).apply {
            this.text = "+ אגף חדש"
            isAllCaps = false
            setOnClickListener { editDept(null) }
        })
        deptInner.addView(text(12f, color = Style.T.sub).apply {
            this.text = "תזכורת אוטומטית לעובד תצא רק במחלקה שהפעלת בה \"אוטומטי\". לתושבים שום הודעה לא יוצאת בלי הלחיצה שלך."
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Style.T.soft) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        deptBox.addView(ScrollView(this).apply { addView(deptInner) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(deptBox, LinearLayout.LayoutParams(-1, 0, 1f))
        setBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        root.addView(setBox, LinearLayout.LayoutParams(-1, 0, 1f))
        styleTabs()
        setContentView(root)
        Style.paint(root, resources.displayMetrics.density)
        val pr = getSharedPreferences("crmnew", MODE_PRIVATE)
        if (pr.getBoolean("openSettings", false)) { pr.edit().putBoolean("openSettings", false).apply(); showSettings() }
    }

    override fun onResume() {
        super.onResume()
        running = true
        tick()
    }

    override fun onPause() {
        super.onPause()
        running = false
    }

    private fun tick() {
        if (!running) return
        val on = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        access.text = if (on) "✓ קליטת וואטסאפ פועלת" else "✗ קליטת וואטסאפ כבויה: צריך לתת הרשאת התראות"
        access.setTextColor(if (on) Style.T.ok else Style.T.danger)
        openAccess.visibility = if (on) View.GONE else View.VISIBLE
        val rd = ScreenReader.on(this)
        readLine.text = if (rd) "✓ קריאת צ'אט פועלת" + (if (ScreenReader.lastNote.isNotEmpty()) " · ${ScreenReader.lastNote}" else "")
                        else "✗ קריאת צ'אט כבויה"
        readLine.setTextColor(if (rd) Style.T.ok else Style.T.warn)
        openRead.visibility = if (rd) View.GONE else View.VISIBLE
        if (onDepts || onSettings) { ui.postDelayed({ tick() }, 5000); return }
        Thread {
            Fs.flush(this)
            try { Filter.process(this) } catch (_: Exception) {}
            val unclear = Filter.unclear(this)
            val waitingN = Filter.waitingCount(this)
            ui.post { showUnclear(unclear, waitingN) }
            val t = Fs.tickets(this)
            val uid = Fs.uid(this)
            val pend = Fs.pending(this)
            ui.post { show(t, uid, pend) }
        }.start()
        ui.postDelayed({ tick() }, 5000)
    }

    private fun show(t: List<Fs.Ticket>?, uid: String, pend: Int) {
        idLine.text = if (uid.isEmpty()) "מתחבר ל-Firebase..." else "מזהה הטלפון: $uid"
        val s = StringBuilder(Fs.lastStatus)
        if (pend > 0) s.append(if (s.isEmpty()) "" else " · ").append("ממתינות בטלפון: $pend")
        status.text = s.toString()
        list.removeAllViews()
        if (t == null) {
            list.addView(text(14f, color = Style.T.muted).apply { this.text = "עוד אין חיבור לרשימה." })
            return
        }
        if (t.isEmpty()) {
            list.addView(text(14f, color = Style.T.muted).apply { this.text = "עוד לא הגיעו פניות. שלח הודעת וואטסאפ לבדיקה." })
            return
        }
        for (k in t) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat(); setStroke(dp(1), Style.T.border); setColor(Style.T.surface)
                }
            }
            card.setOnClickListener { startActivity(Intent(this, TicketActivity::class.java).putExtra("name", k.name)) }
            card.addView(text(16f, true).apply { this.text = k.name })
            card.addView(text(14f).apply { this.text = k.lastText; maxLines = 3 })
            card.addView(text(12f, color = Style.T.muted).apply {
                this.text = "${k.source} · ${k.count} הודעות · ${local(k.updated)}"
            })
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    // ---------- tabs ----------

    private fun tab(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    private fun styleTabs() {
        for ((t, on) in listOf(tabInbox to (!onDepts && !onSettings), tabDepts to (onDepts && !onSettings), tabSettings to onSettings)) {
            t.setTextColor(if (on) Style.T.onAccent else Style.T.text)
            t.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            t.background = GradientDrawable().apply {
                cornerRadius = dp(19).toFloat()
                if (on) setColor(Style.T.accent) else { setColor(Style.T.surface); setStroke(dp(1), Style.T.border) }
            }
        }
    }

    private fun showTab(depts: Boolean) {
        onDepts = depts
        onSettings = false
        setBox.visibility = View.GONE
        inboxBox.visibility = if (depts) View.GONE else View.VISIBLE
        deptBox.visibility = if (depts) View.VISIBLE else View.GONE
        styleTabs()
        if (depts) loadDepts()
    }

    // ---------- departments ----------

    private var depts: List<Fs.Dept> = emptyList()

    private fun loadDepts() {
        deptList.removeAllViews()
        deptList.addView(text(14f, color = Style.T.muted).apply { this.text = "טוען מחלקות..." })
        Thread {
            val d = Fs.depts(this)
            ui.post { showDepts(d) }
        }.start()
    }

    private fun showDepts(d: List<Fs.Dept>?) {
        deptList.removeAllViews()
        if (d == null) {
            deptList.addView(text(14f, color = Style.T.danger).apply { this.text = "אין חיבור כרגע. נסה שוב בעוד רגע." })
            return
        }
        depts = d
        val ids = d.map { it.id }.toSet()
        // a department whose division was deleted shows as a division of its own
        val tops = d.filter { it.parent.isEmpty() || it.parent !in ids }
        for (top in tops) {
            deptList.addView(card(top, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(4) })
            for (k in d.filter { it.parent == top.id }) {
                deptList.addView(card(k, false), LinearLayout.LayoutParams(-1, -2).apply { marginStart = dp(22); bottomMargin = dp(4) })
            }
            deptList.addView(TextView(this).apply {
                text = "+ מחלקה תחת ${top.name}"; textSize = 13f; setTextColor(Style.T.accent)
                setPadding(dp(22), dp(2), 0, dp(8))
                setOnClickListener { editDept(null, top.id) }
            })
        }
        Style.paint(deptList, resources.displayMetrics.density)
    }

    private fun card(k: Fs.Dept, division: Boolean): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat(); setStroke(dp(1), Style.T.border)
                setColor(if (division) Style.T.surface else Style.T.soft)
            }
            setOnClickListener { editDept(k) }
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(if (division) 16f else 15f, true).apply { this.text = (if (division) "אגף " else "") + k.name.removePrefix("אגף ") },
            LinearLayout.LayoutParams(0, -2, 1f))
        if (k.auto) top.addView(TextView(this).apply {
            text = "אוטומטי"; textSize = 11f
            setPadding(dp(8), dp(3), dp(8), dp(3)); setTextColor(Style.T.sub)
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(Style.T.soft) }
        })
        card.addView(top)
        val who = k.contacts.map { (n, p) -> listOf(n, p).filter { it.isNotBlank() }.joinToString(" · ") }.filter { it.isNotEmpty() }
        card.addView(text(13f, color = if (who.isEmpty()) Style.T.muted else Style.T.sub).apply {
            this.text = if (who.isEmpty()) "אין איש קשר" else who.joinToString("\n")
        })
        return card
    }

    private fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
        this.hint = hint
        setText(value)
        inputType = type
        textDirection = View.TEXT_DIRECTION_RTL
    }

    private fun label(t: String) = text(12f, color = Style.T.muted).apply { this.text = t; setPadding(0, dp(8), 0, 0) }

    /** Add (d == null) or edit a department: name, contact, phone, follow-up days, automatic reminder. */
    private fun editDept(d: Fs.Dept?, parentForNew: String = "") {
        val name = field("למשל: חינוך", d?.name ?: "")
        // where it sits: a division of its own, or under one of the divisions
        val tops = depts.filter { it.parent.isEmpty() && it.id != d?.id }
        val hasKids = d != null && depts.any { it.parent == d.id }
        val choices = listOf("" to "אגף בפני עצמו") + (if (hasKids) emptyList() else tops.map { it.id to "תחת אגף ${it.name.removePrefix("אגף ")}" })
        var parentPick = d?.parent ?: parentForNew
        val parentSpin = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, choices.map { it.second })
            setSelection(maxOf(0, choices.indexOfFirst { it.first == parentPick }))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) { parentPick = choices[pos].first }
                override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
            }
        }
        val days = field("3", (d?.days ?: 3).toString(), InputType.TYPE_CLASS_NUMBER)
        val auto = Switch(this).apply {
            text = "תזכורת אוטומטית לאנשי הקשר אחרי מספר הימים"
            isChecked = d?.auto ?: false
            setPadding(0, dp(10), 0, 0)
        }
        // each contact: name, phone, pick from the phone's contacts, remove
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val fields = ArrayList<Pair<EditText, EditText>>()
        fun addRow(n: String, p: String) {
            val cn = field("שם איש הקשר", n)
            val cp = field("05X-XXXXXXX", p, InputType.TYPE_CLASS_PHONE)
            val pair = cn to cp
            fields.add(pair)
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setStroke(dp(1), Style.T.border) }
            }
            box.addView(cn); box.addView(cp)
            val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            btns.addView(Button(this).apply {
                text = "מאנשי הקשר"
                setOnClickListener {
                    pickTarget = pair
                    try {
                        startActivityForResult(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI), 7)
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "לא נפתחו אנשי הקשר", Toast.LENGTH_SHORT).show()
                    }
                }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
            btns.addView(Button(this).apply {
                text = "הסרה"
                setOnClickListener { fields.remove(pair); rows.removeView(box) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(btns)
            rows.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            Style.paint(box, resources.displayMetrics.density)
        }
        (d?.contacts ?: emptyList()).forEach { (n, p) -> addRow(n, p) }
        if (fields.isEmpty()) addRow("", "")
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(label("שם")); addView(name)
            addView(label("מיקום")); addView(parentSpin)
            addView(label("אנשי קשר"))
            addView(rows)
            addView(Button(this@MainActivity).apply { text = "+ איש קשר נוסף"; setOnClickListener { addRow("", "") } })
            addView(label("כמה ימים לחכות לתשובה לפני תזכורת")); addView(days)
            addView(auto)
        }
        val b = AlertDialog.Builder(this, Style.dialogTheme())
            .setTitle(if (d != null) d.name else if (parentForNew.isEmpty()) "אגף חדש" else "מחלקה חדשה")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("שמירה", null)
            .setNegativeButton("ביטול", null)
        if (d != null) b.setNeutralButton("מחיקה", null)
        val dlg = b.create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = name.text.toString().trim()
                if (n.isEmpty()) { name.error = "צריך שם מחלקה"; return@setOnClickListener }
                val dd = days.text.toString().toIntOrNull()?.coerceIn(1, 60) ?: 3
                val list = fields.map { (a, b) -> a.text.toString().trim() to b.text.toString().trim() }
                    .filter { it.first.isNotEmpty() || it.second.isNotEmpty() }
                val nd = Fs.Dept(d?.id ?: Fs.newId(), n, list.firstOrNull()?.first ?: "", list.firstOrNull()?.second ?: "",
                    dd, auto.isChecked, d?.order ?: ((depts.maxOfOrNull { it.order } ?: 0) + 1), list, parentPick)
                Thread {
                    val ok = Fs.saveDept(this, nd)
                    ui.post {
                        if (ok) { dlg.dismiss(); loadDepts() }
                        else Toast.makeText(this, "השמירה לא הצליחה, נסה שוב", Toast.LENGTH_SHORT).show()
                    }
                }.start()
            }
            if (d != null) dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if (depts.any { it.parent == d.id }) {
                    Toast.makeText(this, "באגף יש מחלקות. קודם להעביר או למחוק אותן.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                AlertDialog.Builder(this, Style.dialogTheme())
                    .setMessage("למחוק את המחלקה \"${d.name}\"?")
                    .setPositiveButton("מחיקה") { _, _ ->
                        Thread {
                            val ok = Fs.deleteDept(this, d.id)
                            ui.post {
                                if (ok) { dlg.dismiss(); loadDepts() }
                                else Toast.makeText(this, "המחיקה לא הצליחה", Toast.LENGTH_SHORT).show()
                            }
                        }.start()
                    }
                    .setNegativeButton("ביטול", null)
                    .show()
            }
        }
        dlg.show()
        Style.paint(form, resources.displayMetrics.density)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 7 || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        val target = pickTarget ?: return
        try {
            contentResolver.query(uri, arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val (contact, phone) = target
                    if (contact.text.isBlank()) contact.setText(c.getString(0) ?: "")
                    phone.setText(c.getString(1) ?: "")
                }
            }
        } catch (_: Exception) {
        }
    }

    // ---------- the "לא ברור" list ----------

    private fun showUnclear(items: List<Filter.Pending>, waitingN: Int) {
        unclearBox.removeAllViews()
        if (waitingN > 0) unclearBox.addView(text(12f, color = Style.T.muted).apply {
            this.text = "$waitingN שיחות מחכות 10 דקות שקט לפני שנבדק אם זו פנייה"
            setPadding(0, 0, 0, dp(6))
        })
        if (items.isEmpty()) return
        unclearBox.addView(text(15f, true).apply { this.text = "לא ברור אם זו פנייה (${items.size})"; setPadding(0, dp(4), 0, dp(4)) })
        for (p in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Style.T.soft) }
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(text(14f, true).apply { this.text = p.sender })
            col.addView(text(13f).apply { this.text = p.msgs.joinToString(" · ") { it.first }; maxLines = 2 })
            if (p.why.isNotEmpty()) col.addView(text(11f, color = Style.T.warn).apply { this.text = p.why; maxLines = 2 })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(this).apply {
                this.text = "✓"; setOnClickListener { Thread { Filter.accept(this@MainActivity, p.sender) }.start(); unclearBox.removeView(row) }
            }, LinearLayout.LayoutParams(dp(52), dp(44)))
            row.addView(Button(this).apply {
                this.text = "✗"; setOnClickListener { Filter.dismiss(this@MainActivity, p.sender); unclearBox.removeView(row) }
            }, LinearLayout.LayoutParams(dp(52), dp(44)))
            unclearBox.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
        Style.paint(unclearBox, resources.displayMetrics.density)
    }

    // ---------- settings ----------

    private fun showSettings() {
        onSettings = true
        inboxBox.visibility = View.GONE; deptBox.visibility = View.GONE; setBox.visibility = View.VISIBLE
        styleTabs()
        setBox.removeAllViews()
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(text(16f, true).apply { this.text = "סגנון" })
        val styles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(14)) }
        for ((k, pal) in Style.ALL) {
            val on = Style.key(this) == k
            styles.addView(TextView(this).apply {
                this.text = pal.name; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(if (on) pal.onAccent else pal.text)
                if (on) typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    cornerRadius = dp(19).toFloat(); setColor(if (on) pal.accent else pal.surface); setStroke(dp(1), pal.border)
                }
                setOnClickListener { Style.set(this@MainActivity, k); getSharedPreferences("crmnew", MODE_PRIVATE).edit().putBoolean("openSettings", true).apply(); recreate() }
            }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) })
        }
        inner.addView(styles)
        inner.addView(text(16f, true).apply { this.text = "מפתח Gemini" })
        inner.addView(text(12f, color = Style.T.muted).apply {
            this.text = "בלי מפתח, כל הודעה שאינה רעש ברור נכנסת ל\"לא ברור\" ומחכה לסימון שלך. המפתח נשמר רק בטלפון."
        })
        val key = EditText(this).apply {
            hint = if (Ai.geminiKey(this@MainActivity).isBlank()) "להדביק כאן את המפתח" else "יש מפתח שמור"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        inner.addView(key)
        val keyStatus = text(13f).apply { setPadding(0, dp(4), 0, dp(4)) }
        inner.addView(Button(this).apply {
            this.text = "שמירה ובדיקה"; isAllCaps = false
            setOnClickListener {
                if (key.text.isNotBlank()) Ai.setGeminiKey(this@MainActivity, key.text.toString())
                key.setText(""); key.hint = "יש מפתח שמור"
                keyStatus.text = "בודק..."
                Thread { val r = Ai.test(this@MainActivity); ui.post { keyStatus.text = r } }.start()
            }
        })
        inner.addView(keyStatus)

        inner.addView(text(16f, true).apply { this.text = "משפחה וחברים"; setPadding(0, dp(14), 0, 0) })
        inner.addView(text(12f, color = Style.T.muted).apply {
            this.text = "שם אחד בכל שורה, בדיוק כמו בוואטסאפ. מהם לא נפתחות פניות לעולם."
        })
        val fam = EditText(this).apply {
            setText(Filter.family(this@MainActivity).sorted().joinToString("\n"))
            minLines = 4; gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        inner.addView(fam)
        inner.addView(Button(this).apply {
            this.text = "שמירת הרשימה"; isAllCaps = false
            setOnClickListener {
                Filter.setFamily(this@MainActivity, fam.text.toString().lines().toSet())
                Toast.makeText(this@MainActivity, "נשמר", Toast.LENGTH_SHORT).show()
            }
        })
        setBox.addView(ScrollView(this).apply { addView(inner) }, LinearLayout.LayoutParams(-1, -1))
        Style.paint(inner, resources.displayMetrics.density)
    }

    private fun local(iso: String): String = try {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        val d = f.parse(iso.take(19))!!
        java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(d)
    } catch (e: Exception) { "" }
}
