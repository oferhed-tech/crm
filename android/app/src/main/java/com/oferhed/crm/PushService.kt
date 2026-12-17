package com.oferhed.crm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.net.Uri
import android.os.IBinder
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Replaces the MacroDroid "Open Crm" webhook: keeps a live connection to the secret push channel.
 * When the CRM script (voice command, Claude / Duet) sends a link - whatsapp://, tel:, waze://, mailto: -
 * the phone opens it at once.
 */
class PushService : Service() {

    companion object {
        private const val CH = "crm_service"
        @Volatile private var running = false

        fun start(c: Context) {
            if (Config.topic(c).isBlank() && CalendarSync.selected(c).isEmpty()) return
            val i = Intent(c, PushService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
    }

    @Volatile private var stop = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Net.flush(this)
        startAsForeground()
        if (!running) {
            running = true
            stop = false
            worker = Thread { loop() }.also { it.start() }
            // meetings from the phone calendar (work Outlook) every 3 hours
            Thread {
                while (!stop) {
                    CalendarSync.sync(applicationContext)
                    sleep(3 * 60 * 60 * 1000L)
                }
            }.start()
        }
        return START_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH, "CRM פעיל", NotificationManager.IMPORTANCE_MIN))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = Notification.Builder(this, CH)
            .setContentTitle("CRM עוזר פעיל")
            .setContentText("מוכן לפתוח וואטסאפ, חיוג, ניווט ומייל")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(1, n)
    }

    private fun loop() {
        var since = (System.currentTimeMillis() / 1000).toString()
        var backoff = 2000L
        while (!stop) {
            val topic = Config.topic(this)
            if (topic.isBlank()) { sleep(30000); continue }
            try {
                val con = URL("${Config.PUSH_SERVER}/${Uri.encode(topic)}/json?since=${Uri.encode(since)}").openConnection() as HttpURLConnection
                con.connectTimeout = 20000
                con.readTimeout = 90000 // ntfy sends a keepalive every 45 s
                BufferedReader(InputStreamReader(con.inputStream, Charsets.UTF_8)).use { r ->
                    backoff = 2000L
                    while (!stop) {
                        val line = r.readLine() ?: break
                        if (line.isBlank()) continue
                        val j = JSONObject(line)
                        if (j.optString("event") != "message") continue
                        since = j.optString("id", since)
                        val msg = j.optString("message").trim()
                        if (msg.isNotEmpty() && Opener.isAllowed(msg)) Opener.open(applicationContext, msg)
                    }
                }
                con.disconnect()
            } catch (e: Exception) {
                sleep(backoff)
                backoff = (backoff * 2).coerceAtMost(60000L)
            }
        }
    }

    private fun sleep(ms: Long) = try { Thread.sleep(ms) } catch (_: InterruptedException) {}

    override fun onDestroy() {
        stop = true
        running = false
        worker?.interrupt()
        super.onDestroy()
    }
}
