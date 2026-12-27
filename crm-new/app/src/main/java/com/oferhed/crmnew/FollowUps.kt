package com.oferhed.crmnew

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Follow-ups: "לדבר עם משה כהן" on a ticket, with an optional date and time. They live in the
 * app (never in the Sheet; the date also goes to Google Tasks), are listed in the "משימות" tab, and a notification comes
 * at the set time.
 */
object FollowUps {
    private val ui = Handler(Looper.getMainLooper())
    private val FMT = SimpleDateFormat("dd/MM HH:mm", Locale.US)
    fun whenText(at: Long) = if (at <= 0) "" else FMT.format(Date(at))

    private fun pending(c: Context, f: Fs.FollowUp): PendingIntent {
        val i = Intent(c, ReminderAlarm::class.java).putExtra("title", "מטלת המשך" + (if (f.name.isNotBlank()) ": ${f.name}" else "")).putExtra("text", f.text)
            .putExtra("id", f.ticket).putExtra("n", ("fu" + f.id).hashCode())
        return PendingIntent.getBroadcast(c, ("fu" + f.id).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun schedule(c: Context, f: Fs.FollowUp) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        if (f.done || f.at <= System.currentTimeMillis()) { am.cancel(pending(c, f)); return }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, f.at, pending(c, f))
    }

    fun cancel(c: Context, f: Fs.FollowUp) { c.getSystemService(AlarmManager::class.java)?.cancel(pending(c, f)) }

    /** After a restart of the phone alarms are gone: set them again whenever the list is read. */
    fun rescheduleAll(c: Context, list: List<Fs.FollowUp>) { list.forEach { schedule(c, it) } }

    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()

    /** The "מטלת המשך" dialog on a ticket. [old] edits an existing one. */
    fun edit(a: Activity, ticketId: String, name: String, old: Fs.FollowUp? = null, meeting: String = "", initial: String = "", done: () -> Unit) {
        var chosen = old?.at ?: 0L
        val what = EditText(a).apply { hint = "מה לעשות? למשל: לדבר עם משה כהן"; textDirection = View.TEXT_DIRECTION_RTL; setText(old?.text ?: initial) }
        val whenBox = EditText(a).apply { hint = "מתי? למשל: מחר ב-9 (לא חובה)"; textDirection = View.TEXT_DIRECTION_RTL; setText(whenText(chosen)) }
        val pick = Button(a).apply {
            text = "📅 בחירת תאריך ושעה"
            setOnClickListener {
                val cal = Calendar.getInstance().apply { if (chosen > 0) timeInMillis = chosen }
                DatePickerDialog(a, { _, y, m, d ->
                    TimePickerDialog(a, { _, h, min ->
                        val pc = Calendar.getInstance(); pc.set(y, m, d, h, min, 0); pc.set(Calendar.MILLISECOND, 0)
                        chosen = pc.timeInMillis; whenBox.setText(whenText(chosen))
                    }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
                }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
            }
        }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(a, 20), dp(a, 8), dp(a, 20), 0); layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(what); addView(whenBox); addView(pick)
        }
        val b = AlertDialog.Builder(a, Style.dialogTheme()).setTitle(if (old == null) "מטלת המשך" else "עריכת מטלה").setView(box)
            .setPositiveButton("שמירה") { _, _ ->
                val text = what.text.toString().trim()
                if (text.isEmpty()) { Toast.makeText(a, "צריך לכתוב מה לעשות", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                val w = whenBox.text.toString().trim()
                val at = when {
                    w.isEmpty() -> 0L
                    chosen > 0 && w == whenText(chosen) -> chosen
                    else -> Notify.parseWhen(w) ?: run { Toast.makeText(a, "לא הבנתי מתי. אפשר לבחור מהלוח.", Toast.LENGTH_LONG).show(); return@setPositiveButton }
                }
                val f = Fs.FollowUp(old?.id ?: Fs.newId(), ticketId, name, text, at, false, old?.created ?: "", old?.meeting ?: meeting)
                Thread {
                    val ok = Fs.saveFollowUp(a, f)
                    if (ok) { schedule(a, f); SheetSync.bg(a, true) }
                    ui.post {
                        Toast.makeText(a, if (!ok) "לא נשמר, אין חיבור" else if (at > 0) "נשמר. תקבל התראה ב-${whenText(at)}" else "נשמר בלשונית משימות", Toast.LENGTH_LONG).show()
                        done()
                    }
                }.start()
            }.setNegativeButton("ביטול", null)
        if (old != null) b.setNeutralButton("מחיקה") { _, _ ->
            Thread { val ok = Fs.deleteFollowUp(a, old.id); if (ok) { cancel(a, old); SheetSync.gone(a, old.id) }; ui.post { done() } }.start()
        }
        b.show()
        Style.paint(box, a.resources.displayMetrics.density)
    }

    fun setDone(c: Context, f: Fs.FollowUp, d: Boolean): Boolean {
        val n = f.copy(done = d)
        val ok = Fs.saveFollowUp(c, n)
        if (ok) schedule(c, n)
        return ok
    }
}
