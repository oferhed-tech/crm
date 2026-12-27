package com.oferhed.crmnew

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/**
 * Several contacts in one go: search, tick as many as needed, one button adds them all.
 * "family": a row per person (all the numbers together). "dept": a row per phone number.
 * Whoever is already in the list shows as ticked and stays there. Contacts are only read.
 */
class PickContactsActivity : Activity() {
    companion object {
        const val REQ_FAMILY = 51
        const val REQ_DEPT = 52
        /** Lines of "name<TAB>phone<TAB>phone...". */
        const val PICKED = "picked"
        fun open(a: Activity, mode: String, sub: String, names: Collection<String>, phones: Collection<String>) =
            a.startActivityForResult(Intent(a, PickContactsActivity::class.java).putExtra("mode", mode).putExtra("sub", sub)
                .putStringArrayListExtra("names", ArrayList(names)).putStringArrayListExtra("phones", ArrayList(phones)),
                if (mode == "family") REQ_FAMILY else REQ_DEPT)

        fun picked(i: Intent?): List<Pair<String, List<String>>> = (i?.getStringArrayListExtra(PICKED) ?: arrayListOf<String>())
            .map { it.split('\t') }.map { it[0] to it.drop(1).filter { p -> p.isNotBlank() } }
    }

    private class Row(val name: String, val phones: List<String>, val already: Boolean, var on: Boolean) {
        val find = name.lowercase()
        val digits = phones.map { it.filter { c -> c.isDigit() } }
    }

    private val ui = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private var rows: List<Row> = emptyList()
    private var shown: List<Row> = emptyList()
    private var query = ""
    private lateinit var chips: LinearLayout
    private lateinit var status: TextView
    private lateinit var add: TextView
    private val family get() = intent.getStringExtra("mode") == "family"

    private fun text(size: Float, bold: Boolean = false, color: Int = Style.T.text) = TextView(this).apply {
        textSize = size; setTextColor(color); if (bold) typeface = Style.title(); textDirection = View.TEXT_DIRECTION_RTL
    }
    private fun shape(r: Int, fill: Int, line: Int? = null) = GradientDrawable().apply { cornerRadius = dp(r).toFloat(); setColor(fill); if (line != null) setStroke(dp(1), line) }

