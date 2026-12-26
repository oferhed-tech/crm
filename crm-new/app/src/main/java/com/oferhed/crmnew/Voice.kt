package com.oferhed.crmnew

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Short spoken commands, through the phone's own free speech recognition.
 * The app shows "זה מה שהבנתי" and does nothing until the user taps to confirm.
 * Nothing is ever sent to a resident and nothing is deleted by voice.
 */
object Voice {
    /** action: open | close | status | note | reminder | transfer | task | unknown. */
    data class Cmd(val action: String, val ticket: Fs.Ticket?, val name: String, val status: String,
                   val dept: String, val text: String, val whenMs: Long?, val whenWords: String)

    private val STATUS_WORDS = listOf("מחכה לתושב" to "res", "אצל מחלקה" to "dept", "אצל המחלקה" to "dept",
        "בטיפול" to "work", "חדשה" to "new", "סגורה" to "closed")

    /** Finds the person: the longest ticket name (or alias) that appears in what was said. */
    private fun findTicket(said: String, tickets: List<Fs.Ticket>): Pair<Fs.Ticket, String>? {
        val pairs = tickets.flatMap { t -> (listOf(t.name) + t.aliases).filter { it.length > 1 }.map { WaListener.clean(it) to t } }
        pairs.filter { said.contains(it.first) }.maxByOrNull { it.first.length }?.let { return it.second to it.first }
        // only a first name was said, and it fits exactly one open ticket
        val words = said.split(Regex("\\s+")).map { it.trim(',', '.', '?') }.filter { it.length > 1 }
        val byFirst = tickets.filter { t -> t.status != "closed" && words.any { w -> WaListener.clean(t.name).split(" ").firstOrNull() == w || WaListener.clean(t.name).split(" ").firstOrNull() == w.removePrefix("ל").removePrefix("של") } }
        if (byFirst.size == 1) return byFirst[0] to WaListener.clean(byFirst[0].name).split(" ")[0]
        return null
    }

    fun understand(c: Context, said: String, tickets: List<Fs.Ticket>, depts: List<Fs.Dept>): Cmd {
        val hit = findTicket(said, tickets)
        val masked = if (hit != null) said.replace(hit.second, "[שם]") else said
        var action = ""; var status = ""; var dept = ""; var text = ""; var whenWords = ""
        if (Ai.anyKey(c)) {
            Ai.voice(c, Filter.mask(masked))?.let { j ->
                action = j.optString("action"); status = j.optString("status"); dept = j.optString("dept")
                text = j.optString("text"); whenWords = j.optString("when")
            }
        }
        if (action.isEmpty() || action == "unknown") {
            // without Gemini (or when it is busy): a few plain words
            val s = masked
            action = when {
                Regex("תזכורת|תזכיר").containsMatchIn(s) -> "reminder"
                Regex("הערה").containsMatchIn(s) -> "note"
                Regex("משימה").containsMatchIn(s) -> "task"
                Regex("(תעביר|העבר|להעביר).*(מחלקה|מחלקת|לאגף)").containsMatchIn(s) -> "transfer"
                Regex("תסגור|סגור|לסגור").containsMatchIn(s) -> "close"
                Regex("פנייה חדשה|תפתח|פתח פנייה|לפתוח").containsMatchIn(s) -> "open"
                STATUS_WORDS.any { s.contains(it.first) } -> "status"
                else -> "unknown"
            }
            if (status.isEmpty()) status = STATUS_WORDS.firstOrNull { s.contains(it.first) }?.second ?: ""
            if (text.isEmpty()) text = s.substringAfter(":", "").trim().ifEmpty {
                Regex("(הערה|תזכורת|משימה)( ל\\[שם\\])?( ש| על| בנושא)?\\s*(.*)").find(s)?.groupValues?.get(4)?.trim() ?: ""
            }
            if (whenWords.isEmpty()) whenWords = Regex("(בעוד [^,]+|מחרתיים[^,]*|מחר[^,]*|היום[^,]*|ביום [^,]+)").find(s)?.value ?: ""
        }
        if (dept.isEmpty() && action == "transfer") dept = depts.map { it.name }.filter { said.contains(it) }.maxByOrNull { it.length } ?: ""
        if (action == "close") status = "closed"
        var name = hit?.first?.name ?: ""
        if (action == "open" && hit == null) {
            name = Regex("(פנייה חדשה|פתח פנייה|תפתח פנייה)\\s*(ל|של|עבור)?\\s*([^,:]+?)(\\s+(בנושא|על|ש)\\s|[,:]|$)").find(said)?.groupValues?.get(3)?.trim() ?: ""
        }
        val whenMs = if (action == "reminder") Notify.parseWhen(whenWords.ifEmpty { said }) else null
        return Cmd(action, hit?.first, name, status, dept, text.ifEmpty { if (action == "open") "" else said }, whenMs, whenWords)
    }

