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
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Thread { Fs.flush(this) }.start()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            if (sbn.packageName !in PACKAGES) return
            val n = sbn.notification ?: return
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
            val ex = n.extras ?: return
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: return
            if (title.isEmpty() || title == "WhatsApp" || title == "WhatsApp Business") return

            val messages = mutableListOf<Pair<String, Long>>()
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
                ?.messages
                ?.forEach { msg ->
                    val text = msg.text?.toString()?.trim().orEmpty()
                    if (text.isNotEmpty()) messages.add(text to msg.timestamp)
                }
            if (messages.isEmpty()) {
                val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) messages.add(text to sbn.postTime)
            }
            val pkg = sbn.packageName
            val app = applicationContext
            Thread {
                for ((text, at) in messages) {
                    if (Regex("^\\d+ (הודעות חדשות|new messages)").containsMatchIn(text)) continue
                    Fs.add(app, title, text, pkg, at)
                    lastSeen = title
                }
            }.start()
        } catch (_: Exception) {
        }
    }
}