    override fun onCreate(savedInstanceState: Bundle?) {
        Style.apply(this, false)
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(24), dp(14), dp(10)); setBackgroundColor(Style.T.bg); layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Style.back(this) { finish() }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(8) })
        top.addView(text(21f, true).apply { text = "בחירה מאנשי הקשר" }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(top)
        root.addView(text(13.5f, color = Style.T.sub).apply { text = intent.getStringExtra("sub") ?: ""; setPadding(0, dp(8), 0, dp(8)) })
        root.addView(EditText(this).apply {
            hint = "חיפוש לפי שם או מספר"; textSize = 15f; setSingleLine(); textDirection = View.TEXT_DIRECTION_RTL
            setTextColor(Style.T.text); setHintTextColor(Style.T.muted); setPadding(dp(12), dp(10), dp(12), dp(10)); background = shape(12, Style.T.soft)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim()?.lowercase() ?: ""; filter() }
            })
        })
        chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; layoutDirection = View.LAYOUT_DIRECTION_RTL; addView(chips); setPadding(0, dp(8), 0, dp(4)) })
        status = text(13f, color = Style.T.muted).apply { text = "טוען..."; setPadding(0, dp(6), 0, dp(6)) }
        root.addView(status)
        root.addView(ListView(this).apply { divider = null; adapter = this@PickContactsActivity.adapter; isVerticalScrollBarEnabled = true
            setOnItemClickListener { _, _, i, _ -> shown.getOrNull(i)?.let { r -> if (!r.already) { r.on = !r.on; draw() } } } }, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(4)) }
        fun big(label: String, primary: Boolean, f: () -> Unit) = TextView(this).apply {
            text = label; textSize = 15.5f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setPadding(0, dp(13), 0, dp(13))
            setTextColor(if (primary) Style.T.onAccent else Style.T.text); background = shape(14, if (primary) Style.T.accent else Style.T.soft); setOnClickListener { f() }
        }
        add = big("הוספה", true) { finishWith() }
        bar.addView(add, LinearLayout.LayoutParams(0, -2, 1.3f).apply { marginEnd = dp(8) })
        bar.addView(big("ביטול", false) { finish() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        setContentView(root)
        draw()
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) load()
        else requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) load()
        else status.text = "בלי הרשאה לאנשי הקשר אי אפשר להציג את הרשימה. נותנים אותה בהגדרות הטלפון, באפליקציה \"המוקד שלי\", בהרשאות."
    }

    private fun load() {
        val names = (intent.getStringArrayListExtra("names") ?: arrayListOf<String>()).map { Filter.familyKey(it) }.filter { it.isNotEmpty() }.toSet()
        fun nine(s: String) = s.filter { it.isDigit() }.takeLast(9)
        val phones = (intent.getStringArrayListExtra("phones") ?: arrayListOf<String>()).map { nine(it) }.filter { it.length == 9 }.toSet()
        val fam = family
        Thread {
            val people = LinkedHashMap<String, Pair<String, ArrayList<String>>>()
            try {
                if (fam) contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME), null, null, null)?.use { c ->
                    while (c.moveToNext()) { val n = c.getString(1) ?: continue; people[c.getString(0)] = n to ArrayList() }
                }
                val num = ContactsContract.CommonDataKinds.Phone.NUMBER
                contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, num), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val p = c.getString(2) ?: continue
                        val l = people.getOrPut(c.getString(0) ?: continue) { (c.getString(1) ?: p) to ArrayList() }.second
                        // the same number is often saved twice (WhatsApp, Google)
                        if (l.none { nine(it) == nine(p) }) l.add(p)
                    }
                }
            } catch (_: Exception) {}
            val out = ArrayList<Row>()
            for ((n, ps) in people.values) {
                if (fam) { val a = Filter.familyKey(n) in names || ps.any { nine(it) in phones }; out.add(Row(n, ps, a, a)) }
                else ps.forEach { val a = nine(it) in phones; out.add(Row(n, listOf(it), a, a)) }
            }
            val sorted = out.filter { it.name.isNotBlank() }.sortedWith(compareBy(java.text.Collator.getInstance(java.util.Locale("he"))) { it.name })
            ui.post { rows = sorted; filter() }
        }.start()
    }

    private fun filter() {
        val d = query.filter { it.isDigit() }
        shown = if (query.isEmpty()) rows else rows.filter { it.find.contains(query) || (d.length >= 3 && it.digits.any { p -> p.contains(d) }) }
        draw()
    }

    private fun draw() {
        val on = rows.filter { it.on && !it.already }
        add.text = when (on.size) { 0 -> "הוספה"; 1 -> "הוספת אחד שנבחר"; else -> "הוספת ${on.size} שנבחרו" }
        add.alpha = if (on.isEmpty()) 0.5f else 1f
        chips.removeAllViews()
        on.forEach { r -> chips.addView(text(13f).apply { text = r.name + " ✕"; setPadding(dp(10), dp(5), dp(10), dp(5)); background = shape(999, Style.T.soft); setOnClickListener { r.on = false; draw() } },
            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) }) }
        if (rows.isNotEmpty()) status.text = if (shown.isEmpty()) "לא נמצא איש קשר כזה" else ""
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    private fun finishWith() {
        val on = rows.filter { it.on && !it.already }
        if (on.isEmpty()) return
        setResult(RESULT_OK, Intent().putStringArrayListExtra(PICKED, ArrayList(on.map { r -> (listOf(r.name) + r.phones).joinToString("\t") { it.replace('\t', ' ') } })))
        finish()
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val r = shown[i]
            val wrap = old as? LinearLayout ?: LinearLayout(this@PickContactsActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(8)); layoutDirection = View.LAYOUT_DIRECTION_RTL
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10))
                    addView(TextView(context).apply { textSize = 15f; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) })
                    addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(text(15.5f, true)); addView(text(12.5f, color = Style.T.muted)) }, LinearLayout.LayoutParams(0, -2, 1f))
                })
            }
            val row = wrap.getChildAt(0) as LinearLayout
            row.background = shape(14, if (r.on) Style.T.soft else Style.T.surface, if (r.on) Style.T.accent else Style.T.border)
            row.alpha = if (r.already) 0.6f else 1f
            (row.getChildAt(0) as TextView).apply {
                text = if (r.on) "✓" else ""; setTextColor(Style.T.onAccent)
                background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); if (r.on) setColor(Style.T.accent) else { setColor(0); setStroke(dp(2), Style.T.muted) } }
            }
            val col = row.getChildAt(1) as LinearLayout
            (col.getChildAt(0) as TextView).text = r.name
            (col.getChildAt(1) as TextView).text = listOf(r.phones.joinToString(" · "), if (r.already) "כבר ברשימה" else "").filter { it.isNotEmpty() }.joinToString(" · ")
            return wrap
        }
    }
}
