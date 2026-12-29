package com.oferhed.crmnew

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Calls the user chose to record (he presses record himself in the phone app; nothing is recorded
 * automatically). The user picks the call-recordings folder once (on Samsung usually
 * Recordings/Call), and the app reads only new recordings from there. Gemini writes a short summary,
 * which goes in like any other message, as "📞 שיחה מוקלטת", to the person's ticket: an open ticket
 * of that name or number joins at once; anyone else goes through the usual quiet time and check.
 * Family and friends are skipped. The recording itself stays where it is, on the phone.
 */
object CallRecs {
    private fun p(c: Context) = c.getSharedPreferences("crmnew_callrec", Context.MODE_PRIVATE)
    @Volatile private var lastScan = 0L
    @Volatile var lastNote = ""

    fun tree(c: Context): Uri? {
        val u = p(c).getString("tree", null)?.let { Uri.parse(it) } ?: return null
        val granted = c.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri == u }
        return if (granted) u else null
    }
    fun isOn(c: Context) = tree(c) != null
    fun folderName(c: Context) = tree(c)?.let { try { DocumentsContract.getTreeDocumentId(it).substringAfter(':') } catch (_: Exception) { "" } } ?: ""

    /** Where the folder picker opens: Samsung's call recordings. */
    fun initialUri(): Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Recordings/Call")

    fun set(c: Context, uri: Uri) {
        c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // only recordings from now on: older calls are not brought in
        p(c).edit().putString("tree", uri.toString()).putLong("since", System.currentTimeMillis()).apply()
    }

    fun clear(c: Context) {
        tree(c)?.let { try { c.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {} }
        p(c).edit().remove("tree").apply()
    }

    private val PREFIX = Regex("^(call recording|recording|הקלטת שיחה|שיחה מוקלטת|הקלטה)\\s*", RegexOption.IGNORE_CASE)
    private val STAMP = Regex("[_ -](\\d{8}|\\d{6})[_ -](\\d{6})$")

    /** "Call recording רונית לוי_241226_100512" -> name/number and time. */
    fun parse(fileName: String, modified: Long): Pair<String, Long> {
        var base = fileName.substringBeforeLast('.')
        var at = modified
        STAMP.find(base)?.let { m ->
            val fmt = if (m.groupValues[1].length == 8) "yyyyMMddHHmmss" else "yyMMddHHmmss"
            try { at = SimpleDateFormat(fmt, Locale.US).parse(m.groupValues[1] + m.groupValues[2])!!.time } catch (_: Exception) {}
            base = base.substring(0, m.range.first)
        }
        return PREFIX.replace(base, "").trim().trim('_', '-', ' ') to at
    }

    /** Looks for new recordings; at most every 2 minutes. Runs off the main thread. */
    fun scan(c: Context, force: Boolean = false) {
        if (!force && System.currentTimeMillis() - lastScan < 120_000) return
        lastScan = System.currentTimeMillis()
        val t = tree(c) ?: return
        Thread { try { scanNow(c, t) } catch (_: Exception) {} }.start()
    }

    @Synchronized private fun scanNow(c: Context, t: Uri) {
        val since = p(c).getLong("since", System.currentTimeMillis())
        val done = (p(c).getStringSet("done", emptySet()) ?: emptySet()).toMutableSet()
        val root = DocumentsContract.getTreeDocumentId(t)
        val found = ArrayList<Triple<String, String, Long>>()
        val dirs = ArrayList<String>()
        fun look(parent: String, sub: Boolean) {
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(t, parent)
            c.contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getString(0) ?: continue; val name = cur.getString(1) ?: continue
                    val mime = cur.getString(2) ?: ""; val mod = cur.getLong(3)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) { if (!sub) dirs.add(id); continue }
                    if (!(mime.startsWith("audio") || Regex("\\.(m4a|amr|3gp|mp3|aac|wav|ogg)$", RegexOption.IGNORE_CASE).containsMatchIn(name))) continue
                    if (mod < since || id in done) continue
                    if (System.currentTimeMillis() - mod < 20_000) continue // still being written
                    found.add(Triple(id, name, mod))
                }
            }
        }
        look(root, false)
        // recordings can sit one folder down (for example "Recordings" picked instead of "Recordings/Call")
        for (d in dirs.take(10)) try { look(d, true) } catch (_: Exception) {}
        // no connection to the requests right now: try again on the next scan, nothing is marked as done
        if (found.isNotEmpty() && Fs.index(c).isEmpty()) return
        for ((id, name, mod) in found.sortedBy { it.third }) {
            // marked as done only when it is; a recording that fails three times is not tried again
            fun finished() { done.add(id); p(c).edit().putStringSet("done", done.toList().takeLast(500).toSet()).remove("try_$id").apply() }
            val tries = p(c).getInt("try_$id", 0)
            if (tries >= 3) { finished(); continue }
            p(c).edit().putInt("try_$id", tries + 1).commit()
            val (who, at) = parse(name, mod)
            if (who.isBlank() || Filter.isFamily(c, who)) { finished(); continue }
            val digits = who.filter { it.isDigit() }
            // a recorded call joins only an open ticket of that person; it never opens a new one
            val ticket = openTicket(c, who, if (digits.length >= 9) digits else "")
            if (ticket == null) { lastNote = "שיחה מוקלטת עם $who: אין לו פנייה פתוחה, לא נקלטה"; finished(); continue }
            val doc = DocumentsContract.buildDocumentUriUsingTree(t, id)
            val len = try { MediaMetadataRetriever().run { setDataSource(c, doc); val ms = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0; release(); ms } } catch (_: Exception) { 0L }
            // the call is in its ticket at once; the summary and the words take their place in the same message when Gemini wrote them
            val head = "📞 שיחה מוקלטת" + (if (len > 0) String.format(Locale.US, " · %d:%02d דק'", len / 60000, (len / 1000) % 60) else "")
            val text = "$head\n${Later.WAITS}\n[הקלטה] $doc"
            Fs.enqueue(c, listOf(Fs.item(ticket.name, text, "callrec", at, ticket.id))); Fs.flush(c)
            Later.add(c, "call", ticket.name, text, "callrec", at, doc, mimeOf(name), head, tried = false)
            finished()
            lastNote = "שיחה מוקלטת עם $who נקלטה"
        }
    }

    /**
     * The open ticket of the person on the recording: the same phone number (the number in the
     * file name, or the number saved in the contacts under that name), the same name, or, when exactly one open ticket fits,
     * a name that holds the other (for example a title added after the name in WhatsApp).
     */
    private fun openTicket(c: Context, who: String, digits: String): Fs.Idx? {
        val idx = Fs.index(c)
        Fs.openTicketOf(c, who, digits)?.let { return it }
        fun norm(s: String) = WaListener.clean(s).filter { it.isLetterOrDigit() }.lowercase()
        val w = norm(who)
        if (w.length < 4) return null
        val open = idx.values.filter { it.status != "closed" }.distinctBy { it.id }
        val near = open.filter { val n = norm(it.name); n.length >= 4 && (n.contains(w) || w.contains(n)) }
        return near.singleOrNull()
    }

    const val SCRIPT = "[תמלול]"
    const val NONE = "(הסיכום לא נוצר, ההקלטה נשמרה בטלפון)"

    fun mimeOf(name: String) = when (name.substringAfterLast('.').lowercase()) { "amr" -> "audio/amr"; "3gp" -> "audio/3gpp"; "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"; "ogg" -> "audio/ogg"; "aac" -> "audio/aac"; else -> "audio/mp4" }

    /** The message of a call that was written out. */
    fun full(head: String, s: Ai.Call, uri: Uri) = head + "\n" + (if (s.line.isNotEmpty()) "בקצרה: ${s.line}\n" else "") + "סיכום: ${s.summary}" +
        (if (s.transcript.isNotEmpty()) "\n$SCRIPT\n${s.transcript}" else "") + "\n[הקלטה] $uri"

    /** The user's own summary, in place of the one that was written. The short line is taken from it, and the words stay. */
    fun mended(text: String, summary: String): String {
        val b = brief(text)
        return b.lineSequence().first() + "\nסיכום: " + summary.trim() + text.substring(b.length)
    }

    /** The words are here and the summary is still to come; a summary from before stays until there is a new one. */
    fun words(head: String, old: String, words: String, uri: Uri): String {
        val b = brief(old)
        return (if ("סיכום: " in b) b else head + "\n" + Later.SUMMARY) + "\n$SCRIPT\n$words\n[הקלטה] $uri"
    }

    /** A recorded call's message without its transcript and the recording's address. */
    fun brief(text: String) = text.substringBefore("\n$SCRIPT").substringBefore("\n[הקלטה]")

    /** What was said on the call, or "" when it was not written out. */
    fun transcript(text: String) = if ("\n$SCRIPT\n" in text) text.substringAfter("\n$SCRIPT\n").substringBefore("\n[הקלטה]").trim() else ""

    /** The journal's one line of a recorded call. Older recordings have only a summary: its first sentence is taken. */
    fun line(text: String): String {
        val b = brief(text)
        val len = Regex("(\\d+:\\d{2} דק')").find(b.lineSequence().first())?.value
        val short = Regex("(?m)^בקצרה: (.+)$").find(b)?.groupValues?.get(1)
            ?: b.substringAfter("סיכום: ", "").trim().replace('\n', ' ').let { x -> Regex("^.{15,}?[.!?](?=\\s|$)").find(x)?.value ?: x.take(160) }
        return "שיחה מוקלטת" + (if (len != null) ", $len" else "") + (if (short.isNotBlank()) ". $short" else if (Later.WAITS in b) " (מחכה לתמלול)" else if (Later.SUMMARY in b) " (תומללה, הסיכום בדרך)" else " (בלי סיכום)")
    }

    /** Splits a message text into what to show and the recording's address, if any. */
    fun split(text: String): Pair<String, Uri?> {
        val m = Regex("\\n\\[הקלטה\\] (content://\\S+)\\s*$").find(text) ?: return text to null
        return text.substring(0, m.range.first) to Uri.parse(m.groupValues[1])
    }

    fun play(a: android.app.Activity, uri: Uri) {
        try {
            a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) {
            android.widget.Toast.makeText(a, "ההקלטה לא נפתחה. אולי היא נמחקה מהטלפון.", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
