package com.oferhed.crmnew

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Calendar

/**
 * Stage 4: reads only, presses nothing, scrolls nothing, sends nothing.
 * - WhatsApp: when Ofer opens the chat of someone who has a ticket, the messages on the screen
 *   (his replies too) are saved in that ticket. Groups and people without a ticket are ignored.
 * - Outlook: when he opens a mail from someone who has a ticket, the mail's words are saved there.
 */
class ScreenReader : AccessibilityService() {

    companion object {
        @Volatile var lastNote: String = ""
        fun on(c: Context): Boolean {
            val s = android.provider.Settings.Secure.getString(c.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            return s.split(':').any { it.startsWith(c.packageName + "/") }
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private var waiting = false
    private var chat = ""
    private val days = HashMap<String, Long>()
    private val told = LinkedHashSet<String>()
    private val mailsDone = HashSet<String>()

    override fun onServiceConnected() { lastNote = "הקריאה מחוברת" }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (waiting) return
        waiting = true
        // after the screen settled
        ui.postDelayed({ waiting = false; try { look() } catch (_: Exception) {} }, 2000)
    }

    private fun look() {
        val root = rootInActiveWindow ?: return
        when (val pkg = root.packageName?.toString()) {
            "com.whatsapp.w4b", "com.whatsapp" -> readChat(root, pkg)
            "com.microsoft.office.outlook" -> readMail(root, "אאוטלוק מהמסך")
            // Gmail on the screen only while it is not read directly (then the script brings the mail)
            Profile.GMAIL -> if (Profile.boxes(this).none { SheetSync.gmailLive(this, it) }) readMail(root, "ג'ימייל מהמסך")
        }
    }

    // ---------- WhatsApp ----------

    private fun readChat(root: AccessibilityNodeInfo, pkg: String) {
        val name = listOf("conversation_contact_name", "conversation_contact_name_text", "contact_name", "toolbar_title")
            .firstNotNullOfOrNull { id ->
                root.findAccessibilityNodeInfosByViewId("$pkg:id/$id")?.firstOrNull()?.text?.toString()
                    ?.let { WaListener.clean(it) }?.takeIf { it.isNotEmpty() }
            } ?: return // not inside a chat
        // the same titles are on other screens too (a list, a contact's page): a real chat also has a place to write
        if (!canWrite(root, pkg)) { lastNote = "מסך וואטסאפ פתוח בלי תיבת כתיבה, ולכן לא נקרא כשיחה"; return }
        if (name != chat) { chat = name; days.clear() }
        val list = root.findAccessibilityNodeInfosByViewId("android:id/list")?.lastOrNull()
            ?: biggestList(root)
            ?: run { lastNote = "צ'אט של $name פתוח, אבל רשימת ההודעות לא נמצאה"; return }
        val rows = (0 until list.childCount).mapNotNull { list.getChild(it) }
            .map { n -> ArrayList<Pair<String, String>>().also { walk(n, it, intArrayOf(0)) }.let { ChatRows.Row(it) } }
        val all = ChatRows.read(rows, System.currentTimeMillis(), days)
            ?: run { lastNote = "$name: קבוצה, לא נקרא"; return }
        if (all.isEmpty()) { lastNote = "צ'אט של $name פתוח, לא זוהו הודעות עם תאריך (${rows.size} שורות)"; return }
        val fresh = all.filter { "$name|${it.at}|${it.key}" !in told }
        if (fresh.isEmpty()) return
        fresh.forEach { told.add("$name|${it.at}|${it.key}") }
        while (told.size > 3000) told.remove(told.first())
        val app = applicationContext
        Thread {
            if (Filter.isFamily(app, name)) { lastNote = "$name: משפחה וחברים, לא נשמר"; return@Thread }
            // only someone with an open ticket: by the name of the chat, or by the phone number
            val idx = Fs.openTicketOf(app, name) ?: Filter.openByPhone(app, name)
                ?: run { noTicket(app, name, fresh, pkg); again(name, fresh); return@Thread }
            val person = idx.name
            val have = Fs.ticketTexts(app, idx.id) ?: run { lastNote = "לא הצלחתי לקרוא את הפנייה של $person"; again(name, fresh); return@Thread }
            val add = fresh.filter { Fs.flat(it.text) !in have }
                .map { Fs.Shared(if (it.out) Profile.myLabel(app) else name, it.text, it.at) }
            if (add.isEmpty()) { lastNote = "$person: ${fresh.size} הודעות על המסך, כולן כבר בפנייה"; return@Thread }
            val n = Fs.saveTo(app, idx.id, add, "וואטסאפ מהמסך", "wa")
            // what the user wrote becomes one journal line after a few quiet minutes
            if (n > 0) Journal.sent(app, idx.id, add.filter { Profile.isMe(app, it.sender) }) else again(name, fresh)
            lastNote = if (n > 0) "נקראו $n הודעות חדשות מהצ'אט של $person" else "קריאת הצ'אט של $person לא נשמרה"
        }.start()
    }

    /** Someone without an open ticket: nothing is saved, unless the user turned on "בדיקת צ'אט פתוח". Then what he wrote in the last day waits for the filter. */
    private fun noTicket(app: Context, name: String, fresh: List<ChatRows.Msg>, pkg: String) {
        lastNote = "$name: אין לו פנייה פתוחה, לא נשמר"
        if (!Filter.openChat(app)) return
        val idx = Fs.indexOrNull(app) ?: return
        // what was written before his last ticket was closed was already dealt with
        val closed = idx[name]?.let { Archive.millis(it.updated) } ?: 0L
        val his = fresh.filter { !it.out && it.at > closed && !Words.isPicture(it.text) && !Words.voiceNoWords(it.text) }
        if (his.isEmpty()) return
        Filter.fromScreen(app, name, his.map { it.text to it.at }, pkg)
        lastNote = "$name: אין לו פנייה פתוחה, ההודעות מהיום נבדקות"
        try { Filter.process(app) } catch (_: Exception) {}
    }

    /** Is there a box to write a message in (and not only a search box)? */
    private fun canWrite(root: AccessibilityNodeInfo, pkg: String): Boolean {
        if (root.findAccessibilityNodeInfosByViewId("$pkg:id/entry")?.any { it.isVisibleToUser } == true) return true
        var left = 800
        fun go(n: AccessibilityNodeInfo, depth: Int): Boolean {
            if (left-- <= 0 || depth > 30) return false
            if (n.isEditable && n.isVisibleToUser && n.viewIdResourceName?.contains("search") != true) return true
            for (i in 0 until n.childCount) if (n.getChild(i)?.let { go(it, depth + 1) } == true) return true
            return false
        }
        return go(root, 0)
    }

    /** Not saved now (no open ticket yet, or no connection): the same messages are looked at again in half a minute. */
    private fun again(name: String, msgs: List<ChatRows.Msg>) {
        ui.postDelayed({ msgs.forEach { told.remove("$name|${it.at}|${it.key}") }; if (!waiting) try { look() } catch (_: Exception) {} }, 30_000)
    }

    /** The scrolling list with the most rows: the chat's messages when the usual id is missing. */
    private fun biggestList(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        fun go(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 25) return
            val cls = n.className?.toString().orEmpty()
            if ((cls.contains("RecyclerView") || cls.contains("ListView")) && n.childCount > (best?.childCount ?: 2)) best = n
            for (i in 0 until n.childCount) n.getChild(i)?.let { go(it, depth + 1) }
        }
        go(root, 0)
        return best
    }

    private fun walk(n: AccessibilityNodeInfo, out: ArrayList<Pair<String, String>>, count: IntArray) {
        if (count[0]++ > 120) return
        val id = n.viewIdResourceName?.substringAfter(":id/").orEmpty()
        if (id.isNotEmpty() && n.isVisibleToUser) out.add(id to (n.text ?: n.contentDescription)?.toString().orEmpty())
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, out, count) }
    }

    // ---------- Outlook ----------

    private fun readMail(root: AccessibilityNodeInfo, from: String) {
        val shown = ArrayList<String>(); val web = ArrayList<String>()
        mailWalk(root, false, shown, web, intArrayOf(0))
        if (web.isEmpty()) return // no open mail on the screen (the inbox list has no mail body)
        val body = web.map { WaListener.clean(it) }.filter { it.isNotEmpty() }
            .fold(ArrayList<String>()) { a, x -> if (a.lastOrNull() != x) a.add(x); a }.joinToString("\n")
        if (body.length < 5) return
        val key = Fs.sha(body.take(500))
        if (key in mailsDone) return
        val cleanShown = shown.map { WaListener.clean(it) }
        val app = applicationContext
        Thread {
            val names = Fs.index(app)
            // the sender: a ticket name that stands alone (or with an address) on the mail's screen
            val hit = names.keys.firstOrNull { c -> c.length > 1 &&
                cleanShown.any { it == c || it.startsWith("$c <") || it.startsWith("$c ‏<") } } ?: return@Thread
            val idx = names[hit]!!
            val person = idx.name
            if (Filter.isFamily(app, person)) return@Thread
            mailsDone.add(key)
            val have = Fs.ticketTexts(app, idx.id) ?: return@Thread
            val text = "מייל: " + body.take(6000)
            if (Fs.flat(text) in have) return@Thread
            val n = Fs.saveTo(app, idx.id, listOf(Fs.Shared(hit, text, System.currentTimeMillis())), from, "mail")
            lastNote = if (n > 0) "נקרא מייל של $person" else "קריאת המייל לא נשמרה"
        }.start()
    }

    private fun mailWalk(n: AccessibilityNodeInfo, inWeb: Boolean, shown: ArrayList<String>, web: ArrayList<String>, count: IntArray) {
        if (count[0]++ > 600) return
        val here = inWeb || n.className?.toString() == "android.webkit.WebView"
        val t = (n.text ?: n.contentDescription)?.toString().orEmpty().trim()
        if (t.isNotEmpty() && n.isVisibleToUser) { shown.add(t); if (here && n.childCount == 0) web.add(t) }
        for (i in 0 until n.childCount) n.getChild(i)?.let { mailWalk(it, here, shown, web, count) }
    }
}

