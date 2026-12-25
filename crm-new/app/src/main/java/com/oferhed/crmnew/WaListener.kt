package com.oferhed.crmnew

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

/** Stage 1: every new WhatsApp (Business) message notification goes to Firebase. */
class WaListener : NotificationListenerService() {

    companion object {
        val PACKAGES = setOf("com.whatsapp.w4b", "com.whatsapp")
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
            if (sbn.packageName !in PACKAGES) return
            val n = sbn.notification ?: return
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
            Thread {
                for ((text, at) in messages) {
                    // a chat message comes as a messaging-style notification; the word checks are
                    // only for plain notices, so a resident who writes "גיבוי" still gets through
                    if (style == null && SYSTEM_TEXT.containsMatchIn(text)) continue
                    if (Regex("^\\d+ (הודעות חדשות|new messages)").containsMatchIn(text)) continue
                    Filter.incoming(app, title, text, pkg, at)
                    lastSeen = title
                }
                try { Filter.process(app) } catch (_: Exception) {}
            }.start()
        } catch (_: Exception) {
        }
    }
}
