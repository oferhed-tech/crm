package com.oferhed.crmnew

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Calendar

/**
 * Reads only: presses nothing, scrolls nothing, sends nothing.
 * - WhatsApp: when the user opens the chat of someone who has an open ticket, the messages on the screen (his replies too)
 *   are saved in that ticket. Groups and people without a ticket are ignored.
 * - Outlook: the mails on the screen of a conversation with someone who has an open ticket, each under the one who wrote it,
 *   and what the user writes there, once he presses Send.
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

    override fun onServiceConnected() {
        lastNote = "הקריאה מחוברת"; Clock.reader = true
        getSharedPreferences("crmnew_read", MODE_PRIVATE).edit().putBoolean("was", true).putBoolean("told", false).apply()
    }
    override fun onUnbind(i: android.content.Intent?): Boolean { Clock.reader = false; return super.onUnbind(i) }
    override fun onInterrupt() {}

    private var soon = false
    private var lookedAt = 0L

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) { if (e.packageName?.toString() == Profile.OUTLOOK) try { clicked(e) } catch (_: Exception) {}; return }
        // once almost at once, so a chat that is left quickly is read too, and once more after the screen settled
        if (!soon && System.currentTimeMillis() - lookedAt > 1000) { soon = true; ui.postDelayed({ soon = false; try { look() } catch (_: Exception) {} }, 300) }
        if (waiting) return
        waiting = true
        ui.postDelayed({ waiting = false; try { look() } catch (_: Exception) {} }, 2000)
    }

    // ---------- has the user left the chat ----------

    private var watched: Triple<String, String, String>? = null
    private fun watch(ticket: String, name: String, pkg: String) = ui.post { val on = watched != null; watched = Triple(ticket, name, pkg); if (!on) check() }
    /** The app gets no notice when another app opens, so while a reply waits to be read it looks every few seconds whether the chat is still there. */
    private fun check() {
        val (ticket, name, pkg) = watched ?: return
        ui.postDelayed({
            val w = watched
            val here = try { rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }?.let { title(it, pkg) } == name } catch (_: Exception) { false }
            when {
                w?.first != ticket -> check()
                here -> check()
                else -> { watched = null; val app = applicationContext; Thread { try { Journal.left(app, ticket) } catch (_: Exception) {} }.start() }
            }
        }, 4000)
    }

    private fun look() {
        lookedAt = System.currentTimeMillis()
        val root = rootInActiveWindow ?: return
        when (val pkg = root.packageName?.toString()) {
            "com.whatsapp.w4b", "com.whatsapp" -> readChat(root, pkg)
            Profile.OUTLOOK -> if (MailBoxes.outlookOnScreen(this)) readMail(root, "אאוטלוק מהמסך")
            // Gmail on the screen only for a box that nothing else reads
            Profile.GMAIL -> if (MailBoxes.gmailOnScreen(this)) readMail(root, "ג'ימייל מהמסך")
        }
    }

    // ---------- WhatsApp ----------

    private fun title(root: AccessibilityNodeInfo, pkg: String): String? = listOf("conversation_contact_name", "conversation_contact_name_text", "contact_name", "toolbar_title")
        .firstNotNullOfOrNull { id ->
            root.findAccessibilityNodeInfosByViewId("$pkg:id/$id")?.firstOrNull()?.text?.toString()
                ?.let { WaListener.clean(it) }?.takeIf { it.isNotEmpty() }
        }

    private fun readChat(root: AccessibilityNodeInfo, pkg: String) {
        val name = title(root, pkg) ?: return // not inside a chat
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
            val idx = Fs.openTicketOf(app, name)
                ?: run { noTicket(app, name, fresh, pkg); again(name, fresh); return@Thread }
            val person = idx.name
            val n = Said.save(app, idx, fresh.map { Fs.Shared(if (it.out) Profile.myLabel(app) else name, it.text, it.at) }, "וואטסאפ מהמסך", mail = false)
            if (n < 0) again(name, fresh)
            // what the user wrote is read by the AI a little after he leaves the chat, or after a quiet minute in it
            if (n > 0 && fresh.any { it.out }) watch(idx.id, name, pkg)
            lastNote = when { n > 0 -> "נקראו $n הודעות חדשות מהצ'אט של $person"; n == 0 -> "$person: ${fresh.size} הודעות על המסך, כולן כבר בפנייה"; else -> "קריאת הצ'אט של $person לא נשמרה" }
            WaLog.read(app, person, if (n > 0) "צ'אט, $n הודעות חדשות נשמרו" else if (n == 0) "צ'אט, אין חדש" else "צ'אט, לא נשמר")
        }.start()
    }

    /** Someone without an open ticket: nothing is saved, unless the user turned on "בדיקת צ'אט פתוח". Then what he wrote in the last day waits for the filter. */
    private fun noTicket(app: Context, name: String, fresh: List<ChatRows.Msg>, pkg: String) {
        lastNote = "$name: אין לו פנייה פתוחה, לא נשמר"
        WaLog.read(app, name, "צ'אט, אין לו פנייה פתוחה")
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

    // ---------- mail ----------

    /** The open conversation, to know whose answer is written now. */
    private var talk: Triple<Fs.Idx, String, Long>? = null
    /** What the user is writing, in memory only, until he presses Send. */
    private var draft: Pair<String, List<String>>? = null
    private val SEND = Regex("^(שלח|שליחה|שלח הודעה|שליחת הודעה|send|send message|send now)$", RegexOption.IGNORE_CASE)

    private fun readMail(root: AccessibilityNodeInfo, from: String) {
        val nodes = ArrayList<MailText.Node>()
        mailWalk(root, false, nodes, intArrayOf(0))
        val app = applicationContext
        keepDraft(nodes)
        // nothing but a mail that is being written, or the list of mails
        if (nodes.none { it.web && !it.edit }) return
        val key = Fs.sha(nodes.filter { it.web }.joinToString("|") { it.text })
        if (key in mailsDone) return
        Thread {
            val idx = Fs.indexOrNull(app) ?: return@Thread
            val depts = Fs.depts(app) ?: emptyList()
            val mails = MailText.read(nodes, System.currentTimeMillis()) { x -> Profile.isMe(app, plain(x)) || person(x, idx) != null || Said.ofDept(depts, x) }
            if (mails.isEmpty()) return@Thread
            val t = mailTicket(app, mails, nodes, idx)
            if (t == null) { if (mails.any { it.from.isNotEmpty() }) WaLog.read(app, plain(mails.first { it.from.isNotEmpty() }.from), "מייל, לא נמצאה פנייה פתוחה אחת שמתאימה"); mailsDone.add(key); return@Thread }
            if (Filter.isFamily(app, t.name)) return@Thread
            ui.post { talk = Triple(t, from, System.currentTimeMillis()) }
            val now = System.currentTimeMillis(); var saved = 0; var failed = false; var unknown = 0
            for (m in mails) {
                if (m.from.isEmpty()) { unknown++; continue }
                val who = plain(m.from); val me = Profile.isMe(app, who)
                val his = !me && person(m.from, idx)?.id == t.id
                val shared = Fs.Shared(if (me) Profile.myLabel(app) else who, "מייל: " + m.body.take(6000), if (m.at > 0) m.at else now, if (me || his) "" else if (Said.ofDept(depts, who)) "dept" else "other")
                // a mail whose time is not known is kept, but it moves nothing: it may be an old one
                val n = Said.save(app, t, listOf(shared), from, mail = true, told = m.at > 0 && now - m.at < 48 * 3_600_000L)
                if (n > 0) saved += n else if (n < 0) failed = true
            }
            if (!failed) mailsDone.add(key)
            lastNote = if (saved > 0) "נקראו $saved מיילים בפנייה של ${t.name}" else if (failed) "קריאת המייל לא נשמרה" else "המיילים של ${t.name} כבר בפנייה"
            WaLog.read(app, t.name, "מייל, " + (if (saved > 0) "$saved נשמרו" else if (failed) "לא נשמר" else "אין חדש") + (if (unknown > 0) ", $unknown בלי שולח ברור" else ""))
        }.start()
    }

    private fun keepDraft(nodes: List<MailText.Node>) {
        val written = nodes.filter { it.edit && !it.id.contains("search", true) && !it.id.contains("subject", true) }.maxByOrNull { it.text.length } ?: return
        draft = written.text to nodes.filter { !it.web && it.text != written.text }.map { it.text }
    }

    private fun plain(s: String) = WaListener.clean(s).substringBefore("<").trim().ifEmpty { MailText.address(s) }
    /** The open ticket whose name, alias or address this is. */
    private fun person(x: String, idx: Map<String, Fs.Idx>): Fs.Idx? {
        val a = MailText.address(x)
        return (idx[plain(x)] ?: if (a.isEmpty()) null else idx.values.firstOrNull { it.mail.equals(a, true) })?.takeIf { it.status != "closed" }
    }

    /** The one open ticket of a conversation: by the people in it, else by a subject that is already in a ticket. More than one: none. */
    private fun mailTicket(app: Context, mails: List<MailText.Mail>, nodes: List<MailText.Node>, idx: Map<String, Fs.Idx>): Fs.Idx? {
        val people = mails.flatMap { listOf(it.from) + it.head }.mapNotNull { person(it, idx) }.distinctBy { it.id }
        if (people.size == 1) return people[0]
        val open = idx.values.filter { it.status != "closed" }.distinctBy { it.id }
        val named = nodes.filter { !it.web }.map { Said.bySubject(app, it.text) }.filter { it.isNotEmpty() }.distinct().mapNotNull { id -> open.firstOrNull { it.id == id } }
        return named.singleOrNull { people.isEmpty() || it.id in people.map { p -> p.id } }
    }

    /** Send was pressed in Outlook: what was written becomes the user's own answer in the ticket of that conversation. */
    private fun clicked(e: AccessibilityEvent) {
        val label = listOfNotNull(e.contentDescription, e.source?.contentDescription).map { it.toString() } + e.text.map { it.toString() }
        if (label.none { SEND.matches(WaListener.clean(it)) } || !MailBoxes.outlookOnScreen(this)) return
        // the last words may have been typed after the last look
        try { rootInActiveWindow?.takeIf { it.packageName?.toString() == Profile.OUTLOOK }?.let { val nodes = ArrayList<MailText.Node>(); mailWalk(it, false, nodes, intArrayOf(0)); keepDraft(nodes) } } catch (_: Exception) {}
        val (raw, shown) = draft ?: return; draft = null
        val words = MailText.own(raw); if (words.length < 2) return
        val open = talk?.takeIf { System.currentTimeMillis() - it.third < 30 * 60_000L }?.first; talk = null
        val app = applicationContext
        Thread {
            val idx = Fs.indexOrNull(app) ?: return@Thread
            val to = shown.mapNotNull { person(it, idx) }.distinctBy { it.id }
            val t = to.singleOrNull() ?: (if (to.isEmpty()) open else null) ?: run { WaLog.read(app, "מייל שכתבת", "לא נמצאה פנייה פתוחה אחת שמתאימה"); return@Thread }
            val n = Said.save(app, t, listOf(Fs.Shared(Profile.myLabel(app), "מייל: " + words.take(6000), System.currentTimeMillis())), "אאוטלוק מהמסך", mail = true)
            WaLog.read(app, t.name, if (n > 0) "מייל ששלחת, נשמר" else if (n == 0) "מייל ששלחת, כבר בפנייה" else "מייל ששלחת, לא נשמר")
        }.start()
    }

    private fun mailWalk(n: AccessibilityNodeInfo, inWeb: Boolean, out: ArrayList<MailText.Node>, count: IntArray) {
        if (count[0]++ > 800) return
        val here = inWeb || n.className?.toString() == "android.webkit.WebView"
        val t = (n.text ?: n.contentDescription)?.toString().orEmpty().trim()
        if (t.isNotEmpty() && n.isVisibleToUser && (!here || n.childCount == 0 || n.isEditable)) out.add(MailText.Node(n.viewIdResourceName?.substringAfter(":id/").orEmpty(), t, here, n.isEditable))
        // inside what the user writes there is nothing more to read
        if (!n.isEditable) for (i in 0 until n.childCount) n.getChild(i)?.let { mailWalk(it, here, out, count) }
        else if (t.isEmpty()) { val x = ArrayList<MailText.Node>(); for (i in 0 until n.childCount) n.getChild(i)?.let { mailWalk(it, here, x, count) }
            if (x.isNotEmpty()) out.add(MailText.Node(n.viewIdResourceName?.substringAfter(":id/").orEmpty(), x.joinToString("\n") { it.text }, here, true)) }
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
