package com.oferhed.crmnew

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The report: a real Excel file (.xlsx) for a chosen range (the last month, then steps of three
 * months, or everything), with a summary sheet, a sheet per month and every ticket. Built from the
 * whole saved history, archive included, and handed over as a file through the share menu.
 */
object Report {
    private val ui = Handler(Looper.getMainLooper())

    private fun monthsBack(m: Int): Long {
        val cal = Calendar.getInstance(); cal.add(Calendar.MONTH, -m); return cal.timeInMillis
    }

    fun pick(a: Activity) {
        Toast.makeText(a, "אוסף את כל הפניות...", Toast.LENGTH_SHORT).show()
        Thread {
            val all = Fs.allTickets(a)
            ui.post {
                if (all == null) { Toast.makeText(a, "אין חיבור כרגע", Toast.LENGTH_LONG).show(); return@post }
                if (all.isEmpty()) { Toast.makeText(a, "אין עדיין פניות לדוח", Toast.LENGTH_LONG).show(); return@post }
                val oldest = all.map { Archive.millis(it.updated) }.filter { it > 0 }.minOrNull() ?: System.currentTimeMillis()
                val labels = ArrayList<String>(); val months = ArrayList<Int>()
                labels.add("חודש אחרון"); months.add(1)
                var m = 3
                while (monthsBack(m - 3) > oldest && m <= 600) {
                    labels.add(if (m % 12 == 0) (if (m == 12) "שנה" else "${m / 12} שנים") else "$m חודשים"); months.add(m); m += 3
                }
                labels.add("הכל"); months.add(0)
                val kinds = arrayOf("פניות פתוחות", "פניות שטופלו", "שיחות בלי בקשה עירונית", "הכל")
                val on = booleanArrayOf(true, true, false, false)
                AlertDialog.Builder(a, Style.dialogTheme()).setTitle("דוח לאקסל: מה לכלול?")
                    .setMultiChoiceItems(kinds, on) { d, i, v ->
                        on[i] = v
                        val lv = (d as AlertDialog).listView
                        if (i == 3) for (k in 0..2) { on[k] = v; lv.setItemChecked(k, v) }
                        else if (!v && on[3]) { on[3] = false; lv.setItemChecked(3, false) }
                    }
                    .setPositiveButton("הבא") { _, _ ->
                        val pick = if (on[3]) setOf(0, 1, 2) else (0..2).filter { on[it] }.toSet()
                        if (pick.isEmpty()) { Toast.makeText(a, "לא נבחר כלום", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                        val what = if (pick.size == 3) "הכל" else pick.joinToString(", ") { kinds[it] }
                        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("דוח לאקסל: איזה טווח?")
                            .setItems(labels.toTypedArray()) { _, i -> Thread { make(a, all.filter { kindOf(it) in pick }, months[i], labels[i], what) }.start() }
                            .setNegativeButton("ביטול", null).show()
                    }.setNegativeButton("ביטול", null).show()
            }
        }.start()
    }

    /** 0 open, 1 handled, 2 a friendly chat with no request. */
    private fun kindOf(t: Fs.Ticket) = when {
        t.closeReason == "שיחה חברית" -> 2
        t.status != "closed" -> 0
        else -> 1
    }

    private fun make(a: Activity, all: List<Fs.Ticket>, months: Int, label: String, what: String = "הכל") {
        try {
            val from = if (months == 0) 0L else monthsBack(months)
            val list = all.filter { Archive.millis(it.updated) >= from }.sortedByDescending { Archive.millis(it.updated) }
            val day = SimpleDateFormat("dd/MM/yyyy", Locale.US)
            val closed = list.filter { it.status == "closed" }
            fun dept(t: Fs.Ticket) = if (t.div.isBlank()) "בלי מחלקה" else t.div + (if (t.dep.isBlank()) "" else " · " + t.dep)

            val sum = ArrayList<List<Any>>()
            sum.add(listOf("דוח פניות", label))
            sum.add(listOf("כולל", what))
            sum.add(listOf("מתאריך", if (from == 0L) (list.lastOrNull()?.let { Export.local(it.updated, "dd/MM/yyyy") } ?: "") else day.format(Date(from))))
            sum.add(listOf("עד", day.format(Date())))
            sum.add(listOf("", ""))
            sum.add(listOf("סך הכל פניות", list.size))
            sum.add(listOf("נסגרו", closed.size))
            sum.add(listOf("עדיין פתוחות", list.size - closed.size))
            sum.add(listOf("דחופות", list.count { it.urgent }))
            sum.add(listOf("", ""))
            sum.add(listOf("לפי סטטוס", "פניות"))
            for ((k, l) in Fs.STATUSES) { val n = list.count { it.status == k }; if (n > 0) sum.add(listOf(Fs.ONE[k] ?: l, n)) }
            sum.add(listOf("", ""))
            sum.add(listOf("איך נסגרו", "פניות"))
            for (r in listOf("נפתר", "הופנה", "לא רלוונטי")) sum.add(listOf(r, closed.count { it.closeReason == r }))
            sum.add(listOf("לא צוין", closed.count { it.closeReason.isBlank() }))
            sum.add(listOf("", ""))
            sum.add(listOf("לפי מחלקה", "פניות", "נסגרו", "נפתר", "הופנה", "לא רלוונטי"))
            for ((d, ts) in list.groupBy { dept(it) }.entries.sortedByDescending { it.value.size }) {
                val c = ts.filter { it.status == "closed" }
                sum.add(listOf(d, ts.size, c.size, c.count { it.closeReason == "נפתר" }, c.count { it.closeReason == "הופנה" }, c.count { it.closeReason == "לא רלוונטי" }))
            }

            val byMonth = ArrayList<List<Any>>()
            byMonth.add(listOf("חודש", "פניות", "נסגרו", "נפתר", "הופנה", "לא רלוונטי"))
            for ((k, ts) in list.groupBy { Archive.monthKey(it) }.entries.sortedByDescending { it.key }) {
                val c = ts.filter { it.status == "closed" }
                byMonth.add(listOf(Archive.monthName(k), ts.size, c.size, c.count { it.closeReason == "נפתר" }, c.count { it.closeReason == "הופנה" }, c.count { it.closeReason == "לא רלוונטי" }))
            }

            val rows = ArrayList<List<Any>>()
            rows.add(listOf("עדכון אחרון", "שם", "טלפון", "סטטוס", "איך נסגר", "בארכיון", "אגף", "מחלקה", "דחוף", "סיכום", "הודעה אחרונה", "מקורות", "הודעות"))
            for (t in list) rows.add(listOf(Export.local(t.updated), t.name, t.phone, Fs.ONE[t.status] ?: t.status, t.closeReason,
                if (t.archived) "כן" else "", t.div, t.dep, if (t.urgent) "כן" else "", t.summary, t.lastText.take(500),
                t.srcs.joinToString(" ") { Export.srcName(it) }, t.count))

            val dir = File(a.cacheDir, "export").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val f = File(dir, "דוח פניות - $label - ${SimpleDateFormat("dd-MM-yyyy", Locale.US).format(Date())}.xlsx")
            Xlsx.write(f, listOf(Xlsx.Sheet("סיכום", sum), Xlsx.Sheet("לפי חודש", byMonth), Xlsx.Sheet("פניות", rows)))
            ui.post { Export.share(a, f, "דוח פניות: $label", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") }
        } catch (e: Exception) {
            ui.post { Toast.makeText(a, "לא הצלחתי להכין את הדוח", Toast.LENGTH_LONG).show() }
        }
    }
}
