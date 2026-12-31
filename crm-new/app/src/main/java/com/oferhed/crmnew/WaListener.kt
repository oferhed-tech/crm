package com.oferhed.crmnew

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

/**
 * Reads the phone's notifications: WhatsApp messages, mails of the mailboxes set in Settings,
 * and missed calls (a note only on an open ticket of the same caller).
 */
class WaListener : NotificationListenerService() {

    companion object {
        val PACKAGES = setOf("com.whatsapp.w4b", "com.whatsapp")
        val MAIL = setOf(Profile.GMAIL, Profile.OUTLOOK)
        /** Work mail apps other than Gmail: Outlook (any build), Samsung Email, Microsoft's other mail apps. */
        fun workMail(p: String) = p == Profile.OUTLOOK || p.contains("outlook", true) || p.startsWith("com.samsung.android.email") ||
            p.startsWith("com.microsoft.") && p.contains("mail", true)
        /** Apps of mailboxes that can be connected directly: their notification says that a mail came, and is not read. */
        private val SIGNS = setOf("com.yahoo.mobile.client.android.mail", "com.samsung.android.email.provider", "com.google.android.gm.lite")
        val DIALERS = setOf("com.samsung.android.dialer", "com.google.android.dialer", "com.android.dialer",
            "com.android.server.telecom", "com.android.phone", "com.samsung.android.incallui")
        private val MISSED = Regex("שלא נענ|לא נענ|missed call", RegexOption.IGNORE_CASE)
        private val COUNT_TITLE = Regex("^\\d+ ")
        @Volatile var lastSeen: String = ""

        /** Invisible direction marks that WhatsApp puts around names and numbers. */
        private val MARKS = Regex("[\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff]")
        /**
         * A group: WhatsApp's own mark on the notification, or a title that ends with the name of the one who wrote
         * ("group: person") while that person has another name. A ":" in a name alone means nothing.
         */
        fun isGroup(n: Notification, style: NotificationCompat.MessagingStyle?): Boolean {
            if (style?.isGroupConversation == true || n.extras?.getBoolean("android.isGroupConversation") == true) return true
            if (android.os.Build.VERSION.SDK_INT >= 26 && n.shortcutId?.endsWith("@g.us") == true) return true
            val title = clean(n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty())
            val by = clean(style?.messages?.lastOrNull()?.person?.name?.toString().orEmpty())
            return by.isNotEmpty() && by != title && title.endsWith(": $by")
        }
        /** The notification's own link to the chat, for someone without a number. In memory only, the last ones. */
        private val links = object : LinkedHashMap<String, android.app.PendingIntent>() {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<String, android.app.PendingIntent>?) = size > 60 }
        fun openChat(c: android.content.Context, name: String): Boolean {
            val pi = synchronized(links) { links[clean(name)] } ?: return false
            return try {
                if (android.os.Build.VERSION.SDK_INT >= 34) pi.send(c, 0, null, null, null, null, android.app.ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle())
                else pi.send()
                true
            } catch (_: Exception) { synchronized(links) { links.remove(clean(name)) }; false }
        }

        fun clean(s: String) = MARKS.replace(s, "").trim()

        private val APP_TITLES = setOf("WhatsApp", "WhatsApp Business", "וואטסאפ", "וואטסאפ עסקי")

