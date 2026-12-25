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
    private var pickTarget: Pair<EditText, EditText>? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(size: Float, bold: Boolean = false, color: Int = 0xFF111111.toInt()) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        textDirection = View.TEXT_DIRECTION_RTL
        gravity = Gravity.START
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(28), dp(18), dp(18))
            setBackgroundColor(Color.WHITE)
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
        tabs.addView(tabInbox, LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) })
        tabs.addView(tabDepts, LinearLayout.LayoutParams(0, dp(38), 1f))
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
        status = text(14f, color = 0xFF555555.toInt()).apply { setPadding(0, dp(6), 0, 0) }
        inboxBox.addView(status)
        idLine = text(12f, color = 0xFF888888.toInt()).apply { setTextIsSelectable(true); setPadding(0, dp(4), 0, dp(12)) }
        inboxBox.addView(idLine)
        inboxBox.addView(text(18f, true).apply { this.text = "פניות שהגיעו" })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inboxBox.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(inboxBox, LinearLayout.LayoutParams(-1, 0, 1f))

        deptBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        deptBox.addView(text(13f, color = 0xFF566074.toInt()).apply {
            this.text = "אנשי קשר במחלקות. מכאן ההעברה תדע למי לשלוח."
            setPadding(0, dp(4), 0, dp(8))
        })
        deptList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val deptInner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        deptInner.addView(deptList)
        deptInner.addView(Button(this).apply {
            this.text = "+ מחלקה ואיש קשר"
            isAllCaps = false
            setOnClickListener { editDept(null) }
        })
        deptInner.addView(text(12f, color = 0xFF14532D.toInt()).apply {
            this.text = "תזכורת אוטומטית לעובד תצא רק במחלקה שהפעלת בה \"אוטומטי\". לתושבים שום הודעה לא יוצאת בלי הלחיצה שלך."
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFFEEFAF4.toInt()) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        deptBox.addView(ScrollView(this).apply { addView(deptInner) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(deptBox, LinearLayout.LayoutParams(-1, 0, 1f))
        styleTabs()
        setContentView(root)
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
        access.setTextColor(if (on) 0xFF1B7F3B.toInt() else 0xFFB3261E.toInt())
        openAccess.visibility = if (on) View.GONE else View.VISIBLE
        val rd = ScreenReader.on(this)
        readLine.text = if (rd) "✓ קריאת צ'אט פועלת" + (if (ScreenReader.lastNote.isNotEmpty()) " · ${ScreenReader.lastNote}" else "")
                        else "✗ קריאת צ'אט כבויה"
        readLine.setTextColor(if (rd) 0xFF1B7F3B.toInt() else 0xFF8A5A00.toInt())
        openRead.visibility = if (rd) View.GONE else View.VISIBLE
        if (onDepts) { ui.postDelayed({ tick() }, 5000); return }
        Thread {
            Fs.flush(this)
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
            list.addView(text(14f, color = 0xFF888888.toInt()).apply { this.text = "עוד אין חיבור לרשימה." })
            return
        }
        if (t.isEmpty()) {
            list.addView(text(14f, color = 0xFF888888.toInt()).apply { this.text = "עוד לא הגיעו פניות. שלח הודעת וואטסאפ לבדיקה." })
            return
        }
        for (k in t) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat(); setStroke(dp(1), 0xFFDDDDDD.toInt()); setColor(Color.WHITE)
                }
            }
            card.setOnClickListener { startActivity(Intent(this, TicketActivity::class.java).putExtra("name", k.name)) }
            card.addView(text(16f, true).apply { this.text = k.name })
            card.addView(text(14f).apply { this.text = k.lastText; maxLines = 3 })
            card.addView(text(12f, color = 0xFF888888.toInt()).apply {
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
        for ((t, on) in listOf(tabInbox to !onDepts, tabDepts to onDepts)) {
            t.setTextColor(if (on) Color.WHITE else 0xFF111111.toInt())
            t.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            t.background = GradientDrawable().apply {
                cornerRadius = dp(19).toFloat()
                if (on) setColor(0xFF111111.toInt()) else { setColor(Color.WHITE); setStroke(dp(1), 0xFFDDDDDD.toInt()) }
            }
        }
    }

    private fun showTab(depts: Boolean) {
        onDepts = depts
        inboxBox.visibility = if (depts) View.GONE else View.VISIBLE
        deptBox.visibility = if (depts) View.VISIBLE else View.GONE
        styleTabs()
        if (depts) loadDepts()
    }

    // ---------- departments ----------

    private var depts: List<Fs.Dept> = emptyList()

    private fun loadDepts() {
        deptList.removeAllViews()
        deptList.addView(text(14f, color = 0xFF888888.toInt()).apply { this.text = "טוען מחלקות..." })
        Thread {
            val d = Fs.depts(this)
            ui.post { showDepts(d) }
        }.start()
    }

    private fun showDepts(d: List<Fs.Dept>?) {
        deptList.removeAllViews()
        if (d == null) {
            deptList.addView(text(14f, color = 0xFFB3261E.toInt()).apply { this.text = "אין חיבור כרגע. נסה שוב בעוד רגע." })
            return
        }
        depts = d
        for (k in d) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat(); setStroke(dp(1), 0xFFDDDDDD.toInt()); setColor(Color.WHITE)
                }
                setOnClickListener { editDept(k) }
            }
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(text(16f, true).apply { this.text = k.name }, LinearLayout.LayoutParams(0, -2, 1f))
            top.addView(TextView(this).apply {
                text = if (k.auto) "אוטומטי" else "ידני"
                textSize = 11f
                setPadding(dp(8), dp(3), dp(8), dp(3))
                setTextColor(if (k.auto) 0xFF14532D.toInt() else 0xFF566074.toInt())
                background = GradientDrawable().apply {
                    cornerRadius = dp(999).toFloat(); setColor(if (k.auto) 0xFFEEFAF4.toInt() else 0xFFF1F3F7.toInt())
                }
            })
            card.addView(top)
            val who = listOf(k.contact, k.phone).filter { it.isNotBlank() }.joinToString(" · ")
            card.addView(text(13f, color = if (who.isEmpty()) 0xFFB45309.toInt() else 0xFF3B4456.toInt()).apply {
                this.text = if (who.isEmpty()) "חסר איש קשר: לחץ להוספה" else who
            })
            card.addView(text(12f, color = 0xFF566074.toInt()).apply { this.text = "מעקב אחרי ${k.days} ימים" })
            deptList.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    private fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
        this.hint = hint
        setText(value)
        inputType = type
        textDirection = View.TEXT_DIRECTION_RTL
    }

    private fun label(t: String) = text(12f, color = 0xFF566074.toInt()).apply { this.text = t; setPadding(0, dp(8), 0, 0) }

    /** Add (d == null) or edit a department: name, contact, phone, follow-up days, automatic reminder. */
    private fun editDept(d: Fs.Dept?) {
        val name = field("למשל: חינוך", d?.name ?: "")
        val contact = field("שם איש הקשר", d?.contact ?: "")
        val phone = field("05X-XXXXXXX", d?.phone ?: "", InputType.TYPE_CLASS_PHONE)
        val days = field("3", (d?.days ?: 3).toString(), InputType.TYPE_CLASS_NUMBER)
        val auto = Switch(this).apply {
            text = "תזכורת אוטומטית לאיש הקשר אחרי מספר הימים"
            isChecked = d?.auto ?: false
            setPadding(0, dp(10), 0, 0)
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(label("מחלקה")); addView(name)
            addView(label("איש קשר")); addView(contact)
            addView(label("טלפון")); addView(phone)
            addView(Button(this@MainActivity).apply {
                text = "בחירה מאנשי הקשר בטלפון"
                isAllCaps = false
                setOnClickListener {
                    pickTarget = contact to phone
                    try {
                        startActivityForResult(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI), 7)
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "לא נפתחו אנשי הקשר", Toast.LENGTH_SHORT).show()
                    }
                }
            })
            addView(label("כמה ימים לחכות לתשובה לפני תזכורת")); addView(days)
            addView(auto)
        }
        val b = AlertDialog.Builder(this)
            .setTitle(if (d == null) "מחלקה חדשה" else d.name)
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
                val nd = Fs.Dept(d?.id ?: Fs.newId(), n, contact.text.toString().trim(), phone.text.toString().trim(),
                    dd, auto.isChecked, d?.order ?: ((depts.maxOfOrNull { it.order } ?: 0) + 1))
                Thread {
                    val ok = Fs.saveDept(this, nd)
                    ui.post {
                        if (ok) { dlg.dismiss(); loadDepts() }
                        else Toast.makeText(this, "השמירה לא הצליחה, נסה שוב", Toast.LENGTH_SHORT).show()
                    }
                }.start()
            }
            if (d != null) dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                AlertDialog.Builder(this)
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

    private fun local(iso: String): String = try {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        val d = f.parse(iso.take(19))!!
        java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(d)
    } catch (e: Exception) { "" }
}
