package com.oferhed.crmnew

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Stage 3: in WhatsApp, "ייצוא צ'אט" (or sharing selected messages) and picking "המוקד שלי"
 * adds that chat to the person's ticket, or opens one. Nothing is sent anywhere else.
 */
class ShareActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(size: Float, bold: Boolean = false, color: Int = Style.T.text) = TextView(this).apply {
        textSize = size; setTextColor(color)
        if (bold) typeface = Style.title()
        textDirection = View.TEXT_DIRECTION_RTL
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Style.apply(this, true)
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
            setBackgroundColor(Style.T.bg)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            minimumWidth = dp(300)
        }
        root.addView(text(20f, true).apply { this.text = "שיתוף להמוקד שלי" })
        val info = text(14f, color = Style.T.muted).apply { this.text = "קורא את הצ'אט..."; setPadding(0, dp(6), 0, dp(6)) }
        root.addView(info)
        setContentView(root)
        Style.paint(root, resources.displayMetrics.density)

        Thread {
            val (title, body) = readShare(intent)
            val msgs = parse(body)
            val guess = WaListener.clean(nameFrom(title) ?: mainSender(msgs) ?: "")
            val names = Fs.ticketNames(this)
            ui.post { showForm(root, info, guess, msgs, names, body) }
        }.start()
    }

    private fun showForm(root: LinearLayout, info: TextView, guess: String, msgs: List<Fs.Shared>, names: List<String>, body: String) {
        if (msgs.isEmpty()) {
            info.text = "לא מצאתי הודעות של צ'אט בשיתוף הזה. אפשר לשמור את הטקסט כמשימת מנהל, או בוואטסאפ: ⋮ > עוד > ייצוא צ'אט > בלי מדיה > המוקד שלי."
            if (body.isNotBlank()) root.addView(taskButton(body.trim().take(1500)))
            root.addView(Button(this).apply { text = "סגירה"; isAllCaps = false; setOnClickListener { finish() } })
            Style.paint(root, resources.displayMetrics.density)
            return
        }
        info.text = "נמצאו ${msgs.size} הודעות. לאיזו פנייה לצרף?"
        val name = EditText(this).apply {
            setText(guess); hint = "שם או מספר כמו בוואטסאפ"
            textDirection = View.TEXT_DIRECTION_RTL
        }
        root.addView(name)
        // recent tickets as quick picks, closest name first
        val picks = names.sortedByDescending { if (guess.isNotEmpty() && it.contains(guess)) 1 else 0 }.take(8)
        if (picks.isNotEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(4)) }
            for (p in picks) row.addView(TextView(this).apply {
                text = p; textSize = 13f
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = GradientDrawable().apply { cornerRadius = dp(999).toFloat(); setStroke(dp(1), Style.T.border) }
                setOnClickListener { name.setText(p) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
            root.addView(HorizontalScrollView(this).apply { addView(row) })
        }
        val result = text(14f).apply { setPadding(0, dp(6), 0, dp(6)) }
        val save = Button(this).apply { text = "צירוף לפנייה"; isAllCaps = false }
        val close = Button(this).apply { text = "ביטול"; isAllCaps = false; setOnClickListener { finish() } }
        root.addView(save)
        root.addView(taskButton(msgs.takeLast(5).joinToString("\n") { it.text }.take(1500)))
        root.addView(close); root.addView(result)
        Style.paint(root, resources.displayMetrics.density)
        save.setOnClickListener {
            val person = WaListener.clean(name.text.toString())
            if (person.isEmpty()) { name.error = "צריך שם"; return@setOnClickListener }
            save.isEnabled = false
            result.text = "שומר..."
            Thread {
                val n = Fs.saveShared(this, person, msgs)
                ui.post {
                    if (n < 0) {
                        result.setTextColor(Style.T.danger)
                        result.text = "השמירה לא הצליחה. שלח לי צילום של המסך הזה.\n" + Fs.lastShareError
                        save.isEnabled = true
                    } else {
                        result.setTextColor(Style.T.ok)
                        result.text = if (n == 0) "הכול כבר היה שמור בפנייה של $person." else "נוספו $n הודעות לפנייה של $person."
                        save.visibility = View.GONE
                        close.text = "סגירה"
                    }
                }
            }.start()
        }
    }

    /** The shared words become a manager task instead of a ticket. */
    private fun taskButton(words: String) = Button(this).apply {
        text = "שמירה כמשימת מנהל"; isAllCaps = false
        setOnClickListener {
            isEnabled = false
            Thread {
                val t = Tasks.make(this@ShareActivity, words, "wa", Profile.manager(this@ShareActivity).name)
                val ok = Fs.saveTask(this@ShareActivity, t)
                ui.post {
                    android.widget.Toast.makeText(this@ShareActivity, if (ok) "נשמרה משימה (${Tasks.label(t.prio)})" else "השמירה לא הצליחה", android.widget.Toast.LENGTH_SHORT).show()
                    if (ok) finish() else isEnabled = true
                }
            }.start()
        }
    }

    // ---------- reading what WhatsApp shared ----------

    /** Returns (title, text): title from the subject or file name, text from the file or the shared text. */
    private fun readShare(i: Intent): Pair<String?, String> {
        var title: String? = i.getStringExtra(Intent.EXTRA_SUBJECT)
        val sb = StringBuilder()
        val uris = mutableListOf<Uri>()
        if (i.action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
        } else {
            @Suppress("DEPRECATION")
            (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris.add(it) }
        }
        // with an exported file, WhatsApp's own text ("the chat history is attached...") is not a message
        if (uris.isEmpty()) i.getStringExtra(Intent.EXTRA_TEXT)?.let { sb.append(it).append('\n') }
        for (u in uris) {
            try {
                val fname = displayName(u) ?: ""
                val type = contentResolver.getType(u) ?: ""
                if (fname.endsWith(".zip", true) || type.contains("zip")) {
                    contentResolver.openInputStream(u)?.use { ins ->
                        ZipInputStream(ins).use { z ->
                            var e = z.nextEntry
                            while (e != null) {
                                if (e.name.endsWith(".txt", true)) {
                                    if (title == null) title = e.name
                                    sb.append(z.readBytes().toString(Charsets.UTF_8)).append('\n')
                                }
                                e = z.nextEntry
                            }
                        }
                    }
                } else if (fname.endsWith(".txt", true) || type.startsWith("text/")) {
                    if (title == null || title!!.isBlank()) title = fname
                    contentResolver.openInputStream(u)?.use { sb.append(it.readBytes().toString(Charsets.UTF_8)).append('\n') }
                }
            } catch (_: Exception) {
            }
        }
        return title to sb.toString()
    }

    private fun displayName(u: Uri): String? = try {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (e: Exception) { null }

    /** "WhatsApp Chat with דני.txt" / "צ'אט WhatsApp עם דני" -> דני */
    private fun nameFrom(title: String?): String? {
        if (title.isNullOrBlank()) return null
        val t = WaListener.clean(title).removeSuffix(".txt").removeSuffix(".zip")
        val m = Regex("(?:WhatsApp Chat with|WhatsApp Chat -|צ['׳]אט WhatsApp עם|צ['׳]אט ב-?WhatsApp עם|שיחת WhatsApp עם)\\s*(.+)", RegexOption.IGNORE_CASE).find(t)
        return m?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Without a chat name: the sender who wrote most, other than "you". */
    private fun mainSender(msgs: List<Fs.Shared>): String? =
        msgs.map { it.sender }.filter { it.isNotBlank() && it != "You" && it != "את/ה" && it != "אני" }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

    // Export:  25/12/2026, 14:54 - דני: שלום      or  12/25/26, 2:54 PM - Dani: hi
    // Copied:  [14:54, 25/12/2026] דני: שלום
    private val EXPORT = Regex("^(\\d{1,2}[./]\\d{1,2}[./]\\d{2,4}),? (\\d{1,2}:\\d{2}(?::\\d{2})?(?:\\s?[APap][Mm])?) [-–] ([^:]{1,60}?): (.*)$")
    private val COPIED = Regex("^\\[(\\d{1,2}:\\d{2}(?:\\s?[APap][Mm])?), (\\d{1,2}[./]\\d{1,2}[./]\\d{2,4})\\] ([^:]{1,60}?): (.*)$")

    private fun parse(body: String): List<Fs.Shared> {
        val out = mutableListOf<Fs.Shared>()
        var curSender = ""; var curText = StringBuilder(); var curAt = 0L
        fun flush() {
            val t = curText.toString().trim()
            if (t.isNotEmpty() && !t.contains("<המדיה הושמטה>") && !t.contains("<Media omitted>"))
                out.add(Fs.Shared(WaListener.clean(curSender), t, curAt))
            curText = StringBuilder()
        }
        var lineNo = 0
        for (raw in body.lines()) {
            val line = WaListener.clean(raw)
            val e = EXPORT.find(line)
            val c = if (e == null) COPIED.find(line) else null
            when {
                e != null -> { flush(); curAt = time(e.groupValues[1], e.groupValues[2]) + lineNo; curSender = e.groupValues[3]; curText.append(e.groupValues[4]) }
                c != null -> { flush(); curAt = time(c.groupValues[2], c.groupValues[1]) + lineNo; curSender = c.groupValues[3]; curText.append(c.groupValues[4]) }
                line.isNotEmpty() && curText.isNotEmpty() -> curText.append('\n').append(line)
                line.isNotEmpty() && out.isEmpty() && curSender.isEmpty() -> {
                    // plain shared text with no sender lines: one message, now
                    curAt = System.currentTimeMillis() + lineNo; curText.append(line)
                }
            }
            lineNo++
        }
        flush()
        // keep the latest 1000 messages of a long chat
        return if (out.size > 1000) out.takeLast(1000) else out
    }

    private fun time(date: String, clock: String): Long {
        val d = date.replace('.', '/')
        val cl = clock.uppercase(Locale.US).replace(" ", "")
        val ampm = cl.endsWith("AM") || cl.endsWith("PM")
        val y = if (d.substringAfterLast('/').length <= 2) "yy" else "yyyy"
        val pats = if (ampm) listOf("M/d/$y h:mma", "d/M/$y h:mma", "M/d/$y h:mm:ssa", "d/M/$y h:mm:ssa")
                   else listOf("d/M/$y H:mm", "d/M/$y H:mm:ss", "M/d/$y H:mm")
        for (p in pats) {
            try {
                val f = SimpleDateFormat(p, Locale.US); f.isLenient = false
                return f.parse("$d $cl")!!.time
            } catch (_: Exception) {}
        }
        return System.currentTimeMillis()
    }
}