        /** WhatsApp's own notices: searching, backup, sync, web login, summaries. Never a ticket. */
        private val SYSTEM_TEXT = Regex(
            "^(\\d+ (הודעות חדשות|new messages))|" +
            "חיפוש הודעות|מחפש הודעות|בודק הודעות|Checking for new messages|Searching for messages|" +
            "גיבוי|Backing up|Backup|מסנכרן|סנכרון|Syncing|" +
            "WhatsApp Web|מחובר במכשיר|Logged in|" +
            "שלא נענ|missed (voice |video )?calls?|" +
            "\\d+ הודעות מ-?\\d+ צ'?אטים|\\d+ messages from \\d+ chats",
            RegexOption.IGNORE_CASE
        )
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val app = applicationContext
        Clock.listener = true
        Hourly.arm(app)
        BotIn.go(app)
        Thread { Fs.flush(app); try { Filter.process(app) } catch (_: Exception) {}; try { Tasks.flush(app) } catch (_: Exception) {} }.start()
    }

    override fun onListenerDisconnected() { Clock.listener = false; super.onListenerDisconnected() }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            // keeps the sheet (and Gmail read directly) in sync even when the app is closed
            SheetSync.bg(applicationContext)
            MailBoxes.bg(applicationContext)
            CallRecs.scan(applicationContext)
            Later.go(applicationContext)
            BotIn.go(applicationContext)
            Thread { try { Journal.process(applicationContext) } catch (_: Exception) {} }.start()
            val n = sbn.notification ?: return
            MailLog.seen(applicationContext, sbn.packageName)
            if (sbn.packageName in DIALERS) { call(sbn, n); return }
            if (sbn.packageName in SIGNS || sbn.packageName in MAIL || workMail(sbn.packageName)) MailBoxes.bg(applicationContext, soon = true)
            if (sbn.packageName in MAIL || workMail(sbn.packageName)) {
                val ex0 = n.extras
                MailLog.raw(applicationContext, (if (sbn.packageName == Profile.GMAIL) "ג'ימייל" else "אאוטלוק") +
                    (if (sbn.user?.hashCode() != android.os.Process.myUserHandle().hashCode()) " (פרופיל עבודה)" else "") +
                    " · כותרת: " + clean(ex0?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()).take(40) +
                    " · חשבון: " + ex0?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().take(40) +
                    (if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) " · סיכום קבוצה" else ""))
                mail(sbn, n); return
            }
            if (sbn.packageName !in PACKAGES) return
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
            val ex = n.extras ?: return
            val title = clean(ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return)
            if (title.isEmpty() || title in APP_TITLES) return
            // WhatsApp's own service notices (progress, backup, sync) are not messages
            if (n.category == Notification.CATEGORY_PROGRESS || n.category == Notification.CATEGORY_SERVICE ||
                n.category == Notification.CATEGORY_STATUS || n.category == Notification.CATEGORY_SYSTEM) return
            if (ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 ||
                ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)) return

            val messages = mutableListOf<Pair<String, Long>>()
            val mine = mutableListOf<Pair<String, Long>>()
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
            // a group is not read at all: nothing of it is saved, checked or sent
            if (isGroup(n, style)) { WaLog.note(applicationContext, title.substringBefore(": "), "קבוצה, לא נקלטה"); return }
            style?.messages
                ?.forEach { msg ->
                    val text = clean(msg.text?.toString().orEmpty())
                    // an answer of the user himself, sent from the notification: known only when the other messages do name their writer
                    val own = if (msg.person == null) style.messages.any { it.person?.name?.toString()?.let { x -> clean(x) == title } == true }
                        else msg.person?.name?.toString()?.let { x -> x.isNotBlank() && x == style.user.name?.toString() && clean(x) != title } == true
                    if (text.isNotEmpty()) (if (own) mine else messages).add(text to msg.timestamp)
                }
            if (messages.isEmpty() && mine.isEmpty()) {
                val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.let { clean(it) }.orEmpty()
                if (text.isNotEmpty()) messages.add(text to sbn.postTime)
            }
            val pkg = sbn.packageName
            val app = applicationContext
            // the sender's number, when WhatsApp passes it (a "tel:" address on the message's person)
            val hint = style?.messages?.lastOrNull()?.person?.let { p -> listOfNotNull(p.uri, p.key).firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:") }
                ?: n.shortcutId?.takeIf { it.endsWith("@s.whatsapp.net") }?.substringBefore("@")?.let { "+$it" } ?: ""
            val chat = Who.chatId(n.shortcutId)
            n.contentIntent?.let { synchronized(links) { links[title] = it } }
            Thread {
                for ((text, at) in messages) {
                    // a chat message comes as a messaging-style notification; the word checks are
                    // only for plain notices, so a resident who writes "גיבוי" still gets through
                    if (style == null && SYSTEM_TEXT.containsMatchIn(text)) continue
                    if (Regex("^\\d+ (הודעות חדשות|new messages)").containsMatchIn(text)) continue
                    if (Profile.isManager(app, title)) { lastSeen = title
                        // his voice message is written out first, and then it is a task with words
                        if (!VoiceNotes.handle(app, title, text, pkg, at, { Tasks.fromManager(app, text, "wa", title, at, hold = true) }) { words -> Tasks.voiceDone(app, text, at, words) }) Tasks.fromManager(app, text, "wa", title, at)
                        continue }
                    // family and friends: nothing of theirs is read, written out or sent anywhere
                    if (Filter.isFamily(app, title) || (hint.isNotEmpty() && Filter.isFamily(app, hint))) { WaLog.note(app, title, "ברשימת משפחה וחברים, לא נקלטה"); continue }
                    // a voice message is saved at once; then the recording is found and written out.
                    if (VoiceNotes.handle(app, title, text, pkg, at, { Filter.incoming(app, title, text, pkg, at, hint, hold = true, chat = chat) }) { words ->
                            Filter.voiceDone(app, title, text, pkg, at, words)
                            try { Filter.process(app) } catch (_: Exception) {}
                        }) { lastSeen = title; continue }
                    Filter.incoming(app, title, text, pkg, at, hint, chat = chat)
                    lastSeen = title
                }
                try { Filter.process(app) } catch (_: Exception) {}
                if (mine.isNotEmpty() && !Filter.isFamily(app, title)) Fs.openTicketOf(app, title, hint)?.let { t ->
                    Said.save(app, t, mine.map { Fs.Shared(Profile.myLabel(app), it.first, it.second) }, "וואטסאפ מההתראה", mail = false) }
            }.start()
        } catch (_: Exception) {
        }
    }

    /** A mail notification of a mailbox the user listed. Title = sender, text = subject and the start of the mail. */
    private fun mail(sbn: StatusBarNotification, n: Notification) {
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras ?: return
        val title = clean(ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return)
        val app = applicationContext
        val gmail = sbn.packageName == Profile.GMAIL
        val appName = if (gmail) "ג'ימייל" else "אאוטלוק"
        val account = ex.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        // Outlook works like WhatsApp: every mail notification comes in, whatever account it names
        val box = if (gmail) Profile.boxFor(app, sbn.packageName, account) else null
        if (box == null && gmail) { MailLog.note(app, "$appName מ-$title: דילגתי, התיבה לא מוגדרת באפליקציה"); return }
        // Gmail read directly: the notice only says a mail came, the script brings it in full
        if (box != null && MailBoxes.direct(box)) { MailLog.note(app, "$appName מ-$title: ייקלט ישירות מהתיבה"); return }
        if (box != null && SheetSync.bySheet(app, box)) { SheetSync.mailCame(app); MailLog.note(app, "$appName מ-$title: ייקלט ישירות דרך הגיליון"); return }
        if (!gmail && !MailBoxes.outlookOnScreen(app)) { MailLog.note(app, "$appName מ-$title: ייקלט ישירות מהתיבה"); return }
        val at = sbn.postTime

        // several mails in one notification ("3 new emails"): each line is one mail, taken on its own
        if (title.isEmpty() || COUNT_TITLE.containsMatchIn(title) || title in setOf("Gmail", "Outlook")) {
            val lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (lines.isNullOrEmpty()) { if (title.isNotEmpty()) MailLog.note(app, "$appName: התראה על כמה מיילים בלי פירוט (\"$title\")"); return }
            var took = 0
            for (line in lines) {
                val (from, what) = splitLine(line) ?: continue
                take(app, appName, from, what, at); took++
            }
            MailLog.note(app, "$appName: התראה על כמה מיילים, נלקחו $took מתוך ${lines.size}")
            return
        }
        val text = clean((ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty())
        if (text.isEmpty()) { MailLog.note(app, "$appName מ-$title: דילגתי, אין טקסט בהתראה"); return }
        take(app, appName, title, text, at)
    }

    /** One mail: family is skipped, the manager's own mail goes to manager tasks (by sender only), the rest is judged. */
    private fun take(app: android.content.Context, appName: String, sender: String, text: String, at: Long) {
        val pkg = if (appName == "ג'ימייל") Profile.GMAIL else Profile.OUTLOOK
        // the same mail can come once in a "several mails" notification and again on its own
        val key = sender + "|" + text.take(120)
        synchronized(mailsDone) {
            val now = System.currentTimeMillis()
            mailsDone.entries.removeAll { now - it.value > 6 * 3_600_000L }
            if (mailsDone.containsKey(key)) return
            mailsDone[key] = now
        }
        Thread {
            // two Outlook boxes on the phone, and one of them is connected: its mails come from there
            if (pkg == Profile.OUTLOOK && Profile.boxes(app).any { it.mode == "ms" }) { MailBoxes.read(app); if (MailBoxes.knows(app, sender, text)) return@Thread }
            if (Filter.isFamily(app, sender)) { MailLog.note(app, "$appName מ-$sender: משפחה וחברים, לא נקלט"); return@Thread }
            // the manager by who sent it, never by the mailbox it came to (a mail to the manager's box is a request like any other)
            if (Profile.isManager(app, sender)) { Tasks.fromManager(app, text, "mail", sender, at); MailLog.note(app, "$appName מ-$sender: נכנס למשימות מנהל"); return@Thread }
            Filter.incoming(app, sender, "מייל: " + text.take(3000), pkg, at)
            MailLog.note(app, "$appName מ-$sender: התקבל ונבדק עכשיו")
            try { Filter.process(app) } catch (_: Exception) {}
        }.start()
    }

    private val mailsDone = LinkedHashMap<String, Long>()

    /** A line of a "several mails" notification: the sender is the bold part at its start; else up to a wide gap or a colon. */
    private fun splitLine(line: CharSequence?): Pair<String, String>? {
        if (line == null) return null
        val all = line.toString()
        if (line is android.text.Spanned) {
            val bold = line.getSpans(0, line.length, android.text.style.StyleSpan::class.java)
                .filter { it.style and android.graphics.Typeface.BOLD != 0 && line.getSpanStart(it) == 0 }
                .maxByOrNull { line.getSpanEnd(it) }
            if (bold != null) {
                val end = line.getSpanEnd(bold)
                val from = clean(all.substring(0, end)); val what = clean(all.substring(end))
                if (from.isNotEmpty() && what.isNotEmpty()) return from to what
            }
        }
        val m = Regex("^(.{2,60}?)(?:\\s{2,}|\\t|:\\s)(.+)$").find(clean(all)) ?: return null
        return m.groupValues[1].trim() to m.groupValues[2].trim()
    }

    private val callsDone = LinkedHashSet<String>()

    /** A missed call: a note only on an open ticket of the same caller. Nothing else ever opens. */
    private fun call(sbn: StatusBarNotification, n: Notification) {
        val ex = n.extras ?: return
        val title = clean(ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty())
        val text = clean(ex.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty())
        val missed = n.category == "missed_call" || MISSED.containsMatchIn(title) || MISSED.containsMatchIn(text)
        if (!missed) return
        val caller = (if (MISSED.containsMatchIn(title)) text else title).trim()
        if (caller.isEmpty() || MISSED.containsMatchIn(caller) || COUNT_TITLE.containsMatchIn(caller)) return
        val key = caller + "|" + (sbn.postTime / 60_000)
        if (!callsDone.add(key)) return
        while (callsDone.size > 200) callsDone.remove(callsDone.first())
        val app = applicationContext
        val at = sbn.postTime
        Thread {
            if (Filter.isFamily(app, caller)) return@Thread
            if (Fs.missedCall(app, caller, at)) lastSeen = "שיחה שלא נענתה: $caller"
        }.start()
    }
}
