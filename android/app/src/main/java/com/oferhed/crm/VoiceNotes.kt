package com.oferhed.crm

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Voice messages from residents (22/12/2026).
 *
 * The WhatsApp notification only says "voice message (0:13)", without the recording.
 * Ofer gives the app read access to WhatsApp's voice-notes folder only (one-time, through the
 * phone's folder picker) - not to the whole phone. When a voice-message notification arrives,
 * the app looks in that folder for a new recording with the same length (0:13), and sends it
 * with the notification to the intake script, which transcribes it and handles the text like
 * any other message (merge into the open ticket, category, draft reply).
 *
 * If no recording matches, or more than one does, nothing is guessed: the notification goes
 * to the CRM exactly as before, without audio.
 */
object VoiceNotes {
    private const val PREFS = "crm_voice"
    private const val KEY_TREES = "trees"
    private const val KEY_USED = "used"
    private const val MAX_USED = 300
    private const val MAX_BYTES = 3_000_000L        // about 20 minutes of WhatsApp voice
    private const val WAIT_MS = 45_000L              // how long to wait for the recording to appear
    private const val LOOK_BACK_MS = 3 * 60_000L     // recordings saved shortly before the notification count too

    private val VOICE = Regex("(?:הודעה קולית|voice message|הקלטה)[^()]*\\((\\d{1,2}):(\\d{2})\\)", RegexOption.IGNORE_CASE)
    private val pending: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val worker = Executors.newSingleThreadExecutor()

