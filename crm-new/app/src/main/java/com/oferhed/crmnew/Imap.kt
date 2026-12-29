package com.oferhed.crmnew

import android.content.Context
import com.sun.mail.imap.IMAPFolder
import java.util.Properties
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Folder
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Part
import javax.mail.Session
import javax.mail.Store
import javax.mail.UIDFolder
import javax.mail.internet.ContentType
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMultipart
import javax.mail.internet.MimeUtility

/** A private mailbox read straight from the phone (IMAP): the inbox and the sent mails, from the moment it was connected. Opened for reading only. */
object Imap {
    /** [server] "" = the user types it. */
    class Kind(val type: String, val label: String, val server: String, val help: String, val link: String)
    val KINDS = listOf(
        Kind("gmail", "ג'ימייל נוסף", "imap.gmail.com", "צריך סיסמת אפליקציה של גוגל, לא את הסיסמה הרגילה. היא קיימת רק כשהאימות הדו-שלבי בחשבון פועל.", "https://myaccount.google.com/apppasswords"),
        Kind("yahoo", "יאהו", "imap.mail.yahoo.com", "צריך סיסמת אפליקציה. יוצרים אותה בהגדרות האבטחה של חשבון יאהו.", "https://login.yahoo.com/account/security"),
        Kind("icloud", "iCloud", "imap.mail.me.com", "צריך סיסמה ייעודית לאפליקציה. יוצרים אותה באתר החשבון של אפל, בכניסה ואבטחה.", "https://account.apple.com"),
        Kind("walla", "וואלה", "imap.walla.co.il", "צריך להפעיל קודם גישת IMAP בהגדרות של וואלה מייל, ואז להשתמש בסיסמה של התיבה.", ""),
        Kind("imap", "תיבה פרטית אחרת", "", "צריך את כתובת שרת ה-IMAP של הספק, למשל imap.example.co.il.", ""))
    fun kind(type: String) = KINDS.firstOrNull { it.type == type }

    /** Another port and a plain connection, for the tests only. */
    internal var plainPort = 0

    private fun open(server: String, user: String, pass: String): Store {
        val proto = if (plainPort > 0) "imap" else "imaps"
        val props = Properties().apply {
            for ((k, v) in listOf("connectiontimeout" to "15000", "timeout" to "40000", "writetimeout" to "20000", "peek" to "true", "ssl.checkserveridentity" to "true")) put("mail.$proto.$k", v) }
        try { return Session.getInstance(props).getStore(proto).apply { connect(server, if (plainPort > 0) plainPort else 993, user, pass) } }
        catch (_: AuthenticationFailedException) { throw MailFail("השרת לא קיבל את הכתובת או את הסיסמה") }
        catch (e: MessagingException) { throw MailFail(if (e.cause is java.net.UnknownHostException) "השרת $server לא נמצא, או שאין חיבור לאינטרנט" else "אין חיבור לשרת המייל") }
    }

    private fun sent(s: Store): IMAPFolder? {
        val all = s.defaultFolder.list("*").mapNotNull { it as? IMAPFolder }.filter { it.type and Folder.HOLDS_MESSAGES != 0 }
        return all.firstOrNull { f -> f.attributes.any { it.equals("\\Sent", true) } } ?: all.firstOrNull { it.name.lowercase() in setOf("sent", "sent messages", "sent items", "sent mail", "נשלח", "דואר יוצא", "פריטים שנשלחו", "הודעות שנשלחו") }
    }

    /** The server of a box; the user's own words for "אחרת" are kept beside the box. */
    private fun server(c: Context, b: Profile.Box) = kind(b.type)?.server?.ifEmpty { null } ?: MailBoxes.p(c).getString("server_" + MailBoxes.keyOf(b), "").orEmpty()

    /** Checks the password, marks where each folder ends now, and only then keeps the box. Throws [MailFail]. */
    fun connect(c: Context, b: Profile.Box, server: String, pass: String) {
        val k = MailBoxes.keyOf(b); val e = MailBoxes.p(c).edit()
        val s = open(server, b.address, pass)
        try {
            for ((n, f) in folders(s)) { f.open(Folder.READ_ONLY); e.putLong("uid_${k}_$n", end(f)).putLong("val_${k}_$n", f.uidValidity); f.close(false) }
        } catch (_: MessagingException) { throw MailFail("השרת התחבר, אבל התיבה לא נפתחה לקריאה") } finally { try { s.close() } catch (_: Exception) {} }
        MailBoxes.setSecret(c, b, pass)
        e.putString("server_$k", server).commit()
        MailBoxes.worked(c, k)
    }

