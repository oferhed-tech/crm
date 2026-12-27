package com.oferhed.crmnew

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The first screen of a new install: sign in with Google. The app then opens the user's own locked area
 * in the users' Firebase, if the owner put this email on the invite list. Nothing here touches the first phone's system.
 */
class SignInActivity : Activity() {
    private lateinit var msg: TextView
    private lateinit var go: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        Style.apply(this, false)
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(28), dp(28), dp(28), dp(28))
            setBackgroundColor(Style.T.bg); layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(TextView(this).apply { text = "המוקד שלי"; textSize = 28f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Style.T.accent); gravity = Gravity.CENTER })
        root.addView(TextView(this).apply {
            text = "כניסה עם חשבון הגוגל שלך. האפליקציה פותחת לך אזור נעול משלך, ורק אתה רואה את הפניות שלך."
            textSize = 16f; setTextColor(Style.T.text); gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(22))
        })
        go = Button(this).apply { text = "כניסה עם גוגל"; isAllCaps = false; textSize = 17f; setOnClickListener { start() } }
        root.addView(go, LinearLayout.LayoutParams(-1, -2))
        msg = TextView(this).apply { textSize = 14f; setTextColor(Style.T.muted); gravity = Gravity.CENTER; setPadding(0, dp(16), 0, 0) }
        root.addView(msg)
        setContentView(root)
    }

    private fun start() {
        go.isEnabled = false; msg.text = "פותח את החשבונות שבטלפון..."
        GSignIn.get(this) { id, err ->
            if (id == null) { go.isEnabled = true; msg.text = err; return@get }
            msg.text = "נכנס..."
            Thread {
                val e = Fs.signInGoogle(this, id)
                val ok = if (e.isEmpty()) Fs.invited(this) else null
                runOnUiThread {
                    when {
                        e.isNotEmpty() -> { go.isEnabled = true; msg.text = e }
                        ok == true -> { startActivity(Intent(this, MainActivity::class.java)); finish() }
                        ok == false -> {
                            val mail = Fs.email(this); Fs.signOut(this); go.isEnabled = true
                            msg.text = "הכתובת $mail עוד לא ברשימת המוזמנים. אפשר לבקש ממי שנתן לך את האפליקציה להוסיף אותה, ואז ללחוץ שוב."
                        }
                        else -> { Fs.signOut(this); go.isEnabled = true; msg.text = "אין חיבור כרגע. נסה שוב בעוד רגע." }
                    }
                }
            }.start()
        }
    }
}
