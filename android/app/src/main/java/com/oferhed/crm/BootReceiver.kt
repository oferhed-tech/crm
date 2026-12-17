package com.oferhed.crm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts listening for commands again after the phone restarts or the app updates. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        try { PushService.start(c) } catch (_: Exception) {}
    }
}
