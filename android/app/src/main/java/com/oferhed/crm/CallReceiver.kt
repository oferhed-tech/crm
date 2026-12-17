package com.oferhed.crm

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Replaces the MacroDroid "Crm 2" macro: a call that rang and was not answered goes to the CRM as
 * {"sender": "<contact name or number>", "text": "📞 שיחה שלא נענתה <number>"} - exactly like the macro.
 */
class CallReceiver : BroadcastReceiver() {

    companion object {
        private var lastState = TelephonyManager.EXTRA_STATE_IDLE
        private var ringing = false
        private var answered = false
        private var number: String? = null

        fun enabled(c: Context) = c.getSharedPreferences("crm_config", Context.MODE_PRIVATE).getBoolean("missedCalls", false)
        fun setEnabled(c: Context, on: Boolean) = c.getSharedPreferences("crm_config", Context.MODE_PRIVATE).edit().putBoolean("missedCalls", on).apply()
    }

    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        if (!enabled(c) || !Config.intakeOn(c)) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)?.takeIf { it.isNotBlank() }?.let { number = it }
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> { ringing = true; answered = false }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> { if (ringing) answered = true }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                if (ringing && !answered && lastState == TelephonyManager.EXTRA_STATE_RINGING) {
                    val num = number ?: ""
                    if (num.isNotBlank()) send(c, num)
                }
                ringing = false; answered = false; number = null
            }
        }
        lastState = state
    }

    private fun send(c: Context, num: String) {
        val intake = Config.intake(c)
        if (intake.isBlank()) return
        val name = contactName(c, num) ?: num
        val now = System.currentTimeMillis()
        val eventId = Net.eventId("missed-call", num, (now / 60_000L).toString())
        val body = JSONObject()
            .put("sender", name)
            .put("text", "📞 שיחה שלא נענתה $num")
            .put("source", "missed-call")
            .put("receivedAt", now)
            .toString()
        Net.postJson(c, intake, body, eventId)
    }

    private fun contactName(c: Context, num: String): String? {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num))
            c.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        } catch (e: Exception) { null }
    }
}