    private fun p(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /* ---------- folder access ---------- */

    fun trees(c: Context): List<Uri> {
        val granted = c.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()
        return (p(c).getStringSet(KEY_TREES, emptySet()) ?: emptySet())
            .map { Uri.parse(it) }
            .filter { it in granted }
    }

    fun isOn(c: Context) = trees(c).isNotEmpty()

    /** Folder names the user picked, for the setup screen. */
    fun folderNames(c: Context): String = trees(c).joinToString(", ") {
        DocumentsContract.getTreeDocumentId(it).substringAfterLast('/')
    }

    /** Saves a folder picked in the phone's folder picker. Returns false if it is not a voice-notes folder. */
    fun add(c: Context, uri: Uri): Boolean {
        val id = try { DocumentsContract.getTreeDocumentId(uri) } catch (_: Exception) { return false }
        if (!id.contains("Voice Notes", ignoreCase = true)) return false
        c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val set = (p(c).getStringSet(KEY_TREES, emptySet()) ?: emptySet()).toMutableSet()
        set.add(uri.toString())
        p(c).edit().putStringSet(KEY_TREES, set).apply()
        return true
    }

    fun clear(c: Context) {
        trees(c).forEach {
            try { c.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        }
        p(c).edit().remove(KEY_TREES).apply()
    }

    /** Where the folder picker opens: WhatsApp Business by default, regular WhatsApp if asked. */
    fun initialUri(business: Boolean): Uri {
        val path = if (business)
            "primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes"
        else
            "primary:Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes"
        return DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", path)
    }

    /* ---------- matching a notification to a recording ---------- */

    /** Length in seconds written in a voice-message notification, e.g. "🎤 הודעה קולית (0:13)" -> 13. */
    fun seconds(text: String): Int? {
        val m = VOICE.find(text) ?: return null
        return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
    }

    /**
     * Called for every new WhatsApp message. Returns true when this is a voice message and the
     * app will send it itself (with the recording, or as plain text if none matches).
     */
    fun handle(c: Context, intake: String, eventId: String, sender: String, text: String, timestamp: Long): Boolean {
        val sec = seconds(text) ?: return false
        val ctx = c.applicationContext
        val trees = trees(ctx)
        if (trees.isEmpty()) return false
        if (Net.isKnown(ctx, eventId)) return true          // already sent before (notification shown again)
        if (!pending.add(eventId)) return true               // already being looked for
        worker.execute {
            var audio: ByteArray? = null
            try { audio = find(ctx, trees, sec, timestamp) } catch (_: Exception) {}
            val body = JSONObject()
                .put("sender", sender)
                .put("text", text)
                .put("source", if (audio != null) "whatsapp-voice" else "whatsapp-notification")
                .put("receivedAt", timestamp)
            if (audio != null) {
                body.put("audio", Base64.encodeToString(audio, Base64.NO_WRAP))
                    .put("audioMime", "audio/ogg")
                    .put("durationSec", sec)
            }
            Net.postJson(ctx, intake, body.toString(), eventId)
            pending.remove(eventId)
        }
        return true
    }

    private data class Rec(val uri: Uri, val id: String, val modified: Long, val size: Long)

    private fun find(c: Context, trees: List<Uri>, sec: Int, timestamp: Long): ByteArray? {
        val start = System.currentTimeMillis()
        val since = minOf(timestamp, start) - LOOK_BACK_MS
        val used = (p(c).getStringSet(KEY_USED, emptySet()) ?: emptySet())
        while (System.currentTimeMillis() - start < WAIT_MS) {
            val recent = trees.flatMap { recent(c, it, since) }.filter { it.id !in used && it.size in 1..MAX_BYTES }
            val withLength = recent.map { it to lengthMs(c, it.uri) }
            val same = withLength.filter { (_, ms) -> ms != null && abs(ms / 1000.0 - sec) <= 1.2 }.map { it.first }
            val pick: Rec? = when {
                same.size == 1 -> same[0]
                same.size > 1 -> return null                                   // two recordings of the same length: don't guess
                // the phone could not read any length: accept only a single new recording with a single waiting voice message
                recent.size == 1 && withLength[0].second == null && pending.size == 1 -> recent[0]
                else -> null
            }
            if (pick != null && stable(c, pick)) {
                val bytes = c.contentResolver.openInputStream(pick.uri)?.use { it.readBytes() } ?: return null
                remember(c, pick.id)
                return bytes
            }
            Thread.sleep(3_000)
        }
        return null
    }

    /** The recording is complete when its size stops changing. */
    private fun stable(c: Context, r: Rec): Boolean {
        Thread.sleep(1_000)
        val again = size(c, r.uri)
        return again != null && again == r.size
    }

    private fun remember(c: Context, id: String) {
        val used = (p(c).getStringSet(KEY_USED, emptySet()) ?: emptySet()).toMutableList()
        used.add(id)
        while (used.size > MAX_USED) used.removeAt(0)
        p(c).edit().putStringSet(KEY_USED, used.toSet()).apply()
    }

    private val COLS = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        DocumentsContract.Document.COLUMN_SIZE
    )

    /** New recordings in the folder and in its newest week sub-folders (WhatsApp keeps one folder per week). */
    private fun recent(c: Context, tree: Uri, since: Long): List<Rec> {
        val out = mutableListOf<Rec>()
        val dirs = mutableListOf<Pair<String, String>>()   // name, id
        children(c, tree, DocumentsContract.getTreeDocumentId(tree)) { id, name, mime, modified, size ->
            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) dirs.add(name to id)
            else if (isAudio(name, mime) && modified >= since) out.add(Rec(DocumentsContract.buildDocumentUriUsingTree(tree, id), id, modified, size))
        }
        dirs.filter { !it.first.equals("Sent", true) && !it.first.equals("Private", true) }
            .sortedByDescending { it.first }
            .take(3)
            .forEach { (_, dirId) ->
                children(c, tree, dirId) { id, name, mime, modified, size ->
                    if (mime != DocumentsContract.Document.MIME_TYPE_DIR && isAudio(name, mime) && modified >= since)
                        out.add(Rec(DocumentsContract.buildDocumentUriUsingTree(tree, id), id, modified, size))
                }
            }
        return out
    }

    private fun isAudio(name: String, mime: String?) =
        name.endsWith(".opus", true) || name.endsWith(".ogg", true) || (mime ?: "").startsWith("audio/")

    private fun children(c: Context, tree: Uri, parentId: String, each: (String, String, String?, Long, Long) -> Unit) {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        c.contentResolver.query(uri, COLS, null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                each(cur.getString(0) ?: continue, cur.getString(1) ?: "", cur.getString(2),
                    if (cur.isNull(3)) 0L else cur.getLong(3), if (cur.isNull(4)) 0L else cur.getLong(4))
            }
        }
    }

    private fun size(c: Context, uri: Uri): Long? = try {
        c.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
    } catch (_: Exception) { null }

    private fun lengthMs(c: Context, uri: Uri): Long? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(c, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (_: Exception) {
            null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }
}