/** Turns the rows of an open WhatsApp chat into messages. */
object ChatRows {
    data class Row(val parts: List<Pair<String, String>>) {
        fun of(id: String) = parts.firstOrNull { it.first == id }?.second
        fun any(vararg ids: String) = parts.any { p -> ids.any { p.first.contains(it) } }
    }
    data class Msg(val out: Boolean, val time: String, val text: String, val at: Long) { val key get() = "$out|$time|$text" }

    private val HOUR = Regex("(\\d{1,2}):(\\d{2})\\s*([AaPp])?")
    private val MONTHS = listOf("ינואר|jan", "פברואר|feb", "מרץ|מרס|mar", "אפריל|apr", "מאי|may", "יוני|jun", "יולי|jul", "אוגוסט|aug", "ספטמבר|sep", "אוקטובר|oct", "נובמבר|nov", "דצמבר|dec")
    private val WEEK = listOf("ראשון|sunday", "שני|monday", "שלישי|tuesday", "רביעי|wednesday", "חמישי|thursday", "שישי|friday", "שבת|saturday")

    private fun day(now: Long, back: Int = 0): Long = Calendar.getInstance().apply {
        timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_MONTH, -back) }.timeInMillis

    fun date(text: String, now: Long): Long? {
        val t = WaListener.clean(text).lowercase()
        if (t == "היום" || t == "today") return day(now)
        if (t == "אתמול" || t == "yesterday") return day(now, 1)
        Regex("^(\\d{1,2})[./](\\d{1,2})[./](\\d{2,4})$").find(t)?.let { m ->
            return of(m.groupValues[3].toInt().let { if (it < 100) 2000 + it else it }, m.groupValues[2].toInt() - 1, m.groupValues[1].toInt()) }
        val month = MONTHS.indexOfFirst { Regex("(^|[^א-ת])ב?($it)").containsMatchIn(t) }
        if (month >= 0) {
            val n = Regex("\\d+").findAll(t).map { it.value.toInt() }.toList()
            val d = n.firstOrNull { it in 1..31 } ?: return null
            return of(n.firstOrNull { it > 2000 } ?: Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR), month, d)
        }
        val w = WEEK.indexOfFirst { p -> p.split("|").any { t == it || t == "יום $it" } }
        if (w < 0) return null
        return (1..7).map { day(now, it) }.first { Calendar.getInstance().apply { timeInMillis = it }.get(Calendar.DAY_OF_WEEK) == w + 1 }
    }
    private fun of(y: Int, m: Int, d: Int): Long = Calendar.getInstance().apply { clear(); set(y, m, d) }.timeInMillis

    private fun minutes(t: String): Int? = HOUR.find(t)?.let {
        val h = it.groupValues[1].toInt(); val p = it.groupValues[3].lowercase()
        (if (p == "p" && h < 12) h + 12 else if (p == "a" && h == 12) 0 else h) * 60 + it.groupValues[2].toInt() }

    /** Only whole messages of a known day. Null = a group: nothing is read. */
    fun read(rows: List<Row>, now: Long, days: MutableMap<String, Long>): List<Msg>? {
        if (rows.any { it.any("name_in_group") }) return null
        val blocks = ArrayList<Pair<Long?, ArrayList<Msg>>>(); blocks.add(null to ArrayList())
        for (r in rows) {
            val divider = r.parts.firstOrNull { it.first.contains("date_divider") }?.second
            if (divider != null) date(divider, now)?.let { blocks.add(it to ArrayList()) }
            val time = WaListener.clean(r.of("date") ?: continue); minutes(time) ?: continue
            val text = (r.of("message_text") ?: r.of("caption")).orEmpty().trim()
            val words = when {
                r.any("audio_seekbar", "voice_note", "audio_player") -> "נשלחה הקלטה"
                r.any("media_container", "image", "thumb", "gif", "video") && r.of("message_text") == null -> "נשלחה תמונה" + (if (text.isEmpty()) "" else ": $text")
                r.any("document", "file_type") -> "נשלח קובץ" + (if (text.isEmpty()) "" else ": $text")
                text.isNotEmpty() -> text
                else -> continue
            }
            blocks.last().second.add(Msg(r.any("status"), time, words.take(2000), 0))
        }
        val out = ArrayList<Msg>()
        for ((k, b) in blocks.withIndex()) {
            val list = b.second
            val known = b.first ?: list.firstNotNullOfOrNull { days[it.key] }
                ?: if (k == blocks.size - 1 && list.lastOrNull()?.let { val m = minutes(it.time)!!; val n = ((now - day(now)) / 60_000).toInt(); n - m in 0..5 } == true) day(now) else null
            if (known != null) for (m in list) {
                days[m.key] = known
                val at = known + minutes(m.time)!! * 60_000L
                if (at <= now + 60_000) out.add(m.copy(at = at))
            }
        }
        return out
    }
}
