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
    private lateinit var have: Button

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
            text = "כניסה עם חשבון הגוגל שלך. הפניות שלך שמורות באזור שלך."
            textSize = 16f; setTextColor(Style.T.text); gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(22))
        })
        go = Button(this).apply { text = "כניסה עם גוגל"; isAllCaps = false; textSize = 17f; setOnClickListener { start() } }
        root.addView(go, LinearLayout.LayoutParams(-1, -2))
        have = Button(this).apply { text = "כבר יש לי מערכת (טלפון חדש)"; isAllCaps = false; textSize = 15f; setOnClickListener { existing() } }
        root.addView(have, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        root.addView(TextView(this).apply {
            text = "הוזמנת לאפליקציה? נכנסים עם \"כניסה עם גוגל\", גם בטלפון חדש, והפניות שלך חוזרות. הכפתור השני מיועד רק למי שחיבר חשבון גוגל בטלפון הישן, בהגדרות, \"מעבר לטלפון חדש\"."
            textSize = 13f; setTextColor(Style.T.muted); gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0)
        })
        msg = TextView(this).apply { textSize = 14f; setTextColor(Style.T.muted); gravity = Gravity.CENTER; setPadding(0, dp(16), 0, 0) }
        root.addView(msg)
        setContentView(root)
    }

    /** The user's own system from another phone, opened with the Google account that was connected to it there. */
    private fun existing() {
        fun free(s: String) { go.isEnabled = true; have.isEnabled = true; msg.text = s }
        go.isEnabled = false; have.isEnabled = false; msg.text = "בחר את חשבון הגוגל שחיברת בטלפון הישן..."
        GSignIn.get(this) { id, err ->
            if (id == null) { free(err); return@get }
            msg.text = "פותח את המערכת שלך..."
            Thread {
                val e = Fs.openExisting(this, id)
                runOnUiThread {
                    if (e.isNotEmpty()) free(e)
                    else android.app.AlertDialog.Builder(this, Style.dialogTheme()).setTitle("המערכת נפתחה").setMessage("יש לך קובץ הגדרות ששמרת בטלפון הישן?")
                        .setPositiveButton("בחירת הקובץ") { _, _ ->
                            try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), Backup.OPEN) } catch (_: Exception) { enter() } }
                        .setNegativeButton("להמשיך בלי") { _, _ -> enter() }.setCancelable(false).show()
                }
            }.start()
        }
    }

    private fun enter() { startActivity(Intent(this, MainActivity::class.java)); finish() }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != Backup.OPEN) return
        val from = data?.data
        if (resultCode == RESULT_OK && from != null && !Backup.read(applicationContext, from))
            android.widget.Toast.makeText(this, "זה לא קובץ הגדרות של האפליקציה. אפשר לשחזר גם אחר כך, בהגדרות.", android.widget.Toast.LENGTH_LONG).show()
        enter()
    }

    private fun start() {
        go.isEnabled = false; msg.text = "פותח את החשבונות שבטלפון..."
        GSignIn.get(this) { id, err ->
            if (id == null) { go.isEnabled = true; msg.text = err; return@get }
            msg.text = "נכנס..."
            Thread {
                val e = Fs.signInGoogle(this, id)
                val ok = if (e.isEmpty()) Fs.invited(this) else null
                // what his other phone already made: the departments, the sheet
                val known = ok == true && Fs.loadCloud(this)
                runOnUiThread {
                    when {
                        e.isNotEmpty() -> { go.isEnabled = true; msg.text = e }
                        ok == true && known -> { startActivity(Intent(this, MainActivity::class.java)); finish() }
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
