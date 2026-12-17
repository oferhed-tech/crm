package com.oferhed.crm

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject

/**
 * Replaces the MacroDroid intake macro: every new WhatsApp (Business) message notification
 * is sent to the intake script in the same shape MacroDroid used: {"sender": title, "text": text}.
 * The script itself still filters groups, reactions, personal contacts etc.
 */
class NotifListener : NotificationListenerService() {

    companion object {
        private val recent = LinkedHashMap<String, Long>()
        private const val DEDUPE_MS = 10 * 60 * 1000L
        @Volatile var lastSent: String = ""

        fun packages(c: android.content.Context): Set<String> {
            val s = c.getSharedPreferences("crm_config", MODE_PRIVATE).getString("pkgs", null)
            return (s ?: "com.whatsapp.w4b").split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        }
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
            val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: return
            if (title.isEmpty() || text.isEmpty()) return
            // WhatsApp's own summary lines ("3 new messages", "WhatsApp Business")
            if (title == "WhatsApp" || title == "WhatsApp Business") return
            if (Regex("^\\d+ (הודעות חדשות|new messages)").containsMatchIn(text)) return

            val key = "$title|$text"
            val now = System.currentTimeMillis()
            synchronized(recent) {
                recent.entries.removeAll { now - it.value > DEDUPE_MS }
                if (recent.containsKey(key)) return
                recent[key] = now
            }
            val body = JSONObject().put("sender", title).put("text", text).toString()
            Net.postJson(intake, body) { ok -> if (ok) lastSent = title }
        } catch (_: Exception) {
        }
    }
}
