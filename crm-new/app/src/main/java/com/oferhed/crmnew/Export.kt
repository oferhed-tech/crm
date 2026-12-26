package com.oferhed.crmnew

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Export to a file that opens in Excel (CSV with a BOM, so Hebrew shows right), shared through the
 * phone's share menu. Nothing is sent by the app itself.
 */
object Export {
    private fun cell(s: String) = "\"" + s.replace("\"", "\"\"").replace("\r", " ") + "\""

    private fun write(c: Context, name: String, rows: List<List<String>>): File {
        val dir = File(c.cacheDir, "export").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, name)
        f.writeText("\uFEFF" + rows.joinToString("\r\n") { r -> r.joinToString(",") { cell(it) } }, Charsets.UTF_8)
        return f
    }

    fun share(c: Context, f: File, title: String, mime: String = "text/csv") {
        val uri = FileProvider.getUriForFile(c, c.packageName + ".files", f)
        val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        c.startActivity(Intent.createChooser(i, "ייצוא לאקסל").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun stamp() = SimpleDateFormat("dd-MM-yyyy", Locale.US).format(Date())

    /** The tickets on the screen right now (with the tab and search applied). */
    fun tickets(c: Context, list: List<Fs.Ticket>, what: String) {
        val rows = ArrayList<List<String>>()
        rows.add(listOf("שם", "סטטוס", "אגף", "מחלקה", "דחוף", "סיכום", "הודעה אחרונה", "מקורות", "הודעות", "עדכון אחרון", "טלפון"))
        for (t in list) rows.add(listOf(t.name, Fs.ONE[t.status] ?: t.status, t.div, t.dep, if (t.urgent) "כן" else "",
            t.summary, t.lastText, t.srcs.joinToString(" ") { srcName(it) }, t.count.toString(), local(t.updated), t.phone))
        share(c, write(c, "פניות - $what - ${stamp()}.csv", rows), "פניות: $what")
    }

    /** One person's whole conversation. */
    fun person(c: Context, t: Fs.Ticket, msgs: List<Fs.Line>) {
        val rows = ArrayList<List<String>>()
        rows.add(listOf("תאריך", "שעה", "מי", "מקור", "הודעה"))
        for (m in msgs) rows.add(listOf(local(m.at, "dd/MM/yyyy"), local(m.at, "HH:mm"), m.sender, m.source, m.text))
        share(c, write(c, "פנייה - ${t.name.replace(Regex("[\\\\/:*?\"<>|]"), " ")} - ${stamp()}.csv", rows), "פנייה: ${t.name}")
    }

    fun srcName(s: String) = when (s) { "wa" -> "וואטסאפ"; "mail" -> "מייל"; "call" -> "שיחה"; "note" -> "ידני"; else -> s }

    fun local(iso: String, pattern: String = "dd/MM/yyyy HH:mm"): String = try {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        SimpleDateFormat(pattern, Locale.US).format(f.parse(iso.take(19))!!)
    } catch (e: Exception) { "" }
}
