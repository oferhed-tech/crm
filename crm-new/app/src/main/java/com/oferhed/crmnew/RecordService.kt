package com.oferhed.crmnew

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

/**
 * Records a meeting, even with the screen off. When the user stops it, Gemini writes a protocol,
 * which is saved as a file in the phone's Documents folder ("המוקד שלי/פרוטוקולים"), not in the
 * app. A notification "הפרוטוקול נשמר" opens the file. If no protocol can be made, the recording
 * itself is saved instead, so nothing is lost.
 */
class RecordService : Service() {
    companion object {
        private const val CH = "crm_record"
        private const val NID = 7301
        /** The meeting being recorded now ("" = none). */
        @Volatile var recording = ""; private set
        @Volatile var processing = ""; private set

        fun start(c: Context, key: String, title: String, stamp: String, ticket: String) {
            val i = Intent(c, RecordService::class.java).putExtra("key", key).putExtra("title", title).putExtra("stamp", stamp).putExtra("ticket", ticket)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
        fun stop(c: Context) { c.startService(Intent(c, RecordService::class.java).setAction("stop")) }
    }

    private var rec: MediaRecorder? = null
    private var file: File? = null
    private var title = ""; private var stamp = ""; private var ticket = ""

    override fun onBind(i: Intent?): IBinder? = null

    private fun channel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH) == null) nm.createNotificationChannel(NotificationChannel(CH, "הקלטת פגישות", NotificationManager.IMPORTANCE_LOW))
    }

    private fun note(text: String, stopButton: Boolean): Notification {
        channel()
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java).putExtra("tab", "meetings").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_app).setContentTitle(text).setContentText(title)
            .setOngoing(true).setContentIntent(open)
        if (stopButton) {
            val stop = PendingIntent.getService(this, 2, Intent(this, RecordService::class.java).setAction("stop"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(null, "סיום הקלטה", stop).build())
        }
        return b.build()
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == "stop") { finishRecording(); return START_NOT_STICKY }
        if (recording.isNotEmpty() || i == null) return START_NOT_STICKY
        title = i.getStringExtra("title") ?: "פגישה"; stamp = i.getStringExtra("stamp") ?: ""; ticket = i.getStringExtra("ticket") ?: ""
        val n = note("מקליט פגישה", true)
        if (Build.VERSION.SDK_INT >= 30) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(NID, n)
        try {
            val dir = File(cacheDir, "rec").apply { mkdirs() }
            dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 7L * 24 * 3600_000 }?.forEach { it.delete() }
            val f = File(dir, "meeting-${System.currentTimeMillis()}.m4a")
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1); r.setAudioSamplingRate(16_000); r.setAudioEncodingBitRate(32_000)
            r.setOutputFile(f.absolutePath)
            r.prepare(); r.start()
            rec = r; file = f; recording = i.getStringExtra("key") ?: "x"
        } catch (e: Exception) {
            recording = ""
            Notify.show(this, "ההקלטה לא התחילה", "המיקרופון לא זמין כרגע", NID + 1)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun finishRecording() {
        val r = rec ?: run { stopSelf(); return }
        try { r.stop() } catch (_: Exception) {}
        try { r.release() } catch (_: Exception) {}
        rec = null
        processing = recording; recording = ""
        val f = file
        getSystemService(NotificationManager::class.java)?.notify(NID, note("מכין פרוטוקול...", false))
        Thread {
            try {
                if (f != null && f.exists()) {
                    val text = Ai.protocol(this, f, "audio/mp4", title, stamp)
                    if (text != null) {
                        val uri = Protocols.saveText(this, title, stamp, text)
                        if (uri != null) {
                            done("הפרוטוקול נשמר", "$title · $stamp", uri, "text/plain")
                            if (ticket.isNotEmpty()) Fs.addNote(this, ticket, "📝 פרוטוקול הפגישה \"$title\" ($stamp) נשמר בטלפון, בתיקייה Documents/המוקד שלי/פרוטוקולים")
                            f.delete()
                        } else fail(f)
                    } else fail(f)
                }
            } catch (e: Exception) { if (f != null) fail(f) }
            processing = ""
            stopForeground(true); stopSelf()
        }.start()
    }

    private fun fail(f: File) {
        val uri = Protocols.saveAudio(this, title, stamp, f)
        done("הפרוטוקול לא נוצר", if (uri != null) "ההקלטה נשמרה בתיקייה המוקד שלי/הקלטות" else "בדוק את מפתח Gemini בהגדרות", uri, "audio/mp4")
        if (uri != null) f.delete()
    }

    private fun done(head: String, body: String, uri: Uri?, mime: String) {
        try {
            Notify.channelFor(this)
            val n = Notification.Builder(this, Notify.CH).setSmallIcon(R.drawable.ic_app).setContentTitle(head).setContentText(body).setAutoCancel(true)
            if (uri != null) {
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                n.setContentIntent(PendingIntent.getActivity(this, (head + body).hashCode(), view, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            }
            getSystemService(NotificationManager::class.java)?.notify((head + body).hashCode(), n.build())
        } catch (_: Exception) {}
    }
}

/** Files that the app saves for the user in the phone's Documents folder. */
object Protocols {
    const val FOLDER = "המוקד שלי"
    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), " ").trim().take(80)

    private fun save(c: Context, sub: String, name: String, mime: String, bytes: ByteArray): Uri? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/$FOLDER/$sub")
            }
            val uri = c.contentResolver.insert(MediaStore.Files.getContentUri("external"), v)
            if (uri != null) c.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            uri
        } else {
            val dir = File(c.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "$FOLDER/$sub").apply { mkdirs() }
            val f = File(dir, name); f.writeBytes(bytes)
            FileProvider.getUriForFile(c, c.packageName + ".files", f)
        }
    } catch (e: Exception) { null }

    fun saveText(c: Context, title: String, stamp: String, text: String): Uri? {
        val body = "\uFEFF" + title + "\n" + stamp + "\n\n" + text + "\n"
        return save(c, "פרוטוקולים", safe("$title - ${stamp.replace("/", "-").replace(":", "-")}") + ".txt", "text/plain", body.toByteArray(Charsets.UTF_8))
    }

    fun saveAudio(c: Context, title: String, stamp: String, f: File): Uri? =
        save(c, "הקלטות", safe("$title - ${stamp.replace("/", "-").replace(":", "-")}") + ".m4a", "audio/mp4", f.readBytes())
}
