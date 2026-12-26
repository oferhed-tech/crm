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
        val DIALERS = setOf("com.samsung.android.dialer", "com.google.android.dialer", "com.android.dialer",
            "com.android.server.telecom", "com.android.phone", "com.samsung.android.incallui")
        private val MISSED = Regex("שלא נענ|לא נענ|missed call", RegexOption.IGNORE_CASE)
        private val COUNT_TITLE = Regex("^\\d+ ")
        @Volatile var lastSeen: String = ""

        /** Invisible direction marks that WhatsApp puts around names and numbers. */
        private val MARKS = Regex("[\u200e\u200f\u202a-\u202e\u2066-\u2069\ufeff]")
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
        Thread { Fs.flush(this); try { Filter.process(this) } catch (_: Exception) {} }.start()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            // keeps the sheet (and Gmail read directly) in sync even when the app is closed
            SheetSync.bg(applicationContext)
            CallRecs.scan(applicationContext)
            val n = sbn.notification ?: return
            MailLog.seen(applicationContext, sbn.packageName)
            if (sbn.packageName in DIALERS) { call(sbn, n); return }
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
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
            style?.messages
                ?.forEach { msg ->
                    val text = clean(msg.text?.toString().orEmpty())
                    if (text.isNotEmpty()) messages.add(text to msg.timestamp)
                }
            if (messages.isEmpty()) {
                val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.let { clean(it) }.orEmpty()
                if (text.isNotEmpty()) messages.add(text to sbn.postTime)
            }
            val pkg = sbn.packageName
            val app = applicationContext
            // the sender's number, when WhatsApp passes it (a "tel:" address on the message's person)
            val hint = style?.messages?.lastOrNull()?.person?.let { p -> listOfNotNull(p.uri, p.key).firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:") } ?: ""
            Thread {
                for ((text, at) in messages) {
                    // a chat message comes as a messaging-style notification; the word checks are
                    // only for plain notices, so a resident who writes "גיבוי" still gets through
                    if (style == null && SYSTEM_TEXT.containsMatchIn(text)) continue
                    if (Regex("^\\d+ (הודעות חדשות|new messages)").containsMatchIn(text)) continue
                    if (Profile.isManager(app, title)) { Tasks.fromManager(app, text, "wa", title); lastSeen = title; continue }
                    // a voice message: the recording is found and written out first, then it goes in as usual
                    if (VoiceNotes.handle(app, title, text, pkg, at) { words ->
                            Filter.incoming(app, title, words, pkg, at)
                            try { Filter.process(app) } catch (_: Exception) {}
                        }) { lastSeen = title; continue }
                    Filter.incoming(app, title, text, pkg, at, hint)
                    lastSeen = title
                }
                try { Filter.process(app) } catch (_: Exception) {}
            }.start()
        } catch (_: Exception) {
        }
    }

    /** A mail notification of a mailbox the user listed. Title = sender, text = subject and the start of the mail. */
    private fun mail(sbn: StatusBarNotification, n: Notification) {
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val ex = n.extras ?: return
        val sender = clean(ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return)
        val app = applicationContext
        val gmail = sbn.packageName == Profile.GMAIL
        val appName = if (gmail) "ג'ימייל" else "אאוטלוק"
        if (sender.isEmpty() || COUNT_TITLE.containsMatchIn(sender) || sender in setOf("Gmail", "Outlook")) {
            if (sender.isNotEmpty()) MailLog.note(app, "$appName: דילגתי על התראה מסכמת (\"$sender\")"); return
        }
        val account = ex.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        // Outlook works like WhatsApp: every mail notification comes in, whatever account it names
        val box = if (gmail) Profile.boxFor(app, sbn.packageName, account) else null
        if (box == null && gmail) { MailLog.note(app, "$appName מ-$sender: דילגתי, התיבה לא מוגדרת באפליקציה"); return }
        // Gmail read directly: the notice only says a mail came, the script brings it in full
        if (box != null && SheetSync.gmailLive(app, box)) { SheetSync.bg(app, soon = true); MailLog.note(app, "$appName מ-$sender: ייקלט ישירות דרך הגיליון"); return }
        val text = clean((ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty())
        if (text.isEmpty()) { MailLog.note(app, "$appName מ-$sender: דילגתי, אין טקסט בהתראה"); return }
        val pkg = if (gmail) Profile.GMAIL else Profile.OUTLOOK
        val at = sbn.postTime
        Thread {
            if (Filter.isFamily(app, sender)) { MailLog.note(app, "$appName מ-$sender: משפחה וחברים, לא נקלט"); return@Thread }
            if (Profile.isManager(app, sender, account)) { Tasks.fromManager(app, text, "mail", sender); MailLog.note(app, "$appName מ-$sender: נכנס למשימות מנהל"); return@Thread }
            Filter.incoming(app, sender, "מייל: " + text.take(3000), pkg, at)
            MailLog.note(app, "$appName מ-$sender: התקבל. אם אין לו פנייה פתוחה, הוא נבדק אחרי 10 דקות שקט")
            try { Filter.process(app) } catch (_: Exception) {}
        }.start()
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
