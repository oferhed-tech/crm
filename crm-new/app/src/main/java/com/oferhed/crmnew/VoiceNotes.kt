package com.oferhed.crmnew

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Voice messages from residents.
 *
 * The WhatsApp notification only says "voice message (0:13)", without the recording.
 * The user gives the app read access to WhatsApp's voice-notes folder only (one-time, through the
 * phone's folder picker), not to the whole phone. When a voice-message notification arrives,
 * the app looks in that folder for a new recording with the same length, Gemini writes it out,
 * and the text goes through the usual filter like any other message.
 *
 * The message itself is saved at once. If no recording matches, or more than one does, nothing is guessed:
 * it stays without its words, and waits for the user in "לא ברור" (or in the person's open ticket).
 */
object VoiceNotes {
    private const val PREFS = "crmnew_voice"
    private const val KEY_TREES = "trees"
    private const val KEY_USED = "used"
    private const val KEY_DONE = "done"            // voice messages already handled (sender|time), so a repeated notification adds nothing
    private const val MAX_USED = 300
    private const val MAX_BYTES = 3_000_000L        // about 20 minutes of WhatsApp voice
    private const val WAIT_MS = 3 * 60_000L          // how long to wait for the recording to appear (each minute, up to 3)
    private const val LOOK_BACK_MS = 3 * 60_000L     // recordings saved shortly before the notification count too

    /** What is looked for now, and how long it is. */
    private val pending = ConcurrentHashMap<String, Int>()
    // several at once, so one recording that does not come does not hold the others
    private val worker = Executors.newFixedThreadPool(3)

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

    /** Length in seconds written in a voice-message notification, e.g. "🎤 נשלחה הודעה קולית (0:13)" -> 13. */
    fun seconds(text: String): Int? = Words.voiceSeconds(text)

    fun head(sec: Int?) = if (sec == null) "🎤 הודעה קולית" else "🎤 הודעה קולית (${sec / 60}:${"%02d".format(sec % 60)})"

    // ---------- where the recording of a message is ----------

    /** Kept on this phone only, so a message can be written out again. */
    @Synchronized fun keep(c: Context, id: String, uri: Uri) {
        val a = try { org.json.JSONArray(p(c).getString("where", "[]")) } catch (_: Exception) { org.json.JSONArray() }
        val l = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("i") != id }.takeLast(1500) + org.json.JSONObject().put("i", id).put("u", uri.toString())
        p(c).edit().putString("where", org.json.JSONArray(l).toString()).commit()
    }

    /** The recording of a message: the one that was kept, or the only one of its time and length. Else null, and why. */
    fun locate(c: Context, id: String, text: String, at: Long): Pair<Uri?, String> {
        val a = try { org.json.JSONArray(p(c).getString("where", "[]")) } catch (_: Exception) { org.json.JSONArray() }
        (0 until a.length()).map { a.getJSONObject(it) }.lastOrNull { it.optString("i") == id }?.let { return Uri.parse(it.getString("u")) to "" }
        val sec = seconds(text) ?: return null to "לא ידוע אורך ההקלטה"
        val t = trees(c)
        if (t.isEmpty()) return null to NO_FOLDER
        val near = try { t.flatMap { recent(c, it, at - LOOK_BACK_MS, 60) } } catch (_: Exception) { return null to "התיקייה של ההודעות הקוליות לא נפתחה" }
        val same = near.filter { it.modified <= at + 15 * 60_000L && it.size in 1..MAX_BYTES }.filter { r -> lengthMs(c, r.uri)?.let { abs(it / 1000.0 - sec) <= 1.2 } == true }
        return when (same.size) { 1 -> same[0].uri to ""; 0 -> null to "ההקלטה לא נמצאה בטלפון"; else -> null to "יש כמה הקלטות באותו זמן ובאותו אורך, ולא ברור איזו מהן" }
    }

    /**
     * Called for every new WhatsApp message. Returns true when this is a voice message that the app
     * handles itself: it finds the recording, writes it out, and passes the words on ("" when there are none).
     * [first] runs before that, on the caller's thread: the message is saved at once, without its words.
     */
    const val NO_FOLDER = "צריך לבחור את תיקיית ההודעות הקוליות של וואטסאפ, בהגדרות"

    fun handle(c: Context, sender: String, text: String, pkg: String, timestamp: Long, first: () -> Unit, then: (String) -> Unit): Boolean {
        if (!Words.voiceNoWords(text)) return false
        val ctx = c.applicationContext
        val id = Later.idOf(sender, text, pkg, timestamp)
        val sec = seconds(text) ?: run { Later.tell(ctx, id, "לא תומלל: לא ידוע אורך ההקלטה"); return false }
        val trees = trees(ctx)
        if (trees.isEmpty()) { Later.tell(ctx, id, "לא תומלל: $NO_FOLDER"); return false }
        val key = "$sender|$timestamp"
        // WhatsApp posts the chat's notification again with every new message: a voice message already
        // handled is not looked for again, and no copy without the words goes in
        if (key in (p(ctx).getStringSet(KEY_DONE, emptySet()) ?: emptySet())) return true
        if (pending.putIfAbsent(key, sec) != null) return true
        first()
        worker.execute {
            var out = ""
            try {
                val audio = find(ctx, trees, sec, timestamp)
                if (audio.uri == null || audio.bytes == null) Later.tell(ctx, id, "לא תומלל: ${audio.why}")
                else {
                    val head = head(sec)
                    keep(ctx, id, audio.uri)
                    val tmp = java.io.File(ctx.cacheDir, "voice_${Fs.sha(key)}.bin")
                    val h = try { tmp.writeBytes(audio.bytes); Ai.transcribe(ctx, tmp, "audio/ogg") } finally { tmp.delete() }
                    if (h.words != null) { out = "$head: ${h.words}"; keep(ctx, Later.idOf(sender, out, pkg, timestamp), audio.uri) }
                    // Gemini is busy: the message goes on without its words, and they join it later
                    else Later.add(ctx, "voice", sender, text, pkg, timestamp, audio.uri, "audio/ogg", head, tried = true, why = h.why)
                }
            } catch (_: Exception) { Later.tell(ctx, id, "לא תומלל: התיקייה של ההודעות הקוליות לא נפתחה") }
            done(ctx, key)
            pending.remove(key)
            try { then(out) } catch (_: Exception) {}
        }
        return true
    }

    private data class Rec(val uri: Uri, val id: String, val modified: Long, val size: Long)

    private class Found(val uri: Uri?, val bytes: ByteArray?, val why: String = "")

    private fun find(c: Context, trees: List<Uri>, sec: Int, timestamp: Long): Found {
        val start = System.currentTimeMillis()
        val since = minOf(timestamp, start) - LOOK_BACK_MS
        val used = (p(c).getStringSet(KEY_USED, emptySet()) ?: emptySet())
        while (System.currentTimeMillis() - start < WAIT_MS) {
            val recent = trees.flatMap { recent(c, it, since) }.filter { it.id !in used && it.size in 1..MAX_BYTES }
            val withLength = recent.map { it to lengthMs(c, it.uri) }
            val same = withLength.filter { (_, ms) -> ms != null && abs(ms / 1000.0 - sec) <= 1.2 }.map { it.first }
            val pick: Rec? = when {
                // two messages of the same length, or two such recordings: don't guess
                same.size > 1 -> return Found(null, null, "יש כמה הקלטות באותו זמן ובאותו אורך, ולא ברור איזו מהן")
                same.size == 1 -> same[0].takeIf { pending.values.count { abs(it - sec) <= 1 } == 1 }
                // the phone could not read any length: accept only a single new recording with a single waiting voice message
                recent.size == 1 && withLength[0].second == null && pending.size == 1 -> recent[0]
                else -> null
            }
            if (pick != null && stable(c, pick)) {
                val bytes = c.contentResolver.openInputStream(pick.uri)?.use { it.readBytes() } ?: return Found(null, null, "ההקלטה לא נפתחה")
                remember(c, pick.id)
                return Found(pick.uri, bytes)
            }
            // the first minute: a look every few seconds; then once a minute, up to 3 minutes
            Thread.sleep(if (System.currentTimeMillis() - start < 60_000) 3_000 else 60_000)
        }
        return Found(null, null, "ההקלטה לא נמצאה בטלפון")
    }

    /** The recording is complete when its size stops changing. */
    private fun stable(c: Context, r: Rec): Boolean {
        Thread.sleep(1_000)
        val again = size(c, r.uri)
        return again != null && again == r.size
    }

    @Synchronized
    private fun done(c: Context, key: String) {
        val all = (p(c).getStringSet(KEY_DONE, emptySet()) ?: emptySet()).toMutableList()
        all.add(key)
        while (all.size > MAX_USED) all.removeAt(0)
        p(c).edit().putStringSet(KEY_DONE, all.toSet()).apply()
    }

    @Synchronized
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
    private fun recent(c: Context, tree: Uri, since: Long, weeks: Int = 3): List<Rec> {
        val out = mutableListOf<Rec>()
        val dirs = mutableListOf<Pair<String, String>>()   // name, id
        children(c, tree, DocumentsContract.getTreeDocumentId(tree)) { id, name, mime, modified, size ->
            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) dirs.add(name to id)
            else if (isAudio(name, mime) && modified >= since) out.add(Rec(DocumentsContract.buildDocumentUriUsingTree(tree, id), id, modified, size))
        }
        var over = false   // the weeks before this one are older than what is looked for
        dirs.filter { !it.first.equals("Sent", true) && !it.first.equals("Private", true) }
            .sortedByDescending { it.first }
            .take(weeks)
            .forEach { (_, dirId) ->
                if (over) return@forEach
                var newest = 0L; var any = false
                children(c, tree, dirId) { id, name, mime, modified, size ->
                    if (mime != DocumentsContract.Document.MIME_TYPE_DIR) { any = true; newest = maxOf(newest, modified) }
                    if (mime != DocumentsContract.Document.MIME_TYPE_DIR && isAudio(name, mime) && modified >= since)
                        out.add(Rec(DocumentsContract.buildDocumentUriUsingTree(tree, id), id, modified, size))
                }
                if (any && newest < since) over = true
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
