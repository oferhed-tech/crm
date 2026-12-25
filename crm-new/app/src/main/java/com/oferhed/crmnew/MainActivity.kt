package com.oferhed.crmnew

import android.app.Activity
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
    private lateinit var status: TextView
    private lateinit var idLine: TextView
    private lateinit var list: LinearLayout
    private var running = false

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
        root.addView(text(24f, true).apply { this.text = "CRM חדש · בדיקת קליטה" })
        access = text(15f).apply { setPadding(0, dp(12), 0, dp(4)) }
        root.addView(access)
        openAccess = Button(this).apply {
            this.text = "לתת הרשאת התראות"
            isAllCaps = false
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        root.addView(openAccess)
        status = text(14f, color = 0xFF555555.toInt()).apply { setPadding(0, dp(6), 0, 0) }
        root.addView(status)
        idLine = text(12f, color = 0xFF888888.toInt()).apply { setTextIsSelectable(true); setPadding(0, dp(4), 0, dp(12)) }
        root.addView(idLine)
        root.addView(text(18f, true).apply { this.text = "פניות שהגיעו" })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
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
            card.addView(text(16f, true).apply { this.text = k.name })
            card.addView(text(14f).apply { this.text = k.lastText; maxLines = 3 })
            card.addView(text(12f, color = 0xFF888888.toInt()).apply {
                this.text = "${k.source} · ${k.count} הודעות · ${local(k.updated)}"
            })
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    private fun local(iso: String): String = try {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        val d = f.parse(iso.take(19))!!
        java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(d)
    } catch (e: Exception) { "" }
}
