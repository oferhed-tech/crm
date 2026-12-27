package com.oferhed.crmnew

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat

/**
 * The first-run wizard: a new user sets everything in order. On an upgrade it shows once,
 * only to fill the new settings; nothing that was saved before is touched.
 */
class WizardActivity : Activity() {
    private var step = 0
    private lateinit var dots: LinearLayout
    private lateinit var page: LinearLayout
    private lateinit var back: Button
    private lateinit var next: Button
    private lateinit var skip: Button
    private val save = ArrayList<() -> Unit>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(size: Float, bold: Boolean = false, color: Int = Style.T.text) = TextView(this).apply {
        textSize = size; setTextColor(color); if (bold) typeface = Style.title(); textDirection = View.TEXT_DIRECTION_RTL
    }
    private fun edit(hint: String, v: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
        this.hint = hint; setText(v); inputType = type; textDirection = View.TEXT_DIRECTION_RTL
    }
    private fun btn(l: String, f: () -> Unit) = Button(this).apply { text = l; isAllCaps = false; setOnClickListener { f() } }

    private val STEPS = 8

    override fun onCreate(savedInstanceState: Bundle?) {
        Style.apply(this, false)
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(30), dp(20), dp(14))
            setBackgroundColor(Style.T.bg); layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(dots, LinearLayout.LayoutParams(-1, dp(6)))
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, 0) }
        root.addView(ScrollView(this).apply { addView(page) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        back = btn("סגירה") { if (step == 0) finishWizard() else { commit(); step--; draw() } }
        next = btn("הבא") { commit(); if (step == STEPS - 1) finishWizard() else { step++; draw() } }
        skip = btn("דלג") { save.clear(); if (step == STEPS - 1) finishWizard() else { step++; draw() } }
        nav.addView(back, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        nav.addView(skip, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        nav.addView(next, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(nav)
        setContentView(root)
        draw()
    }

    override fun onResume() { super.onResume(); if (step == 3) draw() }

    private fun commit() { save.forEach { it() }; save.clear() }

    private fun finishWizard() { commit(); Profile.setWizardDone(this); finish() }

    private fun draw() {
        save.clear()
        dots.removeAllViews()
        for (i in 0 until STEPS) dots.addView(View(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(if (i <= step) Style.T.accent else Style.T.border) }
        }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(4) })
        page.removeAllViews()
        back.text = if (step == 0) "סגירה" else "חזרה"
        next.text = if (step == STEPS - 1) "סיום" else "הבא"
        skip.visibility = if (step == 0) View.GONE else View.VISIBLE
        skip.text = if (step == STEPS - 1) "דלג וסיום" else "דלג"
        fun title(h: String, p: String) {
            page.addView(text(24f, true).apply { text = h })
            page.addView(text(15f, color = Style.T.muted).apply { text = p; setPadding(0, dp(6), 0, dp(10)) })
        }
        when (step) {
            0 -> {
                title("ברוך הבא להמוקד שלי", "כמה צעדים קצרים והכול מוכן. כל שלב אפשר לדלג ולמלא אחר כך בהגדרות, ושום דבר שכבר שמור לא נמחק.")
                val me = edit("איך לקרוא לך", Profile.me(this))
                val org = edit("איפה אתה עובד, במילים קצרות", Profile.org(this))
                page.addView(me); page.addView(org)
                save.add { Profile.setMe(this, me.text.toString()); Profile.setOrg(this, org.text.toString()) }
            }
            1 -> {
                title("מי המנהל", "הודעות ממנו בוואטסאפ או במייל נכנסות ל\"משימות מנהל\". הכי קל: לבחור אותו מאנשי הקשר.")
                page.addView(btn("בחירה מאנשי הקשר") { Boxes.chooseManager(this) })
                val m = Profile.manager(this)
                val n = edit("השם שלו כמו שהוא שמור בטלפון", m.name)
                val p = edit("טלפון", m.phone, InputType.TYPE_CLASS_PHONE)
                val e = edit("מייל", m.mail, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                page.addView(n); page.addView(p); page.addView(e)
                save.add { Profile.setManager(this, Profile.Manager(n.text.toString(), p.text.toString(), e.text.toString())) }
            }
            2 -> {
                title("תיבות מייל", "ג'ימייל: בוחרים את החשבון שכבר בטלפון, בלחיצה אחת. כשהחלון לגיליון מחובר המיילים נקראים ישירות, ואם לא, מההתראות בטלפון.")
                for (b in Profile.boxes(this)) page.addView(text(14f).apply { text = "✓ " + Boxes.line(this@WizardActivity, b) })
                page.addView(btn("חיבור ג'ימייל מהטלפון") { Boxes.chooseGmail(this) })
                page.addView(text(13f, color = Style.T.muted).apply { text = "תיבה אחרת, למשל אאוטלוק, מוסיפים בהקלדה:"; setPadding(0, dp(12), 0, 0) })
                var type = "outlook"
                page.addView(spin(listOf("אאוטלוק", "ג'ימייל")) { type = if (it == 0) "outlook" else "gmail" })
                val addr = edit("כתובת המייל", "", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                page.addView(addr)
                page.addView(btn("+ הוספת התיבה") {
                    val a = addr.text.toString().trim()
                    Boxes.askLabel(this, "", a) { label -> Profile.setBoxes(this, Profile.boxes(this) + Profile.Box("", type, a, label)); draw() }
                })
            }
            3 -> {
                title("הרשאות בטלפון", "כל אחת בלחיצה אחת. אפשר לחזור לכאן מההגדרות.")
                val notif = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
                perm("גישה להתראות", "כדי לקלוט הודעות וואטסאפ, מיילים ושיחות שלא נענו", notif) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                perm("קריאת מסך (נגישות)", "כדי לראות את כל השיחה ואת התשובות שלך", ScreenReader.on(this)) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                perm("אנשי קשר", "כדי לפתוח את הצ'אט הנכון ולהוסיף משפחה מאנשי הקשר",
                    checkSelfPermission(Manifest.permission.READ_CONTACTS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 31) }
                if (Build.VERSION.SDK_INT >= 33) perm("התראות של האפליקציה", "למשימות דחופות ולתזכורות",
                    checkSelfPermission("android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 32) }
                perm("שיחות מוקלטות (רשות)", "רק שיחות שתבחר להקליט: בוחרים פעם אחת את תיקיית ההקלטות, בסמסונג בדרך כלל Recordings/Call", CallRecs.isOn(this)) {
                    try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, CallRecs.initialUri()), 36) }
                    catch (e: Exception) { Toast.makeText(this, "בחירת התיקייה לא נפתחה", Toast.LENGTH_SHORT).show() } }
                perm("תמלול הודעות קוליות (רשות)", "בוחרים פעם אחת את תיקיית ההודעות הקוליות של וואטסאפ עסקי", VoiceNotes.isOn(this)) {
                    try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, VoiceNotes.initialUri(true)), 33) }
                    catch (e: Exception) { Toast.makeText(this, "בחירת התיקייה לא נפתחה", Toast.LENGTH_SHORT).show() } }
            }
            4 -> {
                title("יומן הפגישות", "הפגישות מהיומן בטלפון מופיעות בלשונית \"פגישות\", עם קישור לפנייה של אותו אדם וכפתור הקלטה לפרוטוקול. שום דבר ביומן לא משתנה.")
                page.addView(text(13f, color = Style.T.muted).apply { text = "פגישות מאאוטלוק של העבודה: באפליקציית Outlook בטלפון מפעילים סנכרון יומנים (הגדרות ← החשבון ← סנכרון יומנים). אחרי זה הן מופיעות ביומן של הטלפון."; setPadding(0, 0, 0, dp(8)) })
                if (!Meetings.allowed(this)) perm("קריאת היומן", "כדי להציג את הפגישות", false) { requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), 34) }
                else {
                    perm("קריאת היומן", "כדי להציג את הפגישות", true) {}
                    val cals = Meetings.calendars(this); val chosen = Meetings.chosen(this).toMutableSet()
                    if (cals.isEmpty()) page.addView(text(14f).apply { text = "לא נמצאו יומנים בטלפון. אחרי שתפעיל סנכרון ב-Outlook, אפשר לבחור כאן או בלשונית פגישות." })
                    else page.addView(text(14f, true).apply { text = "מאילו יומנים להציג פגישות:"; setPadding(0, dp(8), 0, dp(4)) })
                    for (k in cals) page.addView(android.widget.CheckBox(this).apply {
                        text = k.name + (if (k.account.isNotBlank() && k.account != k.name) " · " + k.account else "") + (if (Meetings.looksOutlook(k)) "  (אאוטלוק)" else "")
                        isChecked = k.id in chosen; setTextColor(Style.T.text)
                        setOnCheckedChangeListener { _, v -> if (v) chosen.add(k.id) else chosen.remove(k.id) }
                    })
                    if (Build.VERSION.SDK_INT >= 23) perm("מיקרופון", "כדי להקליט פגישות לפרוטוקול", checkSelfPermission(Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 35) }
                    if (cals.isNotEmpty()) save.add { Meetings.setChosen(this, chosen) }
                }
            }
            5 -> {
                title("בינה מלאכותית", "מפתח Gemini חינמי מ-Google AI Studio, ואם יש לך גם מפתח Claude או GPT. המפתחות נשמרים רק בטלפון.")
                val g = edit(if (Ai.geminiKey(this).isBlank()) "מפתח Gemini" else "יש מפתח Gemini שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                val c = edit(if (Ai.claudeKey(this).isBlank()) "מפתח Claude (לא חובה)" else "יש מפתח Claude שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                val x = edit(if (Ai.gptKey(this).isBlank()) "מפתח GPT (לא חובה)" else "יש מפתח GPT שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                page.addView(g); page.addView(c); page.addView(x)
                page.addView(text(12f, color = Style.T.muted).apply { text = "את החלוקה ביניהם בוחרים בהגדרות." })
                save.add { if (g.text.isNotBlank()) Ai.setGeminiKey(this, g.text.toString()); if (c.text.isNotBlank()) Ai.setClaudeKey(this, c.text.toString())
                    if (x.text.isNotBlank()) Ai.setGptKey(this, x.text.toString()) }
            }
            6 -> if (Fs.isUsers(this)) {
                title("גיליון גוגל", "בלחיצה אחת האפליקציה יוצרת גיליון בדרייב שלך וכותבת אליו את הפניות. גוגל ישאל פעם אחת אם לאשר, וההרשאה היא רק לקבצים שהאפליקציה עצמה יוצרת.")
                if (UserSheet.id(this).isNotEmpty()) page.addView(text(14f).apply { text = "✓ הגיליון נוצר ומחובר" })
                else page.addView(btn("יצירת הגיליון בדרייב שלי") { UserSheet.connect(this) { Toast.makeText(this, it, Toast.LENGTH_LONG).show(); draw() } })
            } else {
                title("חלון לגיליון גוגל (רשות)", "הפניות נכתבות גם לגיליון בדרייב שלך, וכל מי שיש לו גישה אליו יכול לקרוא ולבקש שינויים. אפשר לדלג ולהגדיר אחר כך.")
                val u = edit("כתובת ה-Web app של הגיליון", SheetSync.url(this), InputType.TYPE_TEXT_VARIATION_URI)
                val k = edit("קוד החיבור", SheetSync.code(this))
                page.addView(u); page.addView(k)
                save.add { if (u.text.isNotBlank()) SheetSync.set(this, u.text.toString(), k.text.toString()) }
            }
            7 -> {
                title("סגנון", "איך האפליקציה תיראה. אפשר להחליף בהגדרות.")
                for ((key, pal) in Style.ALL) page.addView(btn((if (Style.key(this) == key) "✓ " else "") + pal.name) {
                    Style.set(this, key); Toast.makeText(this, "הסגנון יתחלף כשתחזור לאפליקציה", Toast.LENGTH_SHORT).show(); draw()
                })
            }
        }
        Style.paint(page, resources.displayMetrics.density)
    }

    private fun spin(items: List<String>, on: (Int) -> Unit) = Spinner(this).apply {
        adapter = ArrayAdapter(this@WizardActivity, android.R.layout.simple_spinner_dropdown_item, items)
        onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) = on(pos)
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
    }

    private fun perm(name: String, why: String, ok: Boolean, open: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setStroke(dp(1), Style.T.border) }
        }
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(text(15f, true).apply { text = name })
        c.addView(text(13f, color = Style.T.muted).apply { text = why })
        r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(if (ok) text(14f, true, Style.T.ok).apply { text = "✓ פעיל" } else btn("פתיחה") { open() })
        page.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 37) Boxes.afterPermission(this)
        draw()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == UserSheet.REQ) { UserSheet.onResult(this, data) { Toast.makeText(this, it, Toast.LENGTH_LONG).show(); draw() }; return }
        if (requestCode == Boxes.PICK_GMAIL && resultCode == RESULT_OK) { Boxes.picked(this, data) { draw() }; return }
        if (requestCode == Boxes.PICK_MANAGER && resultCode == RESULT_OK) {
            if (Boxes.pickedManager(this, data?.data) != null) Toast.makeText(this, "המנהל נבחר", Toast.LENGTH_SHORT).show()
            draw(); return
        }
        if (requestCode == 36 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try { CallRecs.set(this, uri); Toast.makeText(this, "שיחות מוקלטות: פעיל", Toast.LENGTH_SHORT).show() } catch (e: Exception) {}
            draw(); return
        }
        if (requestCode == 33 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            Toast.makeText(this, if (VoiceNotes.add(this, uri)) "תמלול הודעות קוליות פעיל" else "זו לא תיקיית ההודעות הקוליות של וואטסאפ", Toast.LENGTH_LONG).show()
            draw()
        }
    }
}
