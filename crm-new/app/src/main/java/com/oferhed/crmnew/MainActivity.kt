package com.oferhed.crmnew

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat

/** המוקד שלי: tickets by status, manager tasks, divisions and departments, settings. */
class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private var running = false
    private var tab = "inbox"
    private var status = "new"
    private var query = ""
    /** The source filter: "" all, "wa", "mail", "call". */
    private var src = ""
    private lateinit var srcRow: LinearLayout
    private val SOURCES = listOf(Triple("", "", "הכל"), Triple("wa", "💬", "וואטסאפ"), Triple("mail", "✉️", "מייל"), Triple("call", "📞", "שיחות"), Triple("other", "📝", "אחר"))

    /** Where a ticket came from: its stored sources, or its source label for older tickets; "other" when neither says. */
    private fun srcKeys(t: Fs.Ticket): Set<String> {
        val k = t.srcs.filter { it in setOf("wa", "mail", "call") }.toMutableSet()
        if (k.isEmpty()) {
            val s = t.source
            when {
                s.contains("וואטסאפ") || s.contains("whatsapp", true) -> k.add("wa")
                s.contains("מייל") || s.contains("ג'ימייל") || s.contains("אאוטלוק") || s.contains("mail", true) || s.contains("outlook", true) -> k.add("mail")
                s.contains("שיחה") || s == "call" || s == "callrec" -> k.add("call")
            }
        }
        if (k.isEmpty()) k.add("other")
        return k
    }
    private var all: List<Fs.Ticket> = emptyList()
    private lateinit var body: LinearLayout
    private val tabViews = HashMap<String, TextView>()
    // inbox
    private lateinit var inbox: LinearLayout
    private lateinit var warn: LinearLayout
    private lateinit var stabs: LinearLayout
    private var stabsScroll: HorizontalScrollView? = null
    private lateinit var summary: LinearLayout
    private lateinit var big1: TextView
    private lateinit var big2: TextView
    private lateinit var headName: TextView
    private lateinit var unclearBtn: TextView
    /** The screen behind the "לא ברור" button: what is not clear, and what was rejected, each on its own. */
    private lateinit var unclearScreen: LinearLayout
    private lateinit var unclearTabs: LinearLayout
    private lateinit var unclearBox: LinearLayout
    private var unclearTab = "unclear"
    private var unclearSign = ""
    private lateinit var searchRow: LinearLayout
    private lateinit var orderNote: TextView
    private lateinit var searchBox: EditText
    private var unclearItems: List<Filter.Pending> = emptyList()
    private var unclearWait = 0
    private lateinit var list: LinearLayout
    private lateinit var footer: TextView
    // tasks
    private lateinit var tasksBox: LinearLayout
    private lateinit var taskChips: LinearLayout
    private var taskFilter = ""
    private var showDoneTasks = false
    private var taskItems: List<Todo>? = null
    private lateinit var autoBtn: TextView
    private lateinit var meetBox: LinearLayout
    private lateinit var meetList: LinearLayout
    private var pendingRecord: Meetings.Meeting? = null
    // departments
    private lateinit var deptBox: LinearLayout
    private lateinit var deptList: LinearLayout
    // settings
    private lateinit var setBox: LinearLayout
    private var pickMany: ((List<Pair<String, List<String>>>) -> Unit)? = null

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
        // a new install signs in with Google first (its own locked area); the first phone never sees this
        if (!Fs.signedIn(this)) { startActivity(Intent(this, SignInActivity::class.java)); finish(); return }
        if (!Profile.wizardDone(this)) { startActivity(Intent(this, WizardActivity::class.java)) }
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Style.T.bg)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        // the header: name, microphone and menu, and on the requests tab the big summary
        val onHead = if (Style.darkHead()) 0xFFFFFFFF.toInt() else Style.T.text
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(30), dp(18), dp(14))
            background = if (Style.darkHead()) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF13233A.toInt(), 0xFF1F3452.toInt()))
                else GradientDrawable().apply { setColor(Style.T.soft) }
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        headName = text(16f, true, Style.T.accent).apply { this.text = Profile.title(this@MainActivity); letterSpacing = 0.02f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        top.addView(headName, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        top.addView(round("🔍") { openSearch() }.apply { contentDescription = "חיפוש" }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
        top.addView(round("⋮") { menu() }, LinearLayout.LayoutParams(dp(40), dp(40)))
        header.addView(top)
        summary = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        big1 = text(22f, color = onHead).apply { setPadding(0, dp(8), 0, 0) }
        big2 = text(28f, true, onHead)
        summary.addView(big1); summary.addView(big2)
        val acts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
        acts.addView(TextView(this).apply {
            this.text = "+ פנייה חדשה"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(Style.T.onAccent); setPadding(0, dp(11), 0, dp(11))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Style.T.accent) }
            setOnClickListener { newTicket() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        unclearBtn = TextView(this).apply {
            textSize = 15f; gravity = Gravity.CENTER; setTextColor(onHead); setPadding(0, dp(11), 0, dp(11))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(if (Style.darkHead()) 0x1FFFFFFF else Style.T.surface); setStroke(dp(1), if (Style.darkHead()) 0x33FFFFFF else Style.T.border) }
            setOnClickListener { openUnclear() }
        }
        acts.addView(unclearBtn, LinearLayout.LayoutParams(0, -2, 1f))
        summary.addView(acts)
        header.addView(summary)
        root.addView(header)

        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), 0) }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        // the tabs, at the bottom
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(6), dp(6), dp(6), dp(10))
            background = GradientDrawable().apply { setColor(Style.T.surface); setStroke(dp(1), Style.T.border) }
        }
        // the tabs: every icon and every label the same size (Settings is in the ⋮ menu)
        for ((k, icon, l) in listOf(Triple("inbox", "👥", "פניות"), Triple("meetings", "📅", "פגישות"),
                Triple("tasks", "📋", "משימות"))) {
            val sp = android.text.SpannableString("$icon\n$l")
            sp.setSpan(android.text.style.AbsoluteSizeSpan(22, true), 0, icon.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            val v = TextView(this).apply {
                text = sp; textSize = 12f; gravity = Gravity.CENTER; maxLines = 2; setPadding(dp(2), dp(4), dp(2), dp(4))
                setOnClickListener { show(k) }
            }
            tabViews[k] = v
            tabs.addView(v, LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginEnd = dp(4) })
        }
        root.addView(tabs)
        buildInbox(); buildUnclear(); buildTasks(); buildMeetings(); buildDepts(); setBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        window.statusBarColor = if (Style.darkHead()) 0xFF13233A.toInt() else Style.T.soft
        val pr = getSharedPreferences("crmnew", MODE_PRIVATE)
        if (pr.getBoolean("openSettings", false)) { pr.edit().putBoolean("openSettings", false).apply(); show("settings") } else show(intent.getStringExtra("tab")?.takeIf { it in tabViews } ?: "inbox")
    }

    private fun round(label: String, click: () -> Unit) = TextView(this).apply {
        text = label; textSize = 18f; gravity = Gravity.CENTER; setTextColor(if (Style.darkHead()) 0xFFFFFFFF.toInt() else Style.T.text)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (Style.darkHead()) 0x1FFFFFFF else Style.T.surface) }
        setOnClickListener { click() }
    }

    private fun show(k: String) {
        tab = k
        for ((key, v) in tabViews) {
            val on = key == k
            v.setTextColor(if (on) Style.T.accent else Style.T.muted)
            v.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            v.background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(if (on) Style.T.soft else 0) }
        }
        if (k != "inbox" && searchRow.visibility == View.VISIBLE) closeSearch()
        summary.visibility = if (k == "inbox") View.VISIBLE else View.GONE
        body.removeAllViews()
        when (k) {
            "inbox" -> { body.addView(inbox, LinearLayout.LayoutParams(-1, -1)); refresh() }
            "unclear" -> { body.addView(unclearScreen, LinearLayout.LayoutParams(-1, -1)); showUnclear(unclearItems, unclearWait); refresh() }
            "tasks" -> { body.addView(tasksBox, LinearLayout.LayoutParams(-1, -1)); loadTasks() }
            "meetings" -> { body.addView(meetBox, LinearLayout.LayoutParams(-1, -1)); loadMeetings() }
            "depts" -> { body.addView(deptBox, LinearLayout.LayoutParams(-1, -1)); loadDepts() }
            "settings" -> { body.addView(setBox, LinearLayout.LayoutParams(-1, -1)); buildSettings() }
        }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i) }
    /** What a notification asked to open. */
    private fun openAsked() { when (intent?.getStringExtra("action")) { "mailfault" -> { intent.removeExtra("action"); Boxes.showFaults(this) }; "morning" -> { intent.removeExtra("action"); Morning.open(this) } } }

    override fun onResume() {
        super.onResume(); running = true; Hourly.arm(applicationContext); Morning.arm(applicationContext); tick(); openAsked()
        Undo.showPending(this) { refresh() }
        if (tab == "tasks") loadTasks() else Thread { Fs.followUps(this)?.let { FollowUps.rescheduleAll(this, it) } }.start()
    }

    /** Back on an inner tab goes to the requests tab; on the requests tab it leaves the app as usual. */
    override fun onBackPressed() { if (tab != "inbox") show("inbox") else if (searchRow.visibility == View.VISIBLE) closeSearch() else super.onBackPressed() }
    override fun onPause() { super.onPause(); running = false }

    private fun tick() {
        if (!running) return
        if (tab == "inbox") { checkAccess(); refresh() } else if (tab == "unclear") refresh()
        ui.postDelayed({ tick() }, 6000)
    }

    // ---------- inbox ----------

    private fun buildInbox() {
        inbox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        warn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inbox.addView(warn)
        val search = EditText(this).apply {
            hint = "חיפוש, או שאלה בחופשי"; imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, _, _ -> question(); true }; textSize = 15f; setSingleLine(); textDirection = View.TEXT_DIRECTION_RTL
            setTextColor(Style.T.text); setHintTextColor(Style.T.muted)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Style.T.soft) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim() ?: ""; asked = null; render() }
            })
        }
        searchBox = search
        // closed until the magnifier at the top is tapped
        searchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        searchRow.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        searchRow.addView(text(14f, true, Style.T.accent).apply { this.text = "שאלה"; setPadding(dp(12), dp(8), dp(6), dp(8)); setOnClickListener { question() } })
        searchRow.addView(text(16f, true, Style.T.muted).apply { this.text = "✕"; contentDescription = "סגירת החיפוש"; setPadding(dp(8), dp(8), dp(6), dp(8)); setOnClickListener { closeSearch() } })
        inbox.addView(searchRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        askedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        inbox.addView(askedBox)
        stabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stabsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; layoutDirection = View.LAYOUT_DIRECTION_RTL; addView(stabs) }
        inbox.addView(stabsScroll)
        srcRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        inbox.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; layoutDirection = View.LAYOUT_DIRECTION_RTL; addView(srcRow) })
        orderNote = text(11f, color = Style.T.muted).apply { setPadding(0, dp(4), 0, dp(4)) }
        inbox.addView(orderNote)
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        autoBtn = text(13f, true, Style.T.accent).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8)); visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Style.T.soft) }
            setOnClickListener { showAuto() }
        }
        inner.addView(autoBtn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        hazardBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(hazardBox)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(list)
        footer = text(11f, color = Style.T.muted).apply { setPadding(0, dp(6), 0, dp(6)) }
        inner.addView(footer)
        inbox.addView(ScrollView(this).apply { addView(inner) }, LinearLayout.LayoutParams(-1, 0, 1f))
        Style.paint(inbox, resources.displayMetrics.density)
    }

    // ---------- search ----------

    private fun openSearch() {
        if (tab != "inbox") show("inbox")
        // the big numbers make room for the results
        searchRow.visibility = View.VISIBLE; summary.visibility = View.GONE
        searchBox.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.showSoftInput(searchBox, 0)
    }

    private fun closeSearch() {
        (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.hideSoftInputFromWindow(searchBox.windowToken, 0)
        searchRow.visibility = View.GONE; summary.visibility = if (tab == "inbox") View.VISIBLE else View.GONE
        if (searchBox.text.isNotEmpty()) searchBox.setText("")
    }

    // ---------- a question ----------

    private lateinit var askedBox: LinearLayout
    private var asked: Search.Asked? = null
    /** Every ticket ever kept, read when a question is asked. */
    private var pool: List<Fs.Ticket> = emptyList()

    private fun question() {
        val q = query
        if (q.length < 3) { Toast.makeText(this, "כותבים שאלה, למשל: מה פתוח על תאורה מהחודש?", Toast.LENGTH_LONG).show(); return }
        (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.hideSoftInputFromWindow(searchBox.windowToken, 0)
        askedBox.visibility = View.VISIBLE; askedBox.removeAllViews(); askedBox.addView(text(13f, color = Style.T.muted).apply { this.text = "מחפש..." })
        Thread {
            val every = Fs.allTickets(this) ?: all
            val a = Search.ask(this, q, every)
            ui.post { if (query == q) { pool = every; asked = a; render() } }
        }.start()
    }

    /** What was understood; a tap takes a part off. */
    private fun showAsked(n: Int) {
        val a = asked; askedBox.removeAllViews(); askedBox.visibility = if (a == null) View.GONE else View.VISIBLE
        a ?: return
        askedBox.addView(text(13f, true).apply { this.text = if (a.parts.isEmpty()) "לא הבנתי מה לחפש. אפשר לנסח אחרת." else "הבנתי (לחיצה מסירה) · $n פניות" })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in a.parts) row.addView(TextView(this).apply {
            text = p.label + "  ✕"; textSize = 13f; setTextColor(Style.T.text); setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(Style.T.soft) }
            setOnClickListener { asked = a.copy(parts = a.parts - p); render() }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        askedBox.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; layoutDirection = View.LAYOUT_DIRECTION_RTL; addView(row); setPadding(0, dp(4), 0, dp(4)) })
        if (a.simple) askedBox.addView(text(12f, color = Style.T.muted).apply { this.text = "חיפוש פשוט, בלי הבינה המלאכותית: היא לא עונה כרגע." })
        askedBox.addView(text(12f, color = Style.T.muted).apply { this.text = "מחפש בסיכום, בהודעה האחרונה ובמחלקה, גם בארכיון." })
    }

    // ---------- several residents on one thing ----------

    private lateinit var hazardBox: LinearLayout
    private var hazards: List<Hazard.Group> = emptyList()
    private var showMaybe = false

    private fun showHazards() {
        hazardBox.removeAllViews()
        if (query.isNotEmpty()) return
        fun line(s: String, strong: Boolean = true, click: () -> Unit) = hazardBox.addView(text(if (strong) 14f else 13f, strong, if (strong) Style.T.text else Style.T.muted).apply {
            this.text = s; setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { click() }
            if (strong) background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setStroke(dp(1), Style.T.accent); setColor(Style.T.surface) }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        for (g in hazards.filter { it.hazard.isNotEmpty() }) {
            line("🔗 ${g.title} · ${g.tickets.size - g.fresh.size} תושבים") { HazardDialog.open(this, g.hazard, all) { refresh() } }
            if (g.fresh.isNotEmpty()) line("אולי גם: " + g.fresh.joinToString(", ") { it.name }, false) { HazardDialog.suggest(this, g) { refresh() } }
        }
        for (g in hazards.filter { it.hazard.isEmpty() && it.strong }) line("${g.tickets.size} תושבים דיווחו: ${g.title}. אותו מפגע?") { HazardDialog.suggest(this, g) { refresh() } }
        val maybe = hazards.filter { it.hazard.isEmpty() && !it.strong }
        if (maybe.isEmpty()) return
        line((if (showMaybe) "▾" else "◂") + " אולי קשורות (${maybe.size})", false) { showMaybe = !showMaybe; showHazards() }
        if (showMaybe) for (g in maybe) line("${g.tickets.joinToString(", ") { it.name }}: ${g.title}", false) { HazardDialog.suggest(this, g) { refresh() } }
    }

    /** An invited user who was taken off the list: found out only when the server refuses his own place. */
    @Volatile private var removed = false
    @Volatile private var removedAt = 0L

    private fun checkAccess() {
        warn.removeAllViews()
        if (removed) {
            warn.addView(text(14f, color = Style.T.danger).apply { this.text = "החשבון ${Fs.email(this@MainActivity)} הוצא מרשימת המוזמנים, ולכן אין גישה לפניות. הן לא נמחקו. כדי לחזור, צריך לפנות למי שהזמין אותך." })
            warn.addView(Button(this).apply { this.text = "יציאה מהחשבון"; isAllCaps = false; setOnClickListener { Account.leave(this@MainActivity) } })
        }
        if (!NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)) {
            warn.addView(text(14f, color = Style.T.danger).apply { this.text = "✗ הקליטה כבויה: צריך לתת הרשאת התראות" })
            warn.addView(Button(this).apply { this.text = "לתת הרשאת התראות"; setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } })
        }
        if (!ScreenReader.on(this)) {
            warn.addView(text(13f, color = Style.T.warn).apply { this.text = "קריאת צ'אט כבויה: בלי זה התשובות שלך לא נקלטות והסטטוס לא משתנה לבד" })
            warn.addView(Button(this).apply { this.text = "להפעיל קריאת צ'אט (נגישות)"; setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
        }
        Style.paint(warn, resources.displayMetrics.density)
    }

    private val loading = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var loadAgain = false
    private val heavy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Reads and shows the list. One reading at a time: a call meanwhile makes it read once more. */
    private fun refresh() {
        loadAgain = true
        Thread {
            while (loadAgain) {
                if (!loading.compareAndSet(false, true)) return@Thread
                try { loadAgain = false; readList() } catch (_: Exception) {} finally { loading.set(false) }
            }
        }.start()
    }

    private fun readList() {
        // what is on the phone shows at once, also without a connection
        val unclear = Filter.unclear(this)
        val waitingN = Filter.waitingCount(this)
        ui.post { showUnclear(unclear, waitingN) }
        Fs.flush(this)
        val t = Fs.tickets(this)
        if (t != null) removed = false
        else if (Fs.isUsers(this) && Fs.refused && System.currentTimeMillis() - removedAt > 120_000) {
            removedAt = System.currentTimeMillis()
            try { removed = Fs.invited(this) == false } catch (_: Exception) {}
            Fs.refused = false
        }
        val pend = Fs.pending(this)
        val hz = if (t != null) try { Hazard.groups(this, t) } catch (_: Exception) { emptyList() } else hazards
        ui.post {
            if (t != null) all = t
            hazards = hz
            val waiting = all.count { (it.status == "new" || it.status == "work") && !it.archived }
            big1.text = "$waiting אנשים מחכים"
            big2.text = "${all.count { it.status != "closed" && !it.archived }} פניות פתוחות"
            footer.text = listOf(Fs.lastStatus, if (pend > 0) "ממתינות בטלפון: $pend" else "",
                if (SheetSync.on(this)) SheetSync.lastNote else "", ScreenReader.lastNote).filter { it.isNotBlank() }.joinToString(" · ")
            if (t == null && all.isEmpty()) { list.removeAllViews(); list.addView(text(14f, color = Style.T.muted).apply { this.text = "אין חיבור כרגע." }) }
            else render()
        }
        // the slow work (the AI, the sheet, the archive) runs next to it and never holds the list
        if (heavy.compareAndSet(false, true)) Thread { try { work(t) } finally { heavy.set(false) } }.start()
    }

    private fun work(t: List<Fs.Ticket>?) {
        val app = applicationContext
        try { Filter.process(app) } catch (_: Exception) {}
        try { Tasks.flush(app) } catch (_: Exception) {}
        if (t == null) return
        try { Who.fillOnce(app, t) } catch (_: Exception) {}
        try { Enricher.sweepOnce(app, t) } catch (_: Exception) {}
        try { Enricher.step(app, t) } catch (_: Exception) {}
        try { SheetSync.maybe(app) } catch (_: Exception) {}
        MailBoxes.bg(app)
        try { if (Fs.isUsers(app)) UserSheet.sync(app) } catch (_: Exception) {}
        try { if (Filter.familySweep(app, t) > 0) ui.post { refresh() } } catch (_: Exception) {}
        try { if (Enricher.sweepFriendly(app, t) > 0) ui.post { refresh() } } catch (_: Exception) {}
        try { CallRecs.scan(app) } catch (_: Exception) {}
        try { Later.go(app) } catch (_: Exception) {}
        try { if (Archive.step(app, t) > 0) ui.post { refresh() } } catch (_: Exception) {}
        try { if (Hazard.learn(app, t)) ui.post { refresh() } } catch (_: Exception) {}
        try { DeptRemind.check(app, t) } catch (_: Exception) {}
    }

    private val OPEN_TABS get() = Fs.STATUSES.filter { it.first != "closed" }

    /**
     * The tickets of the chosen status, after the search. A search also finds closed and archived tickets.
     * Urgent first. Then in "חדשות" the newest first, and in the other statuses whoever waits the longest.
     */
    private fun shown(): List<Fs.Ticket> {
        asked?.let { a -> val now = all.associateBy { it.id }; return Search.find(pool.map { now[it.id] ?: it }, a.parts) }
        val q = query
        val qd = q.filter { it.isDigit() }
        return all.filter { if (q.isEmpty()) it.status == status && !it.archived else true }
            .filter { src.isEmpty() || src in srcKeys(it) }
            .filter { q.isEmpty() || it.name.contains(q) || it.summary.contains(q) || it.lastText.contains(q) || it.div.contains(q) || it.dep.contains(q) ||
                it.aliases.any { a -> a.contains(q) } || (qd.length >= 3 && it.phone.filter { c -> c.isDigit() }.contains(qd)) }
            .sortedWith(if (q.isEmpty() && status == "new") compareByDescending<Fs.Ticket> { it.urgent }.thenByDescending { it.updated }
                else compareByDescending<Fs.Ticket> { it.urgent }.thenBy { it.updated })
    }

    private fun render() {
        // a source with nothing in the chosen status never stays selected
        if (src.isNotEmpty() && all.none { it.status == status && !it.archived && src in srcKeys(it) }) src = ""
        val autoN = Archive.autoList(all).size
        autoBtn.visibility = if (query.isEmpty() && status == "new") View.VISIBLE else View.GONE
        autoBtn.text = if (autoN > 0) "🗄 נכנסו לארכיון לבד · $autoN · לבדיקה" else "🗄 נכנסו לארכיון לבד · אין כרגע"
        stabs.removeAllViews()
        if (status == "closed") status = "new"
        for ((k, l) in OPEN_TABS) {
            val mine = all.filter { it.status == k && !it.archived }
            val n = mine.size
            val on = k == status
            val parts = SOURCES.drop(1).map { (key, icon, _) -> icon to mine.count { key in srcKeys(it) } }.filter { it.second > 0 }
            // one source: just its icon next to the count (no second number); several: how many from each
            // only the number on the chip; the source row below shows the split of the chosen chip
            val label = "$l  $n"
            stabs.addView(TextView(this).apply {
                text = label; gravity = Gravity.CENTER
                textSize = 15f; setTextColor(if (on) Style.T.onAccent else Style.T.text)
                if (on) typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(14), dp(9), dp(14), dp(9))
                background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); if (on) setColor(Style.T.accent) else { setColor(Style.T.surface); setStroke(dp(1), Style.T.border) } }
                setOnClickListener { status = k; src = ""; render() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        // the source row: all, WhatsApp, mail, calls; a tap filters the list
        srcRow.removeAllViews()
        val inStatus = all.filter { it.status == status && !it.archived }
        for ((key, icon, name) in SOURCES) {
            val n = if (key == "") inStatus.size else inStatus.count { key in srcKeys(it) }
            if (key == "other" && n == 0) continue // "אחר" only when some ticket has no known source
            val on = key == src
            srcRow.addView(TextView(this).apply {
                text = (if (icon.isEmpty()) "" else "$icon ") + "$name $n"; textSize = 15f; gravity = Gravity.CENTER
                setTextColor(if (on) Style.T.onAccent else Style.T.text); if (on) typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(14), dp(9), dp(14), dp(9))
                background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(if (on) Style.T.accent else Style.T.soft) }
                setOnClickListener { src = key; render() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        // the chosen status is always fully on screen ("חדשות" at the right edge was cut)
        val chosen = stabs.getChildAt(OPEN_TABS.indexOfFirst { it.first == status }.coerceAtLeast(0))
        stabsScroll?.post { chosen?.let { it.requestRectangleOnScreen(android.graphics.Rect(-dp(8), 0, it.width + dp(8), it.height), true) } }
        list.removeAllViews()
        val items = shown()
        orderNote.text = (if (query.isEmpty() && status == "new") "דחופות קודם, ואז החדשות ביותר" else "דחופות קודם, ואז מי שמחכה הכי הרבה") + ". החלקה ימינה: טופל · החלקה שמאלה: למחלקה"
        showAsked(items.size); showHazards()
        if (items.isEmpty()) list.addView(text(14f, color = Style.T.muted).apply {
            this.text = if (query.isNotEmpty()) "לא נמצאו פניות" else "אין כאן פניות כרגע"; gravity = Gravity.CENTER; setPadding(0, dp(30), 0, dp(30))
        }, LinearLayout.LayoutParams(-1, -2))
        for (t in if (asked != null) items.take(200) else items) list.addView(ticketCard(t), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    private fun ago(h: Long) = when { h < 1 -> "עכשיו"; h < 24 -> "לפני $h שע'"; else -> "לפני ${h / 24} ימים" }

    private fun ticketCard(t: Fs.Ticket): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setStroke(dp(1), if (t.urgent) Style.GOLD else Style.T.border); setColor(Style.T.surface) }
        }
        // a bar in the status color on the right edge, the first letter, then name, summary and details
        card.addView(View(this).apply { background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(Style.statusColor(t.status)) } },
            LinearLayout.LayoutParams(dp(4), dp(52)).apply { marginEnd = dp(8) })
        card.addView(TextView(this).apply {
            text = t.name.trim().firstOrNull { it.isLetterOrDigit() }?.toString() ?: "#"; textSize = 17f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setTextColor(Style.T.accent)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Style.T.soft) }
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(10) })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r1.addView(text(16f, true).apply { this.text = t.name; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        if (t.urgent) r1.addView(TextView(this).apply {
            text = "דחוף"; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Style.ON_GOLD); setPadding(dp(8), dp(1), dp(8), dp(1))
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(Style.GOLD) }
        })
        body.addView(r1)
        body.addView(text(14f, color = Style.T.sub).apply {
            this.text = t.summary.takeIf { it.isNotBlank() && it != "-" } ?: t.lastText
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(3), 0, dp(4))
        })
        val r3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r3.addView(TextView(this).apply {
            val none = t.div.isEmpty()
            text = if (none) "בלי מחלקה" else t.div + (if (t.dep.isEmpty()) "" else " · ${t.dep}")
            textSize = 11f; maxLines = 1; setTextColor(if (none) Style.T.muted else Style.T.text); setPadding(dp(8), dp(1), dp(8), dp(1))
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); if (none) setStroke(dp(1), Style.T.border) else setColor(Style.T.soft) }
        })
        val meta = (listOf(ago(t.hours())) + (if (t.prev.isNotEmpty()) listOf("↩ הייתה פנייה קודמת") else emptyList()) +
            (if (t.calls > 0) listOf("📞 ${t.calls}") else emptyList()) +
            (if (t.hazard.isNotEmpty()) listOf("🔗 מפגע משותף") else emptyList()) +
            (if (t.stale) listOf("שבוע בלי תזוזה") else emptyList()) +
            (if (t.solved && t.status != "closed") listOf("✔ נראה שהסתיים") else emptyList()) +
            (if (Auto.last(this, t.id)?.to?.optString("status") == t.status) listOf("🔁 עברה לבד") else emptyList())).joinToString(" · ")
        r3.addView(text(11f, color = Style.T.muted).apply { this.text = "  $meta"; maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(r3)
        card.addView(body, LinearLayout.LayoutParams(0, -2, 1f))
        // one button: opens the conversation where the request came from
        val src = when { "wa" in t.srcs -> "wa"; "mail" in t.srcs -> "mail"; "call" in t.srcs -> "call"; else -> "wa" }
        card.addView(TextView(this).apply {
            text = when (src) { "mail" -> "✉"; "call" -> "📞"; else -> "💬" }; textSize = 17f; gravity = Gravity.CENTER; setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(when (src) { "mail" -> 0xFFD9483B.toInt(); "call" -> 0xFF7B61C9.toInt(); else -> 0xFF25A35A.toInt() }) }
            setOnClickListener { openSource(t, src) }
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(8) })
        swipe(card, t)
        return card
    }

    /** The card's one button. WhatsApp and the dialer open with nothing sent; a mail opens from the ticket. */
    private fun openSource(t: Fs.Ticket, src: String) {
        val phone = Wa.phoneFor(this, t)
        when (src) {
            "call" -> if (phone.isNotBlank()) startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + phone.filter { it.isDigit() || it == '+' })))
                      else Toast.makeText(this, "אין מספר טלפון לפנייה הזאת", Toast.LENGTH_SHORT).show()
            "mail" -> startActivity(Intent(this, TicketActivity::class.java).putExtra("id", t.id).putExtra("action", "mail"))
            else -> Wa.open(this, phone, "", business = t.business, name = t.name)
        }
    }

    /** Right: close. Left: transfer to a department. A light tap opens the ticket. */
    private fun swipe(v: View, t: Fs.Ticket) {
        var x0 = 0f; var dx = 0f; var moved = false
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.rawX; dx = 0f; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    dx = e.rawX - x0
                    if (Math.abs(dx) > dp(10)) { moved = true; view.parent.requestDisallowInterceptTouchEvent(true) }
                    view.translationX = dx; view.alpha = 1f - minOf(0.5f, Math.abs(dx) / (view.width.coerceAtLeast(1) * 1.5f)); true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.animate().translationX(0f).alpha(1f).setDuration(150).start()
                    if (e.actionMasked == MotionEvent.ACTION_UP) when {
                        dx > dp(90) -> closeTicket(t)
                        dx < -dp(90) -> Dialogs.transfer(this, t) { refresh() }
                        !moved -> startActivity(Intent(this, TicketActivity::class.java).putExtra("id", t.id))
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun closeTicket(t: Fs.Ticket) {
        Thread {
            val snap = Undo.take(this, t.id)
            val ok = Fs.updateTicket(this, t.id, mapOf("status" to "closed", "note" to "סומנה כטופל"))
            ui.post {
                if (ok) Dialogs.howClosed(this, t) { Undo.offer(this, "סומנה כטופל", snap) { refresh() }; refresh() }
                else { Toast.makeText(this, "לא נשמר", Toast.LENGTH_LONG).show(); refresh() }
            }
        }.start()
    }

    private fun newTicket() {
        val name = EditText(this).apply { hint = "שם (כמו בוואטסאפ)"; textDirection = View.TEXT_DIRECTION_RTL }
        val what = EditText(this).apply { hint = "מה הבקשה"; textDirection = View.TEXT_DIRECTION_RTL; minLines = 2 }
        val phone = EditText(this).apply { hint = "טלפון (לא חובה)"; inputType = InputType.TYPE_CLASS_PHONE }
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(name); addView(what); addView(phone)
            addView(Dialogs.contactButton(this@MainActivity) { n, p -> if (name.text.isBlank()) name.setText(n); phone.setText(p) }) }
        AlertDialog.Builder(this, Style.dialogTheme()).setTitle("פנייה חדשה").setView(ScrollView(this).apply { addView(f) })
            .setPositiveButton("פתיחה") { _, _ ->
                val n = name.text.toString().trim(); if (n.isEmpty()) return@setPositiveButton
                Thread {
                    Fs.newTicket(this, n, what.text.toString().trim(), phone = phone.text.toString().trim())
                    ui.post { status = "new"; refresh() }
                }.start()
            }.setNegativeButton("ביטול", null).show()
        Style.paint(f, resources.displayMetrics.density)
    }

    private fun menu() {
        val items = arrayOf("⚙️ הגדרות", "🏢 מחלקות", "🗄 ארכיון", "📊 דוח לאקסל עם סיכום (בוחרים טווח)", "ייצוא הרשימה שעל המסך לאקסל", "סנכרון עם הגיליון עכשיו", "אשף הפתיחה")
        AlertDialog.Builder(this, Style.dialogTheme()).setItems(items) { _, i ->
            when (i) {
                0 -> show("settings")
                1 -> show("depts")
                2 -> startActivity(Intent(this, ArchiveActivity::class.java).putExtra("q", query))
                3 -> Report.pick(this)
                4 -> Export.tickets(this, shown(), if (query.isNotEmpty()) "חיפוש" else Fs.STATUSES.firstOrNull { it.first == status }?.second ?: "")
                5 -> if (!SheetSync.on(this)) Toast.makeText(this, "אין עדיין חלון לגיליון. מגדירים בהגדרות.", Toast.LENGTH_LONG).show()
                     else Thread { SheetSync.sync(this, whole = true); ui.post { Toast.makeText(this, SheetSync.lastNote, Toast.LENGTH_LONG).show(); refresh() } }.start()
                6 -> startActivity(Intent(this, WizardActivity::class.java))
            }
        }.show()
    }

    // ---------- voice commands ----------

    private fun listen() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "למשל: תסגור את הפנייה של דנה כהן")
        try { startActivityForResult(i, 11) } catch (e: Exception) {
            Toast.makeText(this, "זיהוי הדיבור של הטלפון לא זמין", Toast.LENGTH_LONG).show()
        }
    }

    private fun heard(said: String) {
        val wait = AlertDialog.Builder(this, Style.dialogTheme()).setMessage("שמעתי: \"$said\"\nמבין...").show()
        Thread {
            val t = if (all.isNotEmpty()) all else (Fs.tickets(this) ?: emptyList())
            val d = Fs.depts(this) ?: emptyList()
            val cmd = Voice.understand(this, said, t, d)
            ui.post { wait.dismiss(); confirm(said, cmd) }
        }.start()
    }

    private fun confirm(said: String, cmd0: Voice.Cmd) {
        var cmd = cmd0
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        f.addView(text(12f, color = Style.T.muted).apply { this.text = "שמעתי: \"$said\"" })
        f.addView(text(16f).apply { this.text = Voice.describe(cmd); setPadding(0, dp(8), 0, dp(4)) })
        val name = EditText(this).apply { setText(cmd.name); hint = "שם לפנייה" }
        if (cmd.action == "open") f.addView(name)
        val miss = Voice.missing(cmd)
        if (miss.isNotEmpty() && cmd.action != "open") f.addView(text(13f, color = Style.T.warn).apply { this.text = miss })
        val b = AlertDialog.Builder(this, Style.dialogTheme()).setTitle("זה מה שהבנתי").setView(f)
            .setNegativeButton("ביטול", null).setNeutralButton("שוב") { _, _ -> listen() }
        if (miss.isEmpty() || cmd.action == "open") b.setPositiveButton("לבצע") { _, _ ->
            if (cmd.action == "open") cmd = cmd.copy(name = name.text.toString().trim())
            if (Voice.missing(cmd).isNotEmpty()) { Toast.makeText(this, Voice.missing(cmd), Toast.LENGTH_LONG).show(); return@setPositiveButton }
            if (cmd.action == "transfer") { Dialogs.transfer(this, cmd.ticket!!, cmd.dept) { refresh() }; return@setPositiveButton }
            Thread { val r = Voice.run(this, cmd); ui.post { Toast.makeText(this, r, Toast.LENGTH_LONG).show(); refresh(); if (tab == "tasks") loadTasks() } }.start()
        }
        b.show()
        Style.paint(f, resources.displayMetrics.density)
    }

    // ---------- manager tasks ----------

    private lateinit var taskList: LinearLayout

    /** The safeguard: everything the app moved to the archive by itself, to keep there or bring back. */
    private fun showAuto() {
        val items = Archive.autoList(all)
        if (items.isEmpty()) { Toast.makeText(this, "כרגע אין שיחות שעברו לארכיון לבד. כשיהיו, הן יופיעו כאן לבדיקה.", Toast.LENGTH_LONG).show(); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(8)); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val d = AlertDialog.Builder(this, Style.dialogTheme()).setTitle("נכנסו לארכיון לבד (${items.size})")
            .setView(ScrollView(this).apply { addView(box) }).setNegativeButton("סגירה") { _, _ -> refresh() }.create()
        box.addView(text(12.5f, color = Style.T.muted).apply { this.text = "שיחות שהאפליקציה העבירה לבד, כי לא נראתה בהן בקשה. שום דבר לא נמחק."; setPadding(0, 0, 0, dp(8)) })
        for (t in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Style.T.surface); setStroke(dp(1), Style.T.border) }
            }
            row.addView(text(15f, true).apply { this.text = t.name })
            row.addView(text(13f, color = Style.T.sub).apply { this.text = listOf(t.closeReason.ifBlank { "משפחה וחברים" }, t.summary.ifBlank { t.lastText }.take(80)).filter { it.isNotBlank() }.joinToString(" · ") })
            row.setOnClickListener { startActivity(Intent(this, TicketActivity::class.java).putExtra("id", t.id)) }
            val acts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
            fun act(label: String, primary: Boolean, f: () -> Boolean) = TextView(this).apply {
                this.text = label; textSize = 13.5f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(8), 0, dp(8))
                setTextColor(if (primary) Style.T.onAccent else Style.T.text)
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(if (primary) Style.T.accent else Style.T.soft) }
                setOnClickListener { isEnabled = false; Thread { val snap = Undo.take(this@MainActivity, t.id); val ok = f(); ui.post { if (ok) { row.visibility = View.GONE; Undo.offer(this@MainActivity, if (primary) "הוחזרה לפניות" else "נשארה בארכיון", snap) { refresh() } } else { isEnabled = true; Toast.makeText(this@MainActivity, "לא נשמר, אין חיבור", Toast.LENGTH_SHORT).show() } } }.start() }
            }
            acts.addView(act("להשאיר", false) { Archive.keep(this, t) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            acts.addView(act("להחזיר לפניות", true) { Archive.restore(this, t, "new") }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(acts)
            box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        d.setOnDismissListener { refresh() }
        d.show()
    }

    // ---------- meetings from the phone's calendar (Outlook synced), read-only ----------

    private fun buildMeetings() {
        meetBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        meetList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        meetBox.addView(ScrollView(this).apply { addView(meetList) }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun loadMeetings() {
        meetList.removeAllViews()
        if (!Meetings.allowed(this)) {
            meetList.addView(text(15f).apply { this.text = "כדי לראות כאן את הפגישות מהיומן, צריך לאשר לאפליקציה לקרוא את היומן בטלפון. שום דבר ביומן לא משתנה ולא נמחק."; setPadding(0, dp(8), 0, dp(8)) })
            meetList.addView(text(13f, color = Style.T.muted).apply { this.text = "פגישות מאאוטלוק מגיעות ליומן של הטלפון כשבאפליקציית Outlook מופעל: הגדרות ← החשבון ← סנכרון יומנים." })
            meetList.addView(Button(this).apply { this.text = "חיבור היומן"; setOnClickListener { requestPermissions(arrayOf(android.Manifest.permission.READ_CALENDAR), 41) } })
            return
        }
        meetList.addView(text(14f, color = Style.T.muted).apply { this.text = "טוען..." })
        Thread {
            val fu = Fs.followUps(this) ?: emptyList()
            val list = Meetings.forTab(this, fu)
            val tickets = if (all.isNotEmpty()) all else (Fs.tickets(this) ?: emptyList())
            Meetings.link(list, tickets)
            ui.post { showMeetings(list, fu) }
        }.start()
    }

    private fun showMeetings(list: List<Meetings.Meeting>, fu: List<Fs.FollowUp>) {
        meetList.removeAllViews()
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(12f, color = Style.T.muted).apply { this.text = "מהיומן בטלפון, שבועיים קדימה. פגישה יורדת מכאן חצי שעה אחרי שנגמרה, אלא אם יש לה מטלת המשך." }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(text(13f, color = Style.T.accent).apply { this.text = "יומנים"; setPadding(dp(10), dp(6), 0, dp(6)); setOnClickListener { pickCalendars() } })
        meetList.addView(top)
        if (RecordService.processing.isNotEmpty()) meetList.addView(text(13f, true, Style.T.accent).apply { this.text = "מכין פרוטוקול מההקלטה האחרונה. תקבל התראה כשהוא יישמר."; setPadding(0, dp(6), 0, 0) })
        if (list.isEmpty()) { meetList.addView(text(14f, color = Style.T.muted).apply { this.text = "אין פגישות בשבועיים הקרובים ביומנים שנבחרו."; setPadding(0, dp(16), 0, dp(16)) }); return }
        var lastDay = ""
        for (mt in list) {
            val d = Meetings.day(mt)
            if (d != lastDay) { lastDay = d; meetList.addView(text(14f, true, Style.T.sub).apply { this.text = d; setPadding(0, dp(12), 0, dp(4)) }) }
            meetList.addView(meetingCard(mt, fu.filter { it.meeting == mt.key && !it.done }), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    private fun meetingCard(mt: Meetings.Meeting, follow: List<Fs.FollowUp>): View {
        val now = System.currentTimeMillis()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
            val live = now in mt.begin..mt.end
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Style.T.surface); setStroke(dp(if (live) 2 else 1), if (live) Style.T.accent else Style.T.border) }
        }
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(text(16f, true).apply { this.text = mt.title }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(13f, color = Style.T.muted).apply { this.text = Meetings.time(mt) })
        })
        if (mt.place.isNotBlank()) card.addView(text(13f, color = Style.T.muted).apply { this.text = "📍 " + mt.place })
        if (mt.ticket.isNotEmpty()) card.addView(text(13f, color = Style.T.accent).apply {
            this.text = "פנייה: ${mt.ticketName} ←"; setPadding(0, dp(4), 0, 0)
            setOnClickListener { startActivity(Intent(this@MainActivity, TicketActivity::class.java).putExtra("id", mt.ticket)) }
        })
        follow.forEach { f -> card.addView(text(13f, color = Style.T.sub).apply { this.text = "📌 " + f.text + (if (f.at > 0) " · " + FollowUps.whenText(f.at) else "") }) }
        val acts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        val isRec = RecordService.recording == mt.key
        acts.addView(TextView(this).apply {
            this.text = if (isRec) "⏹ סיום הקלטה" else "🎙 הקלטה"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(if (isRec) Style.T.onAccent else Style.T.text); setPadding(0, dp(9), 0, dp(9))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(if (isRec) Style.T.danger else Style.T.soft) }
            setOnClickListener {
                when {
                    isRec -> { RecordService.stop(this@MainActivity); Toast.makeText(this@MainActivity, "ההקלטה נעצרה. תקבל התראה כשהפרוטוקול יישמר.", Toast.LENGTH_LONG).show(); ui.postDelayed({ loadMeetings() }, 800) }
                    RecordService.recording.isNotEmpty() -> Toast.makeText(this@MainActivity, "כבר מקליטים פגישה אחרת", Toast.LENGTH_SHORT).show()
                    checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED -> { pendingRecord = mt; requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 42) }
                    else -> startRecord(mt)
                }
            }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        acts.addView(TextView(this).apply {
            this.text = "＋ מטלת המשך"; textSize = 14f; gravity = Gravity.CENTER; setTextColor(Style.T.text); setPadding(0, dp(9), 0, dp(9))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Style.T.soft) }
            setOnClickListener { FollowUps.edit(this@MainActivity, mt.ticket, mt.ticketName.ifBlank { mt.title }, null, mt.key) { loadMeetings() } }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(acts)
        return card
    }

    private fun startRecord(mt: Meetings.Meeting) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 43)
        RecordService.start(this, mt.key, mt.title, Meetings.stamp(mt), mt.ticket)
        Toast.makeText(this, "מקליט. אפשר לכבות את המסך. לסיום: \"סיום הקלטה\" כאן או בהתראה.", Toast.LENGTH_LONG).show()
        ui.postDelayed({ if (tab == "meetings") loadMeetings() }, 800)
    }

    private fun pickCalendars() {
        Thread {
            val cals = Meetings.calendars(this); val chosen = Meetings.chosen(this)
            ui.post {
                if (cals.isEmpty()) { Toast.makeText(this, "לא נמצאו יומנים בטלפון", Toast.LENGTH_LONG).show(); return@post }
                val names = cals.map { it.name + (if (it.account.isNotBlank() && it.account != it.name) " · " + it.account else "") }.toTypedArray()
                val on = BooleanArray(cals.size) { cals[it].id in chosen }
                AlertDialog.Builder(this, Style.dialogTheme()).setTitle("מאילו יומנים להציג פגישות")
                    .setMultiChoiceItems(names, on) { _, i, v -> on[i] = v }
                    .setPositiveButton("שמירה") { _, _ -> Meetings.setChosen(this, cals.filterIndexed { i, _ -> on[i] }.map { it.id }.toSet()); loadMeetings() }
                    .setNegativeButton("ביטול", null).show()
            }
        }.start()
    }

    // ---------- tasks: the manager's, the user's own and the follow-ups of the tickets, in one list by date ----------

    /** One line of the list. It is only a view: manager tasks and follow-ups stay saved where they always were. */
    private class Todo(val task: Fs.Task?, val follow: Fs.FollowUp?) {
        val text = task?.text ?: follow!!.text
        val done = task?.done ?: follow!!.done
        val created = task?.created ?: follow!!.created
        val urgent = task?.prio == "urgent"
        /** A follow-up has an hour; a task has only a day (midnight). */
        val at = if (task != null) Tasks.dueDay(task) else follow!!.at
        val kind = if (task != null) (if (Tasks.ofManager(task)) "boss" else "mine") else if (follow!!.ticket.isNotEmpty()) "ticket" else "mine"
    }

    private fun buildTasks() {
        tasksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(21f, true).apply { this.text = "משימות" }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(TextView(this).apply {
            this.text = "+ משימה חדשה"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Style.T.onAccent); setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(Style.T.accent) }
            setOnClickListener { editTask(null) }
        })
        tasksBox.addView(top)
        taskChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, dp(4)) }
        tasksBox.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; layoutDirection = View.LAYOUT_DIRECTION_RTL; addView(taskChips) })
        taskList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(16)) }
        tasksBox.addView(ScrollView(this).apply { addView(taskList) }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun readTasks(): List<Todo>? {
        val t = Fs.tasks(this); val f = Fs.followUps(this)
        if (f != null) FollowUps.rescheduleAll(this, f)
        return if (t == null || f == null) null else t.map { Todo(it, null) } + f.map { Todo(null, it) }
    }

    private fun loadTasks() {
        Thread {
            val a = readTasks()
            ui.post { taskItems = a; showTasks() }
            // what was ticked in Google Tasks comes back with the sync
            val before = SheetSync.syncedAt(this)
            try { SheetSync.maybe(this) } catch (_: Exception) {}
            if (SheetSync.syncedAt(this) != before) { val b = readTasks(); ui.post { if (b != null) taskItems = b; showTasks() } }
        }.start()
    }

    private fun showTasks() {
        taskList.removeAllViews(); taskChips.removeAllViews()
        val items = taskItems
        if (items == null) { taskList.addView(text(14f, color = Style.T.danger).apply { this.text = "אין חיבור כרגע." }); return }
        val openAll = items.filter { !it.done }
        for ((k, l) in listOf("" to "הכול", "boss" to "מהמנהל", "ticket" to "מפניות", "mine" to "שלי")) {
            val on = k == taskFilter
            taskChips.addView(TextView(this).apply {
                this.text = "$l  ${openAll.count { k.isEmpty() || it.kind == k }}"; textSize = 13f; setPadding(dp(12), dp(6), dp(12), dp(6))
                setTextColor(if (on) Style.T.onAccent else Style.T.text); if (on) typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(if (on) Style.T.accent else Style.T.soft) }
                setOnClickListener { taskFilter = k; showTasks() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        fun mine(l: List<Todo>) = l.filter { taskFilter.isEmpty() || it.kind == taskFilter }
        val open = mine(openAll)
        val cal = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
        val today = cal.timeInMillis; cal.add(java.util.Calendar.DAY_OF_MONTH, 1); val tomorrow = cal.timeInMillis
        val now = System.currentTimeMillis()
        // a task without an hour is late only when its day is over
        fun group(x: Todo) = when { x.at <= 0 -> 3; x.at < (if (x.follow != null) now else today) -> 0; x.at < tomorrow -> 1; else -> 2 }
        if (open.isEmpty()) taskList.addView(text(14f, color = Style.T.muted).apply { this.text = "אין משימות פתוחות"; setPadding(0, dp(16), 0, dp(16)) })
        val byGroup = open.groupBy { group(it) }
        listOf("באיחור", "היום", "בהמשך", "בלי תאריך").forEachIndexed { i, title ->
            val g = byGroup[i] ?: return@forEachIndexed
            taskList.addView(text(14f, true, if (i == 0) Style.T.danger else Style.T.sub).apply { this.text = "$title · ${g.size}"; setPadding(0, dp(10), 0, dp(4)) })
            // by date; on the same day (and without a date) urgent first, then the newest
            g.sortedWith(compareBy<Todo> { if (i == 2) it.at else 0L }.thenByDescending { it.urgent }.thenBy { it.at }.thenByDescending { it.created })
                .forEach { taskList.addView(taskRow(it, i == 0), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }) }
        }
        val done = mine(items.filter { it.done }).sortedByDescending { it.created }
        if (done.isNotEmpty()) {
            taskList.addView(text(13.5f, true, Style.T.accent).apply {
                this.text = if (showDoneTasks) "הסתרת משימות שבוצעו" else "משימות שבוצעו · ${done.size}"; setPadding(0, dp(12), 0, dp(6))
                setOnClickListener { showDoneTasks = !showDoneTasks; showTasks() }
            })
            if (showDoneTasks) done.take(50).forEach { taskList.addView(taskRow(it, false), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }) }
        }
        val (ok, line) = SheetSync.gtLine(this)
        if (line.isNotEmpty()) taskList.addView(text(12.5f, color = if (ok) Style.T.muted else Style.T.warn).apply { this.text = line; setPadding(0, dp(8), 0, 0) })
    }

    private fun taskRow(x: Todo, late: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10)); alpha = if (x.done) 0.6f else 1f
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(Style.T.surface); setStroke(dp(1), if (late) Style.T.danger else Style.T.border) }
        }
        row.addView(TextView(this).apply {
            text = if (x.done) "✓" else ""; textSize = 16f; gravity = Gravity.CENTER; setTextColor(Style.T.onAccent)
            contentDescription = if (x.done) "להחזיר לפתוחות" else "בוצע"
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; if (x.done) setColor(Style.T.accent) else { setColor(0); setStroke(dp(2), Style.T.muted) } }
            setOnClickListener {
                isEnabled = false
                Thread {
                    val ok = if (x.task != null) Fs.saveTask(this@MainActivity, x.task.copy(done = !x.done)) else FollowUps.setDone(this@MainActivity, x.follow!!, !x.done)
                    if (ok) SheetSync.bg(this@MainActivity, true)
                    ui.post { if (!ok) Toast.makeText(this@MainActivity, "לא נשמר, אין חיבור", Toast.LENGTH_SHORT).show(); loadTasks() }
                }.start()
            }
        }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(10) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(15f, true, if (x.done) Style.T.muted else Style.T.text).apply { this.text = x.text; if (!x.done) maxLines = 6; ellipsize = android.text.TextUtils.TruncateAt.END })
        val f = x.follow; val k = x.task
        val bits = if (f != null) listOf(if (f.ticket.isEmpty()) "✍ " + f.name.ifBlank { "ידני" } else "📌 פנייה: ${f.name}", FollowUps.whenText(f.at))
            else listOf(when (k!!.src) { "wa" -> "📋 מהמנהל · וואטסאפ"; "mail" -> "📋 מהמנהל · מייל"; "voice" -> "🎤 בפקודה קולית"; else -> "✍ ידני" },
                if (k.due.isNotBlank()) "יעד: ${k.due}" else "", if (k.prio == "later") Tasks.label(k.prio) else "")
        col.addView(text(12.5f, color = if (late) Style.T.danger else Style.T.muted).apply { this.text = bits.filter { it.isNotBlank() }.joinToString(" · ") })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (x.urgent && !x.done) row.addView(text(12f, color = 0xFFFFFFFF.toInt()).apply {
            this.text = "דחוף"; setPadding(dp(10), dp(4), dp(10), dp(4)); background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setColor(Style.T.danger) }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        // a tap: the ticket of a follow-up, or the task itself; a long one always edits
        fun edit() { if (f != null) FollowUps.edit(this, f.ticket, f.name, f) { loadTasks() } else editTask(k) }
        row.setOnClickListener { if (f != null && f.ticket.isNotEmpty()) startActivity(Intent(this, TicketActivity::class.java).putExtra("id", f.ticket)) else edit() }
        row.setOnLongClickListener { edit(); true }
        return row
    }

    /** A new task ([old] == null), or an existing one: its words, priority and date, and a delete button. */
    private fun editTask(old: Fs.Task?) {
        val t = EditText(this).apply { hint = "מה צריך לעשות"; textDirection = View.TEXT_DIRECTION_RTL; minLines = 2; setText(old?.text ?: "") }
        var prio = old?.prio ?: "normal"
        val sp = spin(Tasks.PRIOS.map { it.second }, Tasks.PRIOS.indexOfFirst { it.first == prio }.coerceAtLeast(0)) { prio = Tasks.PRIOS[it].first }
        val due = EditText(this).apply { hint = "תאריך יעד (לא חובה), למשל: מחר או 28/12"; textDirection = View.TEXT_DIRECTION_RTL; setText(old?.due ?: "") }
        val pick = btn("📅 בחירת תאריך") {
            val cal = java.util.Calendar.getInstance(); val year = cal.get(java.util.Calendar.YEAR)
            old?.let { Tasks.dueDay(it) }?.takeIf { it > 0 }?.let { cal.timeInMillis = it }
            android.app.DatePickerDialog(this, { _, y, m, d -> due.setText("$d/${m + 1}" + (if (y == year) "" else "/$y")) },
                cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH)).show()
        }
        val f = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(t); addView(sp); addView(due); addView(pick)
            if (old == null) addView(text(12f, color = Style.T.muted).apply { this.text = "אפשר גם לשתף הודעה מוואטסאפ להמוקד שלי ולבחור \"שמירה כמשימת מנהל\"." }) }
        val b = AlertDialog.Builder(this, Style.dialogTheme()).setTitle(if (old == null) "משימה חדשה" else "עריכת משימה").setView(ScrollView(this).apply { addView(f) })
            .setPositiveButton("שמירה", null).setNegativeButton("ביטול", null)
        if (old != null) b.setNeutralButton("מחיקה") { _, _ ->
            AlertDialog.Builder(this, Style.dialogTheme()).setMessage("למחוק את המשימה?")
                .setPositiveButton("מחיקה") { _, _ -> Thread { if (Fs.deleteTask(this, old.id)) SheetSync.gone(this, old.id); ui.post { loadTasks() } }.start() }
                .setNegativeButton("ביטול", null).show()
        }
        val dlg = b.create()
        dlg.setOnShowListener { dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val s = t.text.toString().trim(); val w = due.text.toString().trim()
            if (s.isEmpty()) { t.error = "צריך לכתוב מה לעשות"; return@setOnClickListener }
            // new words for the date are counted from today, so they are kept as a plain date
            val day = if (w.isEmpty() || w == old?.due) null else Notify.dayOf(w, System.currentTimeMillis()) ?: run { due.error = "לא הבנתי את התאריך. אפשר לבחור מהלוח."; return@setOnClickListener }
            val dueText = if (day == null || old == null) w else java.text.SimpleDateFormat("d/M/yyyy", java.util.Locale.US).format(java.util.Date(day))
            val k = old?.copy(text = s, prio = prio, due = dueText) ?: Fs.Task(Fs.newId(), s, prio, w, "hand", false, Fs.nowTs(), Profile.me(this))
            dlg.dismiss()
            Thread { val ok = Fs.saveTask(this, k); if (ok) SheetSync.bg(this, true)
                ui.post { if (!ok) Toast.makeText(this, "לא נשמר, אין חיבור", Toast.LENGTH_LONG).show(); loadTasks() } }.start()
        } }
        dlg.show()
        Style.paint(f, resources.displayMetrics.density)
    }

    // ---------- departments (screen) ----------

    private fun buildDepts() {
        deptBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        deptBox.addView(text(12f, color = Style.T.muted).apply {
            this.text = "אגפים ומחלקות ואנשי הקשר בהם. מכאן ההעברה תדע למי לשלוח, וג'מיני יודע לאן לסווג."
            setPadding(0, dp(2), 0, dp(8))
        })
        deptList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val deptInner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        deptInner.addView(deptList)
        deptInner.addView(Button(this).apply { this.text = "+ אגף חדש"; isAllCaps = false; setOnClickListener { editDept(null) } })
        deptBox.addView(ScrollView(this).apply { addView(deptInner) }, LinearLayout.LayoutParams(-1, 0, 1f))
        Style.paint(deptBox, resources.displayMetrics.density)
    }

    // ---------- departments ----------

    private var depts: List<Fs.Dept> = emptyList()

    private fun loadDepts() {
        deptList.removeAllViews()
        deptList.addView(text(14f, color = Style.T.muted).apply { this.text = "טוען מחלקות..." })
        Ai.dropDepts()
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
            // another person: the name changes together with the number
            btns.addView(Dialogs.contactButton(this) { n, p -> cn.setText(n); cp.setText(p) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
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
        val about = field("למשל: גיזום עצים, השקיה, גינות משחקים", d?.about ?: "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(label("שם")); addView(name)
            addView(label("במה היא מטפלת? (עוזר לג'מיני לסווג)")); addView(about)
            addView(label("מיקום")); addView(parentSpin)
            addView(label("אנשי קשר"))
            addView(rows)
            addView(Button(this@MainActivity).apply { text = "+ איש קשר נוסף"; setOnClickListener { addRow("", "") } })
            addView(Button(this@MainActivity).apply { text = "+ כמה יחד מאנשי הקשר"; setOnClickListener {
                pickMany = { list -> list.forEach { (n, ps) ->
                    // an empty row is filled before a new one is added
                    val free = fields.firstOrNull { it.first.text.isBlank() && it.second.text.isBlank() }
                    if (free != null) { free.first.setText(n); free.second.setText(ps.firstOrNull() ?: "") } else addRow(n, ps.firstOrNull() ?: "")
                } }
                PickContactsActivity.open(this@MainActivity, "dept", "אנשי הקשר של " + name.text.toString().trim().ifBlank { "המחלקה" } + ". אפשר לסמן כמה שרוצים.", emptyList(), fields.map { it.second.text.toString() })
            } })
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
                    dd, auto.isChecked, d?.order ?: ((depts.maxOfOrNull { it.order } ?: 0) + 1), list, parentPick, about.text.toString().trim())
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

    // ---------- the "לא ברור" list ----------

    /** The button in the header: the list shows at once, whatever was open or searched before. */
    private fun buildUnclear() {
        unclearScreen = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        unclearScreen.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(8))
            addView(Style.back(this@MainActivity) { show("inbox") }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
            addView(text(19f, true).apply { this.text = "הודעות לבדיקה" }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        unclearTabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(8)) }
        unclearScreen.addView(unclearTabs)
        unclearBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(20)) }
        unclearScreen.addView(ScrollView(this).apply { addView(unclearBox) }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun openUnclear() {
        unclearItems = Filter.unclear(this); unclearWait = Filter.waitingCount(this)
        // the button counts what is not clear, so that is what opens; only with nothing there, the rejected ones
        unclearTab = if (unclearItems.isNotEmpty() && unclearItems.all { it.state == "rejected" }) "rejected" else "unclear"
        show("unclear")
    }

    private fun showUnclear(items: List<Filter.Pending>, waitingN: Int) {
        unclearItems = items; unclearWait = waitingN
        val open = items.filter { it.state == "unclear" }; val later = items.filter { it.state == "later" }; val rejected = items.filter { it.state == "rejected" }
        unclearBtn.text = "לא ברור · ${open.size}"
        if (tab != "unclear") return
        val sign = "$unclearTab|$waitingN|${Later.rev.get()}|" + items.joinToString("|") { it.sender + it.state + it.why + it.msgs }
        if (sign == unclearSign && unclearBox.childCount > 0) return
        unclearSign = sign
        unclearTabs.removeAllViews()
        for ((k, l) in listOf("unclear" to "לא ברור  ${open.size + later.size}", "rejected" to "נפסלו  ${rejected.size}")) unclearTabs.addView(TextView(this).apply {
            val on = k == unclearTab
            text = l; textSize = 15f; gravity = Gravity.CENTER; setTextColor(if (on) Style.T.onAccent else Style.T.text); if (on) typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(10), dp(8), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); if (on) setColor(Style.T.accent) else { setColor(Style.T.surface); setStroke(dp(1), Style.T.border) } }
            setOnClickListener { unclearTab = k; showUnclear(unclearItems, unclearWait) }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        unclearBox.removeAllViews()
        fun note(s: String) = unclearBox.addView(text(13f, color = Style.T.muted).apply { this.text = s; setPadding(0, dp(4), 0, dp(8)) })
        fun rows(l: List<Filter.Pending>) { for (p in l) unclearBox.addView(unclearRow(p), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }) }
        if (unclearTab == "rejected") {
            note(if (rejected.isEmpty()) "אין הודעות שנפסלו." else "לא נמצאה בהן בקשה. הן נמחקות אחרי יומיים. ✓ פותח פנייה, ✗ מוחק מהרשימה.")
            rows(rejected)
        } else {
            if (waitingN > 0) note("$waitingN שיחות חדשות בבדיקה עכשיו")
            note(if (open.isEmpty() && later.isEmpty()) "אין הודעות לבדיקה." else "לא ברור אם זו פנייה. ✓ פותח פנייה, ✗ מוחק מהרשימה.")
            rows(open)
            if (later.isNotEmpty()) { unclearBox.addView(text(14f, true).apply { this.text = "מחכות לבדיקה שנייה (${later.size}), כי הבינה המלאכותית לא ענתה"; setPadding(0, dp(8), 0, dp(6)) }); rows(later) }
        }
        Style.paint(unclearBox, resources.displayMetrics.density)
    }

    private fun unclearRow(p: Filter.Pending): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Style.T.soft) }
            if (p.state == "rejected") alpha = 0.75f
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(14f, true).apply { this.text = p.sender })
        col.addView(text(13f).apply { this.text = p.msgs.joinToString(" · ") { it.first }; maxLines = 2 })
        if (p.why.isNotEmpty()) col.addView(text(11f, color = Style.T.warn).apply { this.text = p.why; maxLines = 2 })
        // each voice message can be written out (again)
        for ((s, at, pkg) in p.msgs.takeLast(5)) if (Words.isVoice(s)) { val id = Later.idOf(p.sender, s, pkg.ifBlank { p.pkg }, at)
            val now = Later.state(this, id)
            col.addView(text(13f, true, Style.T.accent).apply { this.text = "↻ תמלל שנית" + (if (now.isEmpty()) "" else "  ·  $now"); setPadding(0, dp(6), 0, dp(6))
                setOnClickListener { this.text = "מתמלל..."; Thread { Later.retryVoice(applicationContext, id, p.sender, s, pkg.ifBlank { p.pkg }, at) }.start() } }) }
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        fun mark(label: String, f: () -> Unit) = row.addView(Button(this).apply {
            this.text = label; setOnClickListener { unclearBox.removeView(row); unclearSign = ""; Thread { try { f() } catch (_: Exception) {}; ui.post { refresh() } }.start() }
        }, LinearLayout.LayoutParams(dp(52), dp(44)))
        mark("✓") { Filter.accept(applicationContext, p.sender) }
        mark("✗") { Filter.dismiss(applicationContext, p.sender) }
        return row
    }

    // ---------- settings ----------

    private fun h(s: String) = text(16f, true).apply { this.text = s; setPadding(0, dp(16), 0, dp(2)) }
    private fun small(s: String) = text(12f, color = Style.T.muted).apply { this.text = s }
    private fun edit(hint: String, v: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
        this.hint = hint; setText(v); inputType = type; textDirection = View.TEXT_DIRECTION_RTL
    }
    private fun btn(l: String, f: () -> Unit) = Button(this).apply { this.text = l; isAllCaps = false; setOnClickListener { f() } }
    private fun saved() = Toast.makeText(this, "נשמר", Toast.LENGTH_SHORT).show()

    private fun spin(items: List<String>, pick: Int, on: (Int) -> Unit) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(pick.coerceIn(0, maxOf(0, items.size - 1)))
        onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) = on(pos)
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
    }

    private lateinit var famBox: LinearLayout

    private fun buildSettings() {
        setBox.removeAllViews()
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(30)) }
        inner.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(6))
            addView(Style.back(this@MainActivity) { show("inbox") }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
            addView(text(19f, true).apply { this.text = "הגדרות" }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(12f, color = Style.T.muted).apply { this.text = "גרסה " + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" }) })
        })

        if (Fs.isUsers(this)) {
            inner.addView(h("החשבון שלי"))
            inner.addView(small("מחובר כ-" + Fs.email(this) + ". הפניות שלך שמורות באזור שלך."))
            inner.addView(btn("יציאה מהחשבון") { Account.leave(this) })
            inner.addView(btn("מחיקת הנתונים שלי") { Account.deleteAll(this) })
            inner.addView(h("הגיליון שלי"))
            inner.addView(small(if (UserSheet.id(this).isEmpty()) "עוד אין גיליון. בלחיצה אחת האפליקציה יוצרת גיליון בדרייב שלך וכותבת אליו את הפניות."
                else UserSheet.lastNote(this).ifBlank { "הגיליון מחובר." }))
            if (UserSheet.id(this).isEmpty()) inner.addView(btn("יצירת הגיליון בדרייב שלי") { UserSheet.connect(this) { Toast.makeText(this, it, Toast.LENGTH_LONG).show(); buildSettings() } })
            else {
                inner.addView(btn("פתיחת הגיליון") { try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(UserSheet.url(this)))) } catch (_: Exception) {} })
                inner.addView(btn("עדכון הגיליון עכשיו") { Thread { UserSheet.sync(this, true); ui.post { buildSettings() } }.start() })
                if (UserSheet.lastNote(this).contains("לאשר שוב")) inner.addView(btn("אישור הגישה לגיליון") { UserSheet.connect(this) { Toast.makeText(this, it, Toast.LENGTH_LONG).show(); buildSettings() } })
            }
        } else {
            inner.addView(h("משתמשים חדשים"))
            inner.addView(small("מי שתוסיף כאן יכול להתקין את האפליקציה ולהיכנס עם הגוגל שלו. הוא מקבל מערכת נפרדת לגמרי משלך, ולא רואה את הפניות שלך."))
            inner.addView(btn("רשימת המוזמנים") { Admin.open(this) })
        }

        inner.addView(h("עליי"))
        val me = edit("איך לקרוא לך (בפנייה, ליד התשובות שלך)", Profile.me(this))
        val org = edit("איפה אתה עובד, במילים קצרות (בשביל הבינה המלאכותית)", Profile.org(this))
        inner.addView(me); inner.addView(org)
        inner.addView(btn("שמירה") { Profile.setMe(this, me.text.toString()); Profile.setOrg(this, org.text.toString()); headName.text = Profile.title(this); saved() })

        inner.addView(h("המנהל"))
        inner.addView(small("הודעות ממנו בוואטסאפ או במייל נכנסות ל\"משימות מנהל\" ולא לפניות. אפשר להחליף מתי שרוצים."))
        val m = Profile.manager(this)
        val mn = edit("השם שלו כמו שהוא שמור בטלפון", m.name)
        val mp = edit("טלפון", m.phone, InputType.TYPE_CLASS_PHONE)
        val mm = edit("מייל", m.mail, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        inner.addView(btn("בחירה מאנשי הקשר") { Boxes.chooseManager(this) })
        inner.addView(mn); inner.addView(mp); inner.addView(mm)
        if (!Profile.mailFits(m.mail)) inner.addView(text(13f, color = Style.T.warn).apply { this.text = Profile.BAD_MAIL + ". עד שתתוקן, מיילים מהמנהל מזוהים רק לפי השם." })
        inner.addView(btn("שמירת המנהל") { if (!Profile.mailFits(mm.text.toString())) Toast.makeText(this, Profile.BAD_MAIL, Toast.LENGTH_LONG).show() else { Profile.setManager(this, Profile.Manager(mn.text.toString(), mp.text.toString(), mm.text.toString())); saved() } })

        inner.addView(h("תיבות מייל"))
        inner.addView(small("מייל אחרון: " + MailLog.last(this).ifBlank { "עוד לא הגיע מייל מאז ההתקנה" }))
        inner.addView(small("אפליקציות ששלחו התראות לאחרונה: " + MailLog.seenApps(this).ifBlank { "עוד אין" }))
        inner.addView(small("התראות אחרונות מאפליקציות המייל: " + MailLog.rawLines(this).ifBlank { "לא הגיעה אף התראה מאאוטלוק או מג'ימייל. כנראה ההתראות של אאוטלוק כבויות, או שאאוטלוק בפרופיל עבודה שחוסם אפליקציות אחרות." }))
        inner.addView(small("ג'ימייל של הגיליון נקרא רק דרך הגיליון, גם מיילים שאתה שולח. תיבות פרטיות שחיברת בסיסמה נקראות ישירות. תיבות אחרות, וגם אאוטלוק שלא חובר, נקראות מההתראות ומהמסך."))
        val boxes = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun drawBoxes() {
            boxes.removeAllViews()
            val list = Profile.boxes(this)
            if (list.isEmpty()) boxes.addView(small("אין עדיין תיבות. בלי תיבה, מיילים לא נקלטים."))
            list.forEachIndexed { i, b ->
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
                val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                c.addView(text(14f).apply { this.text = Boxes.title(b) })
                c.addView(text(12f, color = Style.T.muted).apply { this.text = Boxes.sub(b) })
                val (live, state) = MailBoxes.state(this, b)
                c.addView(text(12f, true, if (live) Style.T.ok else Style.T.warn).apply { this.text = state })
                r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(btn("תווית") { Boxes.relabel(this, i) { drawBoxes() } })
                if (MailBoxes.direct(b) && !live) r.addView(btn("חיבור שוב") { Boxes.again(this, b) { drawBoxes() } })
                r.addView(btn(if (MailBoxes.direct(b)) "ניתוק" else "הסרה") { Boxes.remove(this, b) { drawBoxes() } })
                boxes.addView(r)
            }
            if (list.any { it.type == "gmail" } && SheetSync.on(this) && list.none { SheetSync.bySheet(this, it) } && SheetSync.gmailError(this).isNotBlank())
                boxes.addView(small("הגיליון עוד לא קרא את ג'ימייל, ולכן המיילים נקראים בינתיים מההתראות. הסיבה: " + SheetSync.gmailError(this)))
            Style.paint(boxes, resources.displayMetrics.density)
        }
        redrawBoxes = { drawBoxes() }
        drawBoxes()
        inner.addView(boxes)
        inner.addView(btn("חיבור ג'ימייל מהטלפון") { Boxes.chooseGmail(this) })
        inner.addView(btn("+ תיבה אחרת") { Boxes.add(this) { drawBoxes() } })
        val msId = edit("אאוטלוק פרטי בחיבור ישיר (רשות): מזהה אפליקציה שמקבלים ממיקרוסופט", Ms.client(this), InputType.TYPE_CLASS_TEXT)
        inner.addView(msId)
        inner.addView(btn("שמירת המזהה") { Ms.setClient(this, msId.text.toString())
            Toast.makeText(this, if (Ms.ready(this)) "נשמר. עכשיו אפשר לבחור \"אאוטלוק פרטי\" ב\"תיבה אחרת\"." else "זה לא נראה כמו מזהה של מיקרוסופט", Toast.LENGTH_LONG).show() })

        inner.addView(h("זמן המתנה לוואטסאפ"))
        inner.addView(small("כמה שניות לחכות אחרי ההודעה האחרונה של אדם חדש לפני שבודקים אם זו פנייה, כדי שכל ההודעות שלו ייכנסו יחד. בדיקה שנייה, רק למה שלא נראתה בו בקשה, נעשית אחרי דקה שלמה של שקט. מייל נבדק מיד, בלי המתנה."))
        val qm = edit("שניות", Filter.quietSec(this).toString(), InputType.TYPE_CLASS_NUMBER)
        inner.addView(qm)
        inner.addView(btn("שמירה") { Filter.setQuietSec(this, qm.text.toString().toIntOrNull() ?: 20); saved() })

        inner.addView(h("מה קרה להודעות האחרונות בוואטסאפ"))
        val waLines = WaLog.lines(this)
        val waBox = small(if (waLines.isEmpty()) "עוד לא נרשמה הודעה מאז העדכון." else waLines.take(5).joinToString("\n"))
        inner.addView(waBox)
        if (waLines.size > 5) inner.addView(btn("להציג את כל ${waLines.size} האחרונות") { waBox.text = waLines.joinToString("\n") })

        val readLines = WaLog.lines(this, "read")
        inner.addView(h("צ'אטים ומיילים שנקראו מהמסך"))
        inner.addView(small((if (ScreenReader.on(this)) "" else "קריאת הצ'אט כבויה עכשיו, ולכן התשובות שלך לא נקלטות.\n") + (if (readLines.isEmpty()) "עוד לא נקרא צ'אט או מייל מאז העדכון." else readLines.take(12).joinToString("\n"))))

        inner.addView(h("חיבור לעוזר הדיגיטלי"))
        inner.addView(small("העוזר הדיגיטלי שעונה בוואטסאפ (מאקרו ב-MacroDroid) שולח לכאן את השיחה ואת הסיכום. כשהוא שואל, הפנייה \"מחכה לתושב\", וכשהוא מסיים היא \"חדשה\". הוא לא משנה פנייה שבטיפול ולא סוגר. " +
            "מעתיקים את הקוד ומדביקים אותו ב-MacroDroid במשתנה pn_crm_code.\n" + (BotIn.lastAt(this).let { if (it == 0L) "עוד לא התקבלה הודעה מהעוזר." else "התקבל לאחרונה: " + java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date(it)) })))
        inner.addView(btn("העתקת הקוד") { Wa.copy(this, BotIn.code(this)); Toast.makeText(this, "הקוד הועתק", Toast.LENGTH_SHORT).show() })

        inner.addView(h("בדיקת צ'אט פתוח"))
        inner.addView(small("כשזה פעיל, ופותחים צ'אט של אדם שאין לו פנייה פתוחה, האפליקציה בודקת את ההודעות שהוא כתב ב-24 השעות האחרונות. אם נראית בקשה, היא מחכה ב\"לא ברור\" ולא נפתחת לבד. לא נבדקים: קבוצות, משפחה וחברים, המנהל, והודעות שלך. חשוב לדעת: גם שיחות פרטיות של מי שלא ברשימת המשפחה יישלחו לבינה המלאכותית, אחרי הסתרת פרטים מזהים. לכן הבדיקה הזאת פועלת רק עם מפתח Gemini בתשלום, שבו גוגל לא משתמשת בתוכן לשיפור המוצרים שלה." + (if (Ai.paidKey(this).isBlank()) " כרגע אין מפתח בתשלום, ולכן היא לא פועלת." else "")))
        inner.addView(Switch(this).apply { text = "לבדוק גם צ'אטים פתוחים"; isChecked = Filter.openChat(this@MainActivity); setPadding(0, dp(6), 0, 0)
            setOnCheckedChangeListener { _, on -> Filter.setOpenChat(this@MainActivity, on) } })

        inner.addView(h("סיכום הבוקר"))
        inner.addView(small("התראה אחת ביום: כמה פניות חדשות, תקועות ומחכות לתושב, ומה קבוע להיום. לחיצה פותחת את הפירוט. בלי שימוש במכסה של Gemini. הטלפון יכול לאחר בכמה דקות."))
        val mh = edit("שעה", Morning.hour(this).toString(), InputType.TYPE_CLASS_NUMBER)
        val mo = Switch(this).apply { text = "לשלוח סיכום כל בוקר"; isChecked = Morning.on(this@MainActivity); setPadding(0, dp(6), 0, 0) }
        inner.addView(mo); inner.addView(mh)
        inner.addView(btn("שמירת הסיכום") { Morning.set(this, mo.isChecked, mh.text.toString().toIntOrNull() ?: 9); saved() })
        inner.addView(btn("להציג סיכום עכשיו") { Morning.open(this) })

        inner.addView(h("פנייה שנסגרה"))
        inner.addView(small("אם התושב כותב שוב בתוך מספר הימים הזה על אותו נושא, הפנייה נפתחת מחדש. נושא אחר, או אחרי הזמן הזה, פותח פנייה חדשה עם קישור לקודמת."))
        val rd = edit("ימים", Filter.reopenDays(this).toString(), InputType.TYPE_CLASS_NUMBER)
        inner.addView(rd)
        inner.addView(btn("שמירה") { Filter.setReopenDays(this, rd.text.toString().toIntOrNull() ?: 7); saved() })

        inner.addView(h("שיחות מוקלטות"))
        inner.addView(small(if (CallRecs.isOn(this)) "פעיל. תיקייה: ${CallRecs.folderName(this)}. שיחה שבחרת להקליט מקבלת סיכום מג'מיני ונכנסת לפנייה של אותו אדם."
            else "רק שיחות שאתה בוחר להקליט באפליקציית הטלפון. בוחרים פעם אחת את תיקיית ההקלטות (בסמסונג בדרך כלל Recordings/Call)."))
        inner.addView(btn(if (CallRecs.isOn(this)) "בחירת תיקייה אחרת" else "בחירת תיקיית הקלטות השיחות") { pickCallRecs() })
        if (CallRecs.isOn(this)) inner.addView(btn("ביטול קריאת ההקלטות") { CallRecs.clear(this); buildSettings() })

        inner.addView(h("סגנון"))
        val styles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        for ((k, pal) in Style.ALL) {
            val on = Style.key(this) == k
            styles.addView(TextView(this).apply {
                this.text = pal.name; textSize = 14f; gravity = Gravity.CENTER; maxLines = 1; setPadding(dp(4), 0, dp(4), 0)
                setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setTextColor(if (on) pal.onAccent else pal.text); if (on) typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply { cornerRadius = dp(19).toFloat(); setColor(if (on) pal.accent else pal.surface); setStroke(dp(1), pal.border) }
                setOnClickListener { Style.set(this@MainActivity, k); getSharedPreferences("crmnew", MODE_PRIVATE).edit().putBoolean("openSettings", true).apply(); recreate() }
            }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) })
        }
        inner.addView(styles)

        inner.addView(h("בינה מלאכותית"))
        inner.addView(small("המפתחות נשמרים רק בטלפון. לפני כל שליחה מוסתרים ת\"ז, טלפונים, מיילים וכתובות, והשם שבו התושב שמור בטלפון מוחלף ב\"התושב\". שם אחר שנכתב בתוך ההודעה עצמה עלול להישלח."))
        val gk = edit(if (Ai.geminiKey(this).isBlank()) "מפתח Gemini" else "יש מפתח Gemini שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val ck = edit(if (Ai.claudeKey(this).isBlank()) "מפתח Claude (לא חובה)" else "יש מפתח Claude שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val xk = edit(if (Ai.gptKey(this).isBlank()) "מפתח GPT של OpenAI (לא חובה)" else "יש מפתח GPT שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val xm = edit("דגם GPT (ברירת מחדל: gpt-4o-mini)", if (Ai.gptKey(this).isBlank()) "" else Ai.gptModel(this))
        val pk = edit(if (Ai.paidKey(this).isBlank()) "מפתח Gemini בתשלום (לא חובה)" else "יש מפתח Gemini בתשלום שמור", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        inner.addView(gk); inner.addView(pk)
        inner.addView(small("האפליקציה עובדת עם המפתח החינמי: הדגם החדש בודק ראשון, והדגם השני בודק שוב את מה שלא נראתה בו בקשה. מפתח בתשלום נכנס רק כשבדיקת סינון לא קיבלה תשובה מהחינמי. בלי מפתח חינמי הוא עושה הכול. את המפתח בתשלום צריך ליצור בפרויקט נפרד בגוגל, אחרת כשנגמרת היתרה גם החינמי נעצר."))
        if (Ai.paidKey(this).isNotBlank()) {
            inner.addView(small("כמה פעמים ביום מותר לשאול את הדגם החזק במפתח בתשלום:"))
            val cap = edit("100", Ai.strongCap(this).toString(), InputType.TYPE_CLASS_NUMBER)
            inner.addView(cap)
            inner.addView(btn("שמירת המגבלה") { Ai.setStrongCap(this, cap.text.toString().toIntOrNull() ?: 100); saved() })
            inner.addView(btn("הסרת המפתח בתשלום") { Ai.setPaidKey(this, ""); saved(); buildSettings() })
        }
        inner.addView(ck); inner.addView(xk); inner.addView(xm)
        val keyStatus = text(13f).apply { text = Ai.keyLine(this@MainActivity); setPadding(0, dp(4), 0, dp(4)) }
        inner.addView(btn("שמירה ובדיקה") {
            if (gk.text.isNotBlank()) Ai.setGeminiKey(this, gk.text.toString())
            if (pk.text.isNotBlank()) Ai.setPaidKey(this, pk.text.toString())
            if (ck.text.isNotBlank()) Ai.setClaudeKey(this, ck.text.toString())
            if (xk.text.isNotBlank()) Ai.setGptKey(this, xk.text.toString())
            Ai.setGptModel(this, xm.text.toString())
            gk.setText(""); pk.setText(""); ck.setText(""); xk.setText("")
            keyStatus.text = "בודק..."
            Thread { val r = Ai.test(this); ui.post { keyStatus.text = r } }.start()
        })
        inner.addView(keyStatus)
        inner.addView(text(14f, true).apply { this.text = "בקשות ל-Gemini מאז האיפוס האחרון"; setPadding(0, dp(8), 0, 0) })
        inner.addView(small("המכסה החינמית מתאפסת כל יום בסביבות 10:00. כשהמכסה של מנוע אחד נגמרת עובדים עם השני, וכשגם היא נגמרת ההודעות מחכות לאיפוס.\n" + Ai.usage(this)))
        if (Ai.lastFail(this).isNotBlank()) inner.addView(small("הפעם האחרונה שלא התקבלה תשובה: " + Ai.lastFail(this)))
        val modes = listOf("gemini" to "רק Gemini", "claude" to "רק Claude", "gpt" to "רק GPT", "split" to "חלוקה לפי עבודה")
        val jobsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun drawJobs() {
            jobsBox.removeAllViews()
            if (Ai.mode(this) != "split") return
            for ((job, label) in Ai.JOBS) {
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                r.addView(text(13f).apply { this.text = label }, LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(spin(Ai.PROVIDERS.map { it.second }, Ai.PROVIDERS.indexOfFirst { it.first == Ai.jobProvider(this, job) }.coerceAtLeast(0)) { Ai.setJobProvider(this, job, Ai.PROVIDERS[it].first) })
                jobsBox.addView(r)
            }
            jobsBox.addView(small("אם אחד עמוס, אחר שיש לו מפתח נכנס במקומו."))
        }
        inner.addView(spin(modes.map { it.second }, modes.indexOfFirst { it.first == Ai.mode(this) }.coerceAtLeast(0)) { Ai.setMode(this, modes[it].first); drawJobs() })
        inner.addView(jobsBox)
        drawJobs()
        inner.addView(text(13f).apply { this.text = "מי מתמלל הודעות קוליות (Claude לא מקבל הקלטות)"; setPadding(0, dp(8), 0, 0) })
        inner.addView(spin(listOf("Gemini", "GPT"), if (Ai.transcriber(this) == "gpt") 1 else 0) { Ai.setTranscriber(this, if (it == 1) "gpt" else "gemini") })

        inner.addView(h("הנחיות לג'מיני"))
        inner.addView(small("כללים במילים שלך, שילוו כל בקשה לג'מיני. למשל: \"עצים על כבלי חשמל שייכים לחשמל ולא לגינון\". לא לכתוב כאן שמות וטלפונים של תושבים."))
        val rules = edit("מה חשוב שג'מיני יידע", Ai.rules(this), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply { minLines = 3; gravity = Gravity.TOP or Gravity.START }
        inner.addView(rules)
        inner.addView(btn("שמירת ההנחיות") { Ai.setRules(this, rules.text.toString()); saved() })
        inner.addView(small(Ai.learned(this).let { if (it == 0) "כשתתקן מחלקה, או תסמן ✓ / ✗ ברשימת \"לא ברור\", ג'מיני ילמד מזה." else "ג'מיני לומד עכשיו מ-$it תיקונים שלך (בלי שמות וטלפונים)." }))

        inner.addView(h("תמלול הודעות קוליות"))
        inner.addView(small(if (VoiceNotes.isOn(this)) "פעיל. תיקייה: ${VoiceNotes.folderNames(this)}. הודעה קולית מתושב נכתבת במילים ועוברת את הסינון."
            else "בוחרים פעם אחת את תיקיית ההודעות הקוליות של וואטסאפ. האפליקציה קוראת רק אותה, לא את שאר הטלפון."))
        inner.addView(btn(if (VoiceNotes.isOn(this)) "הוספת תיקייה נוספת" else "בחירת התיקייה של וואטסאפ עסקי") { pickVoice(true) })
        inner.addView(btn("בחירת התיקייה של וואטסאפ רגיל") { pickVoice(false) })
        if (VoiceNotes.isOn(this)) inner.addView(btn("ביטול התמלול") { VoiceNotes.clear(this); buildSettings() })

        inner.addView(h("חלון לגיליון גוגל"))
        inner.addView(small("הפניות והמשימות נכתבות לגיליון בדרייב שלך כל כמה דקות. מי שיש לו גישה לגיליון, גם סוכן בינה מלאכותית, יכול לקרוא אותן ולבקש שינוי סטטוס, הערה או מחלקה בלשונית \"בקשות שינוי\". מהגיליון אי אפשר לשלוח הודעה לאף אחד."))
        val su = edit("כתובת ה-Web app של הגיליון", SheetSync.url(this), InputType.TYPE_TEXT_VARIATION_URI)
        // a saved code is not shown again
        val sc = edit(if (SheetSync.code(this).isBlank()) "קוד החיבור מלשונית \"חיבור\"" else "קוד החיבור שמור. להחלפה מקלידים חדש", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        inner.addView(su); inner.addView(sc)
        val sheetStatus = text(13f).apply { this.text = SheetSync.status(this@MainActivity) }
        inner.addView(btn("שמירה וסנכרון") {
            SheetSync.set(this, su.text.toString(), sc.text.toString().ifBlank { SheetSync.code(this) })
            if (sc.text.isNotBlank()) { sc.setText(""); sc.hint = "קוד החיבור שמור. להחלפה מקלידים חדש" }
            sheetStatus.text = "מסנכרן..."
            Thread { val ok = SheetSync.sync(this, whole = true); ui.post { sheetStatus.text = (if (ok) SheetSync.lastNote + "\n" else "") + SheetSync.status(this) } }.start()
        })
        inner.addView(sheetStatus)

        inner.addView(h("משפחה וחברים"))
        inner.addView(small("מהם לא נפתחות פניות, ושיחות שלא נענו מהם לא נרשמות."))
        famBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(famBox)
        drawFamily()
        val famRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        famRow.addView(btn("+ מאנשי הקשר") {
            PickContactsActivity.open(this, "family", "משפחה וחברים. אפשר לסמן כמה שרוצים.", Filter.family(this), Filter.familyPhones(this))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6) })
        famRow.addView(btn("+ בהקלדה") {
            val e = edit("השם בדיוק כמו בוואטסאפ", "")
            AlertDialog.Builder(this, Style.dialogTheme()).setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(e, LinearLayout.LayoutParams(-1, -2)) })
                .setPositiveButton("הוספה") { _, _ -> Filter.setFamily(this, Filter.family(this) + e.text.toString()); drawFamily() }
                .setNegativeButton("ביטול", null).show()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        inner.addView(famRow)

        inner.addView(h("מעבר לטלפון חדש"))
        if (!Fs.isUsers(this)) {
            inner.addView(small("הפניות שמורות ב-Firebase, אבל היום רק הטלפון הזה נכנס אליהן. חיבור חשבון גוגל נותן דרך להיכנס לאותה מערכת גם מטלפון חדש. שום דבר לא נמחק ולא עובר מקום, והטלפון הזה ממשיך לעבוד כרגיל."))
            val linkStatus = text(13f).apply { setPadding(0, dp(4), 0, dp(4)); text = when {
                Fs.linkWorks(this@MainActivity) -> "✓ מחובר: ${Fs.linkedMail(this@MainActivity)}. בטלפון חדש בוחרים \"כבר יש לי מערכת\"."
                Fs.linkedMail(this@MainActivity).isNotEmpty() -> "החשבון ${Fs.linkedMail(this@MainActivity)} חובר, אבל עוד לא נבדק שהוא נכנס. כדאי ללחוץ שוב."
                else -> "עוד לא חובר חשבון" } }
            inner.addView(btn(if (Fs.linkWorks(this)) "בדיקה או חיבור מחדש" else "חיבור חשבון גוגל") {
                linkStatus.text = "פותח את החשבונות שבטלפון..."
                GSignIn.get(this) { id, err ->
                    if (id == null) { linkStatus.text = err.ifEmpty { "לא נבחר חשבון" }; return@get }
                    linkStatus.text = "מחבר..."
                    Thread { val e = Fs.linkGoogle(applicationContext, id); ui.post { linkStatus.text = if (e.isEmpty()) "✓ מחובר: ${Fs.linkedMail(this)}. נבדק שהחשבון נכנס לפניות." else e } }.start()
                }
            })
            inner.addView(linkStatus)
        } else inner.addView(small("בטלפון החדש מתקינים את האפליקציה ונכנסים עם אותו חשבון גוגל (${Fs.email(this)}). הפניות, המחלקות והגיליון חוזרים לבד. ההגדרות האחרות עוברות בקובץ הגדרות."))
        inner.addView(small("קובץ ההגדרות כולל את הפרופיל, המנהל, התיבות, המשפחה והחברים, החיבור לגיליון ומה שג'מיני למד. הוא לא כולל מפתחות של בינה מלאכותית ואת קוד החיבור לגיליון, ואותם מקלידים שוב. יש בו פרטים אישיים, לכן לשמור אותו רק אצלך."))
        inner.addView(btn("שמירת קובץ הגדרות") {
            try { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE, Backup.NAME), Backup.SAVE) }
            catch (_: Exception) { Toast.makeText(this, "בחירת המקום לא נפתחה", Toast.LENGTH_SHORT).show() }
        })
        inner.addView(btn("שחזור מקובץ הגדרות") {
            try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), Backup.OPEN) }
            catch (_: Exception) { Toast.makeText(this, "בחירת הקובץ לא נפתחה", Toast.LENGTH_SHORT).show() }
        })

        inner.addView(h("הרשאות"))
        inner.addView(btn("גישה לאנשי הקשר (לפתיחת הצ'אט הנכון)") { requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 21) })
        if (Build.VERSION.SDK_INT >= 33) inner.addView(btn("התראות של האפליקציה (משימות דחופות ותזכורות)") { requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 22) })
        inner.addView(btn("גישה להתראות (קליטה)") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
        inner.addView(btn("קריאת צ'אט (נגישות)") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })

        inner.addView(h("עוד"))
        inner.addView(btn("ייצוא כל הפניות לאקסל") { Export.tickets(this, all.sortedBy { it.status }, "הכול") })
        inner.addView(btn("אשף הפתיחה") { startActivity(Intent(this, WizardActivity::class.java)) })
        inner.addView(small("מזהה הטלפון: ${Fs.uid(this)}").apply { setTextIsSelectable(true); setPadding(0, dp(10), 0, 0) })

        setBox.addView(ScrollView(this).apply { addView(inner) }, LinearLayout.LayoutParams(-1, -1))
        Style.paint(inner, resources.displayMetrics.density)
    }

    private fun drawFamily() {
        famBox.removeAllViews()
        val f = Filter.family(this).sorted()
        if (f.isEmpty()) famBox.addView(small("הרשימה ריקה"))
        for (n in f) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(text(14f).apply { this.text = n }, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(btn("הסרה") { Thread { Filter.removeFamily(this, n); ui.post { drawFamily() } }.start() })
            famBox.addView(r)
        }
        Style.paint(famBox, resources.displayMetrics.density)
    }

    private var redrawBoxes: () -> Unit = {}

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 37) { Boxes.afterPermission(this); if (tab == "settings") buildSettings() }
        if (requestCode == 41 && tab == "meetings") loadMeetings()
        if (requestCode == 42) { val mt = pendingRecord; pendingRecord = null
            if (mt != null && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) startRecord(mt) }
    }

    private fun pickCallRecs() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, CallRecs.initialUri())
        try { startActivityForResult(i, 13) } catch (e: Exception) { Toast.makeText(this, "בחירת התיקייה לא נפתחה", Toast.LENGTH_SHORT).show() }
    }

    private fun pickVoice(business: Boolean) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, VoiceNotes.initialUri(business))
        try { startActivityForResult(i, 12) } catch (e: Exception) { Toast.makeText(this, "בחירת התיקייה לא נפתחה", Toast.LENGTH_SHORT).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == UserSheet.REQ) { UserSheet.onResult(this, data) { Toast.makeText(this, it, Toast.LENGTH_LONG).show(); if (tab == "settings") buildSettings() }; return }
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            Backup.SAVE -> { val to = data?.data ?: return
                Thread { val ok = Backup.write(applicationContext, to); ui.post { Toast.makeText(this, if (ok) "קובץ ההגדרות נשמר" else "הקובץ לא נשמר", Toast.LENGTH_LONG).show() } }.start() }
            Backup.OPEN -> { val from = data?.data ?: return
                AlertDialog.Builder(this, Style.dialogTheme()).setMessage("ההגדרות שבקובץ יחליפו את ההגדרות שבטלפון הזה. הפניות לא משתנות. להמשיך?")
                    .setPositiveButton("שחזור") { _, _ -> Thread { val ok = Backup.read(applicationContext, from)
                        ui.post { Toast.makeText(this, if (ok) "ההגדרות שוחזרו" else "זה לא קובץ הגדרות של האפליקציה", Toast.LENGTH_LONG).show(); if (ok) recreate() } }.start() }
                    .setNegativeButton("ביטול", null).show() }
            Boxes.PICK_GMAIL -> Boxes.picked(this, data) { redrawBoxes() }
            Boxes.PICK_MANAGER -> { if (Boxes.pickedManager(this, data?.data) != null) { Toast.makeText(this, "המנהל נבחר ונשמר", Toast.LENGTH_SHORT).show(); if (tab == "settings") buildSettings() } }
            Dialogs.PICK_PHONE -> Dialogs.pickedPhone(this, data?.data)
            PickContactsActivity.REQ_DEPT -> { pickMany?.invoke(PickContactsActivity.picked(data)); pickMany = null }
            PickContactsActivity.REQ_FAMILY -> {
                val people = PickContactsActivity.picked(data)
                if (people.isEmpty()) return
                Filter.setFamily(this, Filter.family(this) + people.map { it.first })
                Filter.addFamilyPhones(this, people.flatMap { it.second })
                if (tab == "settings") drawFamily()
                Toast.makeText(this, if (people.size == 1) "נוסף אחד לרשימה" else "נוספו ${people.size} לרשימה", Toast.LENGTH_SHORT).show()
                refresh()
            }
            11 -> data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { heard(it) }
            13 -> {
                val uri = data?.data ?: return
                try { CallRecs.set(this, uri); Toast.makeText(this, "מעכשיו שיחות שתקליט ייכנסו לפניות עם סיכום", Toast.LENGTH_LONG).show() }
                catch (e: Exception) { Toast.makeText(this, "לא הצלחתי לשמור את התיקייה", Toast.LENGTH_LONG).show() }
                if (tab == "settings") buildSettings()
            }
            12 -> {
                val uri = data?.data ?: return
                Toast.makeText(this, if (VoiceNotes.add(this, uri)) "תמלול הודעות קוליות פעיל" else "זו לא תיקיית ההודעות הקוליות של וואטסאפ", Toast.LENGTH_LONG).show()
                if (tab == "settings") buildSettings()
            }
        }
    }
}
