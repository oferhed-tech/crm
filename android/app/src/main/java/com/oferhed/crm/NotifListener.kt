package com.oferhed.crm

import android.app.Notification
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import org.json.JSONObject

/**
 * Every new WhatsApp (Business) message notification is queued for the intake script
 * in the established shape: {"sender": title, "text": text}, plus a stable eventId.
 * The script itself still filters groups, reactions, personal contacts etc.
 */
class NotifListener : NotificationListenerService() {

    companion object {
        @Volatile var lastSent: String = ""

        fun packages(c: android.content.Context): Set<String> {
            val s = c.getSharedPreferences("crm_config", MODE_PRIVATE).getString("pkgs", null)
            return (s ?: "com.whatsapp.w4b").split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Net.flush(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            if (!Config.intakeOn(this)) return
            val intake = Config.intake(this)
            if (intake.isBlank()) return
            if (sbn.packageName !in packages(this)) return
            val n = sbn.notification ?: return
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            val ex = n.extras ?: return
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: return
            if (title.isEmpty() || title == "WhatsApp" || title == "WhatsApp Business") return

            // MessagingStyle can carry several messages in one notification. Queue each
            // one separately; fall back to the ordinary text/big-text fields.
            val messages = mutableListOf<Pair<String, Long>>()
            if (Build.VERSION.SDK_INT >= 24) {
                NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
                    ?.messages
                    ?.forEach { msg ->
                        val text = msg.text?.toString()?.trim().orEmpty()
                        if (text.isNotEmpty()) messages.add(text to msg.timestamp)
                    }
            }
            if (messages.isEmpty()) {
                val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?: ex.getCharSequence(Notification.EXTRA_TEXT))
                    ?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) messages.add(text to sbn.postTime)
            }

            for ((text, timestamp) in messages) {
                if (Regex("^\\d+ (הודעות חדשות|new messages)").containsMatchIn(text)) continue
                val eventId = Net.eventId(
                    "wa", sbn.packageName, sbn.key ?: "", title, text, timestamp.toString()
                )
                // a voice message: the app finds the recording and sends it itself (VoiceNotes)
                if (VoiceNotes.handle(this, intake, eventId, title, text, timestamp)) { lastSent = title; continue }
                val body = JSONObject()
                    .put("sender", title)
                    .put("text", text)
                    .put("source", "whatsapp-notification")
                    .put("receivedAt", timestamp)
                    .toString()
                if (Net.postJson(this, intake, body, eventId)) lastSent = title
            }
        } catch (_: Exception) {
        }
    }
}
