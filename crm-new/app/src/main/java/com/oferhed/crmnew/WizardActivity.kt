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

    /** The department page is only for an invited user: the first system has its list. */
    private val pages by lazy { listOf("me", "boss", "mail", "family", "allow", "days") + (if (Fs.isUsers(this)) listOf("depts") else emptyList()) + listOf("ai", "sheet", "style") }
    private val STEPS get() = pages.size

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
        back = btn("סגירה") { if (step == 0) finishWizard() else { if (wrong()) return@btn; commit(); step--; draw() } }
        next = btn("הבא") { if (wrong()) return@btn; commit(); if (step == STEPS - 1) finishWizard() else { step++; draw() } }
        skip = btn("דלג") { save.clear(); if (step == STEPS - 1) finishWizard() else { step++; draw() } }
        nav.addView(back, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        nav.addView(skip, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        nav.addView(next, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(nav)
        setContentView(root)
        draw()
    }

    override fun onResume() { super.onResume(); if (pages[step] == "allow") draw() }

    /** What is wrong on this page, or null. The page stays open until it is right, or skipped. */
    private var check: () -> String? = { null }
    private fun wrong(): Boolean { val s = check() ?: return false; Toast.makeText(this, s, Toast.LENGTH_LONG).show(); return true }
    private fun commit() { save.forEach { it() }; save.clear() }

    private fun finishWizard() { commit(); Profile.setWizardDone(this); finish() }

    private fun draw() {
        save.clear(); check = { null }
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
        when (pages[step]) {
            "me" -> {
                title("ברוך הבא להמוקד שלי", "כמה צעדים קצרים והכול מוכן. כל שלב אפשר לדלג ולמלא אחר כך בהגדרות, ושום דבר שכבר שמור לא נמחק.")
                val me = edit("איך לקרוא לך", Profile.me(this))
                val org = edit("איפה אתה עובד, במילים קצרות", Profile.org(this))
                page.addView(me); page.addView(org)
                save.add { Profile.setMe(this, me.text.toString()); Profile.setOrg(this, org.text.toString()) }
            }
            "boss" -> {
                title("מי המנהל", "הודעות ממנו בוואטסאפ או במייל נכנסות ל\"משימות מנהל\". הכי קל: לבחור אותו מאנשי הקשר.")
                page.addView(btn("בחירה מאנשי הקשר") { Boxes.chooseManager(this) })
                val m = Profile.manager(this)
                val n = edit("השם שלו כמו שהוא שמור בטלפון", m.name)
                val p = edit("טלפון", m.phone, InputType.TYPE_CLASS_PHONE)
                val e = edit("מייל", m.mail, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
                page.addView(n); page.addView(p); page.addView(e)
                check = { if (Profile.mailFits(e.text.toString())) null else Profile.BAD_MAIL }
                save.add { Profile.setManager(this, Profile.Manager(n.text.toString(), p.text.toString(), e.text.toString())) }
            }
            "mail" -> {
                title("תיבות מייל", if (Fs.isUsers(this)) "מאילו תיבות לקרוא פניות. אפשר להוסיף כמה תיבות." else "ג'ימייל: בוחרים את החשבון שכבר בטלפון, בלחיצה אחת. כשהחלון לגיליון מחובר המיילים נקראים ישירות, ואם לא, מההתראות בטלפון.")
                for (b in Profile.boxes(this)) page.addView(text(14f).apply { text = "✓ " + Boxes.line(this@WizardActivity, b) })
                if (Fs.isUsers(this)) {
                    page.addView(btn("ג'ימייל: חיבור ישיר (מומלץ)") { Boxes.private_(this, Imap.kind("gmail")!!, "") { draw() } })
                    page.addView(text(13f, color = Style.T.muted).apply { text = "נקראים כל המיילים שנכנסים ונשלחים. צריך סיסמת אפליקציה של גוגל, ויש שם כפתור שפותח את הדף שלה."; setPadding(0, 0, 0, dp(8)) })
                    page.addView(btn("ג'ימייל: רק מההתראות") { Boxes.chooseGmail(this) })
                    page.addView(text(13f, color = Style.T.muted).apply { text = "בלי סיסמה, אבל מייל בלי התראה לא נקלט, ורואים רק את מה שכתוב בהתראה."; setPadding(0, 0, 0, dp(8)) })
                } else page.addView(btn("חיבור ג'ימייל מהטלפון") { Boxes.chooseGmail(this) })
                page.addView(btn("+ תיבה אחרת: אאוטלוק, יאהו, iCloud, וואלה ועוד") { Boxes.add(this) { draw() } })
            }
            "family" -> {
                title("משפחה וחברים", "מי שברשימה הזאת לא נפתחות לו פניות, וההודעות שלו לא נשלחות לבינה המלאכותית. כדאי למלא עכשיו, לפני שהאפליקציה מתחילה לקרוא הודעות.")
                page.addView(btn("+ בחירה מאנשי הקשר") { PickContactsActivity.open(this, "family", "משפחה וחברים. אפשר לסמן כמה שרוצים.", Filter.family(this), Filter.familyPhones(this)) })
                val e = edit("או להקליד שם, בדיוק כמו בוואטסאפ", "")
                page.addView(e)
                page.addView(btn("הוספת השם") { if (e.text.isNotBlank()) { Filter.setFamily(this, Filter.family(this) + e.text.toString()); draw() } })
                save.add { if (e.text.isNotBlank()) Filter.setFamily(this, Filter.family(this) + e.text.toString()) }
                val f = Filter.family(this).sorted()
                page.addView(text(14f, true).apply { text = if (f.isEmpty()) "הרשימה עוד ריקה" else "ברשימה: ${f.size}"; setPadding(0, dp(10), 0, dp(4)) })
                for (n in f) page.addView(LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(text(15f).apply { text = n }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(btn("הסרה") { Thread { Filter.removeFamily(applicationContext, n); runOnUiThread { draw() } }.start() }) })
            }
            "allow" -> {
                title("הרשאות בטלפון", "כל אחת בלחיצה אחת. אפשר לחזור לכאן מההגדרות.")
                val notif = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
                perm("גישה להתראות", "כדי לקלוט הודעות וואטסאפ, מיילים ושיחות שלא נענו", notif) { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                perm("קריאת מסך (נגישות)", "כדי לראות את כל השיחה ואת התשובות שלך", ScreenReader.on(this)) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                perm("אנשי קשר", "כדי לפתוח את הצ'אט הנכון ולהוסיף משפחה מאנשי הקשר",
                    checkSelfPermission(Manifest.permission.READ_CONTACTS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 31) }
                if (!notif || !ScreenReader.on(this)) blocked()
                if (Build.VERSION.SDK_INT >= 33) perm("התראות של האפליקציה", "למשימות דחופות ולתזכורות",
                    checkSelfPermission("android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 32) }
                perm("שיחות מוקלטות (רשות)", "רק שיחות שתבחר להקליט: בוחרים פעם אחת את תיקיית ההקלטות, בסמסונג בדרך כלל Recordings/Call", CallRecs.isOn(this)) {
                    try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, CallRecs.initialUri()), 36) }
                    catch (e: Exception) { Toast.makeText(this, "בחירת התיקייה לא נפתחה", Toast.LENGTH_SHORT).show() } }
                val voice = VoiceNotes.folderNames(this)
                for ((biz, name) in listOf(true to "וואטסאפ עסקי", false to "וואטסאפ רגיל")) perm("הודעות קוליות, $name (רשות)", "כדי לתמלל אותן: בוחרים פעם אחת את תיקיית ההודעות הקוליות שנפתחת",
                    voice.split(", ").any { it.contains("Business") == biz && it.isNotEmpty() }) {
                    try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, VoiceNotes.initialUri(biz)), 33) }
                    catch (e: Exception) { Toast.makeText(this, "בחירת התיקייה לא נפתחה", Toast.LENGTH_SHORT).show() } }
            }
            "depts" -> {
                val made = Fs.deptsMade(this); val pick = Fs.deptPick(this)
                title("מחלקות", if (made) "הרשימה שלך כבר קיימת. משנים אותה בתפריט ⋮, \"מחלקות\"." else "לאילו מחלקות מעבירים פניות? אפשר להתחיל מרשימה מוכנה של עירייה, או מרשימה ריקה ולהוסיף לבד. הבחירה היא פעם אחת, ואת הרשימה אפשר לשנות תמיד.")
                if (!made) for ((k, l) in listOf("city" to "רשימה של עירייה (15 מחלקות)", "empty" to "רשימה ריקה")) page.addView(btn((if (pick == k) "✓ " else "") + l) { Fs.pickDepts(this, k); draw() })
                // made when leaving the page, so a wrong tap can still be changed
                save.add { if (Fs.deptPick(this).isNotEmpty() && !Fs.deptsMade(this)) { val c = applicationContext; Thread { Fs.depts(c) }.start() } }
            }
            "days" -> {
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
            "ai" -> {
                title("בינה מלאכותית", "היא מחליטה אם הודעה היא פנייה, מסכמת ומתמללת. צריך מפתח Gemini, והוא חינמי. המפתחות נשמרים רק בטלפון.")
                page.addView(text(15f).apply { text = "איך מוציאים מפתח:\n1. לוחצים על הכפתור למטה ונכנסים עם חשבון גוגל.\n2. מאשרים את התנאים, אם מופיעים.\n3. לוחצים Create API key. אם נשאלים על פרויקט, משאירים את מה שמוצע.\n4. מעתיקים את המפתח, חוזרים לכאן ומדביקים."; setPadding(0, 0, 0, dp(6)) })
                page.addView(btn("פתיחת הדף של המפתח") { try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://aistudio.google.com/apikey"))) } catch (_: Exception) { Toast.makeText(this, "הדף לא נפתח: aistudio.google.com/apikey", Toast.LENGTH_LONG).show() } })
                page.addView(text(13f, color = Style.T.muted).apply { text = "במפתח חינמי גוגל יכולה להשתמש בתוכן כדי לשפר את המוצרים שלה. לפני כל שליחת טקסט מוסתרים מספרים מזהים (תעודת זהות, טלפון, כרטיס, חשבון בנק, רכב), מיילים, כתובות ושמות מלאים שהאפליקציה מכירה. הקלטות נשלחות כמו שהן."; setPadding(0, dp(4), 0, dp(8)) })
                val g = edit(if (Ai.geminiKey(this).isBlank()) "מפתח Gemini" else "יש מפתח Gemini שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                val c = edit(if (Ai.claudeKey(this).isBlank()) "מפתח Claude (לא חובה)" else "יש מפתח Claude שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                val x = edit(if (Ai.gptKey(this).isBlank()) "מפתח GPT (לא חובה)" else "יש מפתח GPT שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                page.addView(g)
                val res = text(13f).apply { setPadding(0, dp(4), 0, dp(8)) }
                page.addView(btn("בדיקת המפתח") {
                    if (g.text.isNotBlank()) { Ai.setGeminiKey(this, g.text.toString()); g.setText("") }
                    res.text = "בודק..."; val app = applicationContext
                    Thread { val r = Ai.test(app); runOnUiThread { res.text = r } }.start()
                })
                page.addView(res); page.addView(c); page.addView(x)
                page.addView(text(12f, color = Style.T.muted).apply { text = "את החלוקה ביניהם בוחרים בהגדרות." })
                save.add { if (g.text.isNotBlank()) Ai.setGeminiKey(this, g.text.toString()); if (c.text.isNotBlank()) Ai.setClaudeKey(this, c.text.toString())
                    if (x.text.isNotBlank()) Ai.setGptKey(this, x.text.toString()) }
            }
            "sheet" -> if (Fs.isUsers(this)) {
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
            "style" -> {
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

    /** Android stops these two for an app that did not come from the store, until the user allows it once. */
    private fun blocked() {
        page.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Style.T.soft) }
            addView(text(14f, true).apply { text = "המתג אפור, או כתוב \"הגדרה מוגבלת\"?" })
            addView(text(13f).apply { text = "אנדרואיד חוסם את שתי ההרשאות האלה באפליקציה שלא הותקנה מהחנות. מאשרים פעם אחת:\n1. מנסים להפעיל, ולוחצים אישור על ההודעה.\n2. לוחצים על הכפתור למטה, ואז על ⋮ למעלה.\n3. בוחרים \"התרת הגדרות מוגבלות\" (Allow restricted settings).\n4. חוזרים לכאן ומפעילים שוב.\nבסמסונג, אם אין אפשרות כזאת: הגדרות, אבטחה ופרטיות, חוסם אוטומטי, ומכבים אותו עד סוף ההתקנה." })
            addView(btn("פתיחת פרטי האפליקציה") { try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))) } catch (_: Exception) {} })
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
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
        if (requestCode == PickContactsActivity.REQ_FAMILY && resultCode == RESULT_OK) {
            val people = PickContactsActivity.picked(data)
            Filter.setFamily(this, Filter.family(this) + people.map { it.first }); Filter.addFamilyPhones(this, people.flatMap { it.second })
            draw(); return
        }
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
