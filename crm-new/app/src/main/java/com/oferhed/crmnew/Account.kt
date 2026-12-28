package com.oferhed.crmnew

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.widget.Toast

/**
 * The account of an invited user: leaving it on this phone, and deleting everything that is his.
 * The first system has neither of them: every function here stops at once on a phone that belongs to it.
 */
object Account {
    /** Out of the account on this phone. What is in the cloud stays, and is there again after the next sign-in. */
    fun leave(a: Activity) {
        if (!Fs.isUsers(a)) return
        val n = Fs.pending(a)
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("יציאה מהחשבון")
            .setMessage("הפניות נשארות שמורות, ויחזרו כשתיכנס שוב עם אותו חשבון גוגל. מהטלפון הזה יימחקו ההגדרות, המפתחות והסיסמאות, ולכן כדאי לשמור קודם קובץ הגדרות." +
                (if (n > 0) "\n\n$n הודעות עוד לא נשמרו בענן, והן יימחקו. כדאי לחכות לחיבור לאינטרנט." else "") + "\n\nהאפליקציה תיסגר.")
            .setPositiveButton("יציאה") { _, _ -> clearPhone(a) }.setNegativeButton("ביטול", null).show()
    }

    /** Two questions, then every document of this user is deleted, and the phone is cleared. */
    fun deleteAll(a: Activity) {
        if (!Fs.isUsers(a)) return
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("מחיקת הנתונים שלי")
            .setMessage("יימחקו כל הפניות, ההודעות, המשימות והמחלקות שלך, וגם ההגדרות בטלפון הזה. אי אפשר לשחזר אותן.\n\nהגיליון נשאר בדרייב שלך, ואפשר למחוק אותו שם. כדאי למחוק לפני שמוציאים אותך מרשימת המוזמנים, כי אחר כך כבר אין לך גישה למחיקה.")
            .setPositiveButton("המשך") { _, _ ->
                AlertDialog.Builder(a, Style.dialogTheme()).setTitle("למחוק הכול?").setMessage("זו השאלה האחרונה. אחרי המחיקה שום דבר לא חוזר.")
                    .setPositiveButton("כן, למחוק הכול") { _, _ -> run(a) }.setNegativeButton("ביטול", null).show()
            }.setNegativeButton("ביטול", null).show()
    }

    private fun run(a: Activity) {
        val d = AlertDialog.Builder(a, Style.dialogTheme()).setMessage("מוחק...").setCancelable(false).show()
        Thread {
            val ok = Fs.deleteMine(a.applicationContext)
            a.runOnUiThread {
                try { d.dismiss() } catch (_: Exception) {}
                if (ok) { Toast.makeText(a, "הכול נמחק", Toast.LENGTH_LONG).show(); clearPhone(a) }
                else AlertDialog.Builder(a, Style.dialogTheme()).setMessage("המחיקה לא הושלמה, כנראה בגלל החיבור. מה שעוד לא נמחק נשאר, ואפשר ללחוץ שוב.").setPositiveButton("סגירה", null).show()
            }
        }.start()
    }

    /** Android empties the app: settings, keys, files, permissions and alarms, and closes it. The next start is the sign-in screen. */
    private fun clearPhone(c: Context) {
        if (!Fs.isUsers(c)) return
        (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).clearApplicationUserData()
    }
}