    private fun folders(s: Store): List<Pair<String, IMAPFolder>> = listOfNotNull("in" to (s.getFolder("INBOX") as IMAPFolder), sent(s)?.let { "out" to it })
    private fun end(f: IMAPFolder): Long = f.uidNext.takeIf { it > 0 }?.minus(1) ?: if (f.messageCount == 0) 0 else f.getUID(f.getMessage(f.messageCount))

    /** New mails since the last reading. The mark moves mail by mail, only after each one was saved. Returns how many. */
    fun sync(c: Context, b: Profile.Box): Int {
        val k = MailBoxes.keyOf(b); val p = MailBoxes.p(c)
        val pass = MailBoxes.secret(c, b) ?: throw MailFail("הסיסמה לא נמצאת בטלפון, צריך לחבר את התיבה שוב")
        val s = open(server(c, b), b.address, pass); var got = 0
        try {
            for ((n, f) in folders(s)) {
                f.open(Folder.READ_ONLY)
                val uk = "uid_${k}_$n"; val vk = "val_${k}_$n"
                // the server numbered its mails anew (or the folder is new here): by the time of the last reading instead
                val since = if (p.getLong(vk, -1) != f.uidValidity) p.getLong("ok_$k", System.currentTimeMillis()) else 0L
                val from = if (since > 0) 0L else p.getLong(uk, 0)
                val all = (if (since > 0) f.search(javax.mail.search.ReceivedDateTerm(javax.mail.search.ComparisonTerm.GE, java.util.Date(since))).filter { (it.receivedDate?.time ?: 0) > since }
                    else f.getMessagesByUID(from + 1, UIDFolder.LASTUID).filterNotNull()).map { f.getUID(it) to it }.filter { it.first > from }.sortedBy { it.first }
                val end = if (since > 0) end(f) else 0L
                // a mail that breaks the connection each time: how many times in a row, so it does not hold the ones after it
                val bk = "bad_${k}_$n"; val bad = p.getString(bk, "").orEmpty().split(":")
                fun strikes(uid: Long) = if (bad[0] == uid.toString()) bad.getOrNull(1)?.toIntOrNull() ?: 0 else 0
                fun broke(uid: Long): Nothing { p.edit().putString(bk, "$uid:${strikes(uid) + 1}").commit(); throw MessagingException("closed") }
                for (part in all.chunked(30)) {
                    // read one by one when something in the last reading broke it
                    if (bad[0].isEmpty()) try {
                    f.fetch(part.map { it.second }.toTypedArray(), FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.CONTENT_INFO); add("List-Unsubscribe") })
                    } catch (e: MessagingException) { broke(part[0].first) }
                    for ((uid, m) in part) {
                        val times = strikes(uid)
                        val x = if (times >= 6) { MailLog.note(c, "${Boxes.typeName(b)}: מייל אחד לא נקרא כי הוא פגום, אפשר לראות אותו בתיבה"); null }
                        else try { if (times >= 3) poor(b, m, n == "out", false) else mail(b, m, n == "out") } catch (_: javax.mail.MessageRemovedException) { null } catch (e: Exception) {
                            // a broken connection is tried again; a mail that is written badly must not hold the ones after it
                            if (!f.isOpen || !s.isConnected) broke(uid)
                            try { poor(b, m, n == "out", true) } catch (_: javax.mail.MessageRemovedException) { null } catch (_: Exception) {
                                if (!f.isOpen || !s.isConnected) broke(uid)
                                MailLog.note(c, "${Boxes.typeName(b)}: מייל אחד לא נקרא כי הוא פגום, אפשר לראות אותו בתיבה"); null } }
                        if (x != null && !MailBoxes.take(c, b, x)) throw MailFail("המייל לא נשמר, אין כרגע חיבור לפניות")
                        if (since == 0L) p.edit().putLong(uk, uid).commit()
                        got++
                    }
                }
                if (bad[0].isNotEmpty()) p.edit().remove(bk).commit()
                if (since > 0) p.edit().putLong(uk, maxOf(end, all.maxOfOrNull { it.first } ?: 0)).putLong(vk, f.uidValidity).commit()
                f.close(false)
            }
        } catch (e: MessagingException) { throw MailFail("החיבור לשרת המייל נקטע")
        } finally { try { s.close() } catch (_: Exception) {} }
        return got
    }

    private fun mail(b: Profile.Box, m: Message, out: Boolean): MailIn? {
        fun addr(a: Array<out javax.mail.Address>?) = a.orEmpty().mapNotNull { it as? InternetAddress }
        val from = addr(m.from).firstOrNull(); val mail = from?.address.orEmpty().lowercase()
        // a mail to himself is not an answer to anyone
        if (!out && (mail.isEmpty() || mail == b.address.lowercase())) return null
        val to = (addr(m.getRecipients(Message.RecipientType.TO)) + addr(m.getRecipients(Message.RecipientType.CC))).map { it.address.orEmpty().lowercase() }
        val name = WaListener.clean(from?.personal.orEmpty().trim('"', ' ')).ifEmpty { mail }
        return MailIn("", name, mail, to, m.subject.orEmpty(), words(m), (m.receivedDate ?: m.sentDate)?.time ?: System.currentTimeMillis(), out, m.getHeader("List-Unsubscribe") != null)
    }

    /** A badly written mail: what can be read of it, each part by itself. */
    private fun poor(b: Profile.Box, m: Message, out: Boolean, body: Boolean): MailIn? {
        fun <T> part(none: T, f: () -> T): T = try { f() } catch (e: javax.mail.MessageRemovedException) { throw e } catch (_: Exception) { none }
        fun head(k: String) = part("") { m.getHeader(k)?.firstOrNull().orEmpty() }
        val raw = head("From"); val mail = Profile.addressIn(raw)
        if (out || mail == b.address.lowercase()) return null
        val name = WaListener.clean(part(raw) { MimeUtility.decodeText(raw) }.substringBefore("<").trim('"', ' ')).ifEmpty { mail }.ifEmpty { "שולח לא ידוע" }
        val subject = part(head("Subject")) { m.subject.orEmpty() }
        val text = (if (body) part("") { words(m) } else "").ifBlank { "(תוכן המייל לא נקרא. אפשר לראות אותו בתיבה)" }
        return MailIn("", name, mail, emptyList(), subject, text, part(System.currentTimeMillis()) { (m.receivedDate ?: m.sentDate)?.time ?: System.currentTimeMillis() }, false, head("List-Unsubscribe").isNotEmpty())
    }

    /** The words of a mail: its plain part, else its page without the marks. Attached files are not read. */
    private fun words(m: Part): String = (find(m, "text/plain") ?: find(m, "text/html")?.let { page(it) }).orEmpty().trim().take(20_000)

    internal fun page(html: String): String = android.text.Html.fromHtml(html.replace(Regex("(?is)<(style|script|head|title)\\b.*?</\\1>"), " "), android.text.Html.FROM_HTML_MODE_COMPACT).toString().replace("\uFFFC", "").replace(Regex("\n{3,}"), "\n\n")

    private fun find(x: Part, type: String): String? {
        if (Part.ATTACHMENT.equals(x.disposition, true)) return null
        if (x.isMimeType("multipart/*")) {
            // read by hand and not through the system's list of content readers, which Android does not have
            val mp = MimeMultipart(x.dataHandler.dataSource)
            return (0 until mp.count).firstNotNullOfOrNull { find(mp.getBodyPart(it), type)?.takeIf { t -> t.isNotBlank() } }
        }
        if (!x.isMimeType(type)) return null
        val cs = try { ContentType(x.contentType).getParameter("charset")?.let { java.nio.charset.Charset.forName(MimeUtility.javaCharset(it)) } } catch (_: Exception) { null } ?: Charsets.UTF_8
        return x.inputStream.use { inp ->
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
            while (out.size() < 400_000) { val n = inp.read(buf); if (n < 0) break; out.write(buf, 0, n) }
            String(out.toByteArray(), cs) }
    }
}
