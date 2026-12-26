package com.oferhed.crmnew

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One ticket: the whole conversation, oldest first. Ofer's messages on one side, the resident's on the other. */
class TicketActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        Style.apply(this, false)
        super.onCreate(savedInstanceState)
        val person = intent.getStringExtra("name") ?: return finish()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(24), dp(14), dp(10))
            setBackgroundColor(Style.T.bg)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(TextView(this).apply {
            text = person; textSize = 22f; typeface = Style.title(); setTextColor(Style.T.text)
            textDirection = View.TEXT_DIRECTION_RTL
        })
        root.addView(TextView(this).apply {
            text = if (Filter.isFamily(this@TicketActivity, person)) "ברשימת משפחה וחברים" else "+ להוסיף למשפחה וחברים (לא יפתחו לו פניות)"
            textSize = 13f; setTextColor(Style.T.accent); setPadding(0, dp(4), 0, 0)
            setOnClickListener {
                Filter.setFamily(this@TicketActivity, Filter.family(this@TicketActivity) + person)
                text = "ברשימת משפחה וחברים"
            }
        })
        val info = TextView(this).apply { text = "טוען את השיחה..."; textSize = 13f; setTextColor(Style.T.muted); setPadding(0, dp(4), 0, dp(8)) }
        root.addView(info)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        Style.paint(root, resources.displayMetrics.density)

        Thread {
            val msgs = Fs.ticketMessages(this, person)
            ui.post {
                if (msgs == null) { info.text = "אין חיבור כרגע. נסה שוב בעוד רגע."; return@post }
                info.text = "${msgs.size} הודעות"
                val me = WaListener.clean(person)
                var lastDay = ""
                for (m in msgs) {
                    val day = local(m.at, "dd/MM/yyyy")
                    if (day != lastDay) {
                        lastDay = day
                        list.addView(TextView(this).apply {
                            text = day; textSize = 12f; gravity = Gravity.CENTER; setTextColor(Style.T.muted)
                            setPadding(0, dp(10), 0, dp(4))
                        }, LinearLayout.LayoutParams(-1, -2))
                    }
                    val theirs = WaListener.clean(m.sender) == me || m.sender.isBlank()
                    val bubble = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(10), dp(6), dp(10), dp(6))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(10).toFloat()
                            setColor(if (theirs) Style.T.surface else Style.T.mine)
                        }
                    }
                    if (!theirs && m.sender != "עופר") bubble.addView(TextView(this).apply {
                        text = m.sender; textSize = 11f; setTextColor(Style.T.ok)
                    })
                    bubble.addView(TextView(this).apply {
                        text = m.text; textSize = 15f; setTextColor(Style.T.text); textDirection = View.TEXT_DIRECTION_RTL
                    })
                    bubble.addView(TextView(this).apply {
                        text = local(m.at, "HH:mm") + (if (m.source.isNotEmpty()) " · ${m.source}" else "")
                        textSize = 10f; setTextColor(Style.T.muted)
                    })
                    // in a right-to-left screen, START is the right side
                    val lp = LinearLayout.LayoutParams(-2, -2).apply {
                        bottomMargin = dp(4)
                        gravity = if (theirs) Gravity.START else Gravity.END
                        if (theirs) marginEnd = dp(40) else marginStart = dp(40)
                    }
                    list.addView(bubble, lp)
                }
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
        }.start()
    }

    private fun local(iso: String, pattern: String): String = try {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        java.text.SimpleDateFormat(pattern, java.util.Locale.US).format(f.parse(iso.take(19))!!)
    } catch (e: Exception) { "" }
}