    /** "זה מה שהבנתי" in plain words. */
    fun describe(cmd: Cmd): String {
        val who = cmd.ticket?.name ?: cmd.name.ifEmpty { "(לא זוהה שם)" }
        return when (cmd.action) {
            "open" -> "לפתוח פנייה חדשה ל$who" + (if (cmd.text.isNotBlank()) ": ${cmd.text}" else "")
            "close" -> "לסגור את הפנייה של $who"
            "status" -> "להעביר את הפנייה של $who ל\"${Fs.ONE[cmd.status] ?: "?"}\""
            "note" -> "להוסיף הערה לפנייה של $who: ${cmd.text}"
            "reminder" -> "תזכורת על $who" + (if (cmd.whenMs != null) " ב-" + SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date(cmd.whenMs)) else " (לא הבנתי מתי)") +
                (if (cmd.text.isNotBlank()) ": ${cmd.text}" else "")
            "transfer" -> "להעביר את $who למחלקת ${cmd.dept.ifEmpty { "(לא זוהתה מחלקה)" }}. וואטסאפ ייפתח עם הסיכום, ואתה לוחץ שלח."
            "task" -> "משימת מנהל חדשה: ${cmd.text}"
            else -> "לא הבנתי את הפקודה"
        }
    }

    /** What still blocks the command, or "" when it can run. */
    fun missing(cmd: Cmd): String = when {
        cmd.action == "unknown" -> "לא הבנתי. אפשר לנסות שוב, למשל: \"תסגור את הפנייה של דנה\""
        cmd.action == "open" && cmd.name.isBlank() -> "צריך שם לפנייה"
        cmd.action == "task" && cmd.text.isBlank() -> "לא הבנתי מה המשימה"
        cmd.action !in setOf("open", "task") && cmd.ticket == null -> "לא מצאתי פנייה עם השם הזה"
        cmd.action == "status" && cmd.status.isEmpty() -> "לא הבנתי לאיזה שלב"
        cmd.action == "reminder" && cmd.whenMs == null -> "לא הבנתי מתי להזכיר"
        cmd.action == "transfer" && cmd.dept.isEmpty() -> "לא הבנתי לאיזו מחלקה"
        else -> ""
    }

    /** Runs a confirmed command (off the main thread). Returns a short result line. Transfer is done by the screen. */
    fun run(c: Context, cmd: Cmd): String {
        val t = cmd.ticket
        return when (cmd.action) {
            "open" -> { Fs.newTicket(c, cmd.name, cmd.text, "voice"); "נפתחה פנייה ל${cmd.name}" }
            "close", "status" -> if (Fs.updateTicket(c, t!!.id, mapOf("status" to cmd.status, "note" to "שונה בפקודה קולית ל\"${Fs.ONE[cmd.status]}\"")))
                "הפנייה של ${t.name} עברה ל\"${Fs.ONE[cmd.status]}\"" else "השינוי לא נשמר, נסה שוב"
            "note" -> if (Fs.addNote(c, t!!.id, cmd.text)) "נוספה הערה לפנייה של ${t.name}" else "ההערה לא נשמרה"
            "reminder" -> {
                Notify.remind(c, cmd.whenMs!!, "תזכורת: ${t!!.name}", cmd.text.ifBlank { t.summary.ifBlank { t.lastText } }, t.id)
                Fs.addNote(c, t.id, "תזכורת ל-" + SimpleDateFormat("dd/MM HH:mm", Locale.US).format(Date(cmd.whenMs)) + (if (cmd.text.isNotBlank()) ": ${cmd.text}" else ""))
                "התזכורת נקבעה"
            }
            "task" -> { val k = Tasks.make(c, cmd.text, "voice", Profile.myLabel(c)); if (Fs.saveTask(c, k)) "נוספה משימה (${Tasks.label(k.prio)})" else "המשימה לא נשמרה" }
            else -> ""
        }
    }
}
