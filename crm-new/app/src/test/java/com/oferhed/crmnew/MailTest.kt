package com.oferhed.crmnew

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar
import javax.crypto.spec.SecretKeySpec
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart

/** Mails: through the sheet, straight from a private box, and from Outlook's screen. Made-up addresses only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MailTest : Base() {
    private val box = Profile.Box("", "gmail", "me@example.com", "")
    @Before fun key() { Vault.key = { SecretKeySpec(ByteArray(16) { 7 }, "AES") } }
    @After fun off() { Imap.plainPort = 0 }

    private fun sheet() { SheetSync.set(c, "https://script.google.com/x", "code"); Profile.setBoxes(c, listOf(box)) }
    private fun mail(id: String, name: String, addr: String, subject: String, text: String, at: Long = now, mine: Boolean = false, to: String = "me@example.com") =
        JSONObject().put("id", id).put("name", name).put("mail", addr).put("subject", subject).put("text", text).put("at", at).put("mine", mine).put("to", JSONArray().put(to))
    private fun gives(vararg m: JSONObject) { FakeNet.sheet = { 200 to JSONObject().put("ok", true).put("gmail", "me@example.com").put("mails", JSONArray(m.toList())).toString() } }

    @Test fun aMailThatWasNotSavedComesAgain() {
        sheet(); gives(); assertTrue(SheetSync.sync(c)); val mark = FakeNet.sent.getLong("mailSince")
        write("דנה בדיקה", "יש בור בכביש"); Fs.updateTicket(c, tickets().single().id, mapOf("mail" to "dana@example.com")); Fs.dropIndex()
        val at = now
        gives(mail("m1", "me", "me@example.com", "Re: בור בכביש", "שלחתי צוות לבדוק", at, mine = true, to = "dana@example.com"))
        // the sheet answered, and right then Firebase stopped: the mark must not move
        val real = FakeNet.sheet; FakeNet.sheet = { FakeNet.firestoreDown = true; Fs.dropIndex(); real() }
        SheetSync.sync(c); FakeNet.firestoreDown = false; FakeNet.sheet = real
        SheetSync.sync(c); assertEquals(mark, FakeNet.sent.getLong("mailSince"))
        assertEquals(1, FakeNet.messages().count { s(it, "text").contains("שלחתי צוות") })
        SheetSync.sync(c); assertTrue(FakeNet.sent.getLong("mailSince") >= at); assertTrue(FakeNet.sent.getJSONArray("mailSeen").toString().contains("m1"))
        assertEquals(1, FakeNet.messages().count { s(it, "text").contains("שלחתי צוות") })
    }

    @Test fun aSheetMailGoesThroughTheFilterAndKeepsTheAddress() {
        sheet(); gives(mail("m1", "דנה בדיקה", "dana@example.com", "בור בכביש הראשי", "יש בור גדול, אפשר לתקן?")); SheetSync.sync(c)
        assertEquals("dana@example.com", tickets().single().mail)
        gives(mail("m2", "Dana B", "dana@example.com", "Re: בור בכביש הראשי", "עדיין לא תוקן")); SheetSync.sync(c)
        assertEquals("another name, the same address", 1, tickets().size)
        assertTrue(MailBoxes.gmailOnScreen(c).not())
    }

    @Test fun threeHoursWithoutGmailIsToldOnceAndNotAtNight() {
        sheet(); gives(); SheetSync.sync(c)
        val noon = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 12) }.timeInMillis
        val night = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 2) }.timeInMillis
        FakeNet.sheet = { 200 to "{\"ok\":true,\"gmailError\":\"אין הרשאה\"}" }; Thread.sleep(5); SheetSync.sync(c)
        assertTrue(MailBoxes.faults(c).isEmpty()); assertEquals("אין הרשאה", MailBoxes.faults(c, noon).single().why)
        val nm = shadowOf(c.getSystemService(android.app.NotificationManager::class.java))
        MailBoxes.alert(c, night); assertNull(nm.getNotification(5804))
        MailBoxes.alert(c, noon); assertNotNull(nm.getNotification(5804))
        nm.setNotificationsEnabled(true); Notify.cancel(c, 5804); MailBoxes.alert(c, noon); assertNull("only once", nm.getNotification(5804))
        gives(); SheetSync.sync(c); assertTrue(MailBoxes.faults(c, noon).isEmpty())
    }

    private fun message(from: String, name: String, to: String, subject: String, html: Boolean = false, text: String, head: Pair<String, String>? = null) = MimeMessage(null as javax.mail.Session?).apply {
        setFrom(InternetAddress(from, name, "UTF-8")); setRecipients(javax.mail.Message.RecipientType.TO, to); setSubject(subject, "UTF-8"); sentDate = java.util.Date()
        if (html) setContent(MimeMultipart("alternative", MimeBodyPart().apply { setText(text, "UTF-8", "html") })) else setText(text, "UTF-8")
        head?.let { setHeader(it.first, it.second) } }

    @Test fun aPrivateBoxIsReadFromTheMomentItWasConnected() {
        val g = GreenMail(ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAP)); g.start()
        try {
            Imap.plainPort = g.imap.port
            val u = g.setUser("me@example.org", "me@example.org", "app-pass"); val b = Profile.Box("", "imap", "me@example.org", "", "imap")
            u.deliver(message("old@example.com", "ישן", "me@example.org", "מייל ישן", text = "יש בור ישן"))
            val inbox = g.managers.imapHostManager; inbox.createMailbox(u, "Sent")
            try { Imap.connect(c, b, "127.0.0.1", "wrong"); fail() } catch (e: MailFail) { assertTrue(e.why.contains("סיסמה")) }
            Imap.connect(c, b, "127.0.0.1", "app-pass"); Profile.setBoxes(c, listOf(b))
            assertFalse(c.getSharedPreferences("crmnew_mailbox", 0).all.toString().contains("app-pass"))
            assertFalse(Backup.make(c).contains("secret")); assertFalse(Backup.make(c).contains("app-pass"))
            assertEquals(0, MailBoxes.read(c))
            u.deliver(message("dana@example.com", "דנה בדיקה", "me@example.org", "פנס שבור", html = true, text = "<style>x{}</style><p>הפנס ברחוב <b>שבור</b></p>"))
            u.deliver(message("news@example.com", "חנות", "me@example.org", "מבצע", text = "הכול בזול", head = "List-Unsubscribe" to "<mailto:x@example.com>"))
            FakeNet.asked.clear(); assertEquals(2, MailBoxes.read(c))
            val t = tickets().single(); assertEquals("דנה בדיקה", t.name); assertEquals("dana@example.com", t.mail); assertTrue(t.lastText, t.lastText.contains("הפנס ברחוב שבור") && !t.lastText.contains("x{}"))
            assertEquals("a mailing list is not sent to the AI", "rejected", Filter.unclear(c).single { it.sender == "חנות" }.state); assertTrue(FakeNet.asked.none { it.third.contains("בזול") })
            inbox.getFolder(u, "Sent").appendMessage(message("me@example.org", "אני", "dana@example.com", "Re: פנס שבור", text = "נשלח צוות\n\nOn Mon, 1 Jan 2026 at 10:00, Dana wrote:\n> הפנס"), javax.mail.Flags(), java.util.Date())
            assertEquals(1, MailBoxes.read(c)); assertEquals(0, MailBoxes.read(c))
            assertEquals(listOf("מייל: נשלח צוות"), FakeNet.messages().map { s(it, "text") }.filter { it.contains("נשלח צוות") })
            MailBoxes.forget(c, b); assertNull(MailBoxes.secret(c, b))
        } finally { g.stop() }
    }

    @Test fun aBadMailDoesNotHoldTheOnesAfterIt() {
        val g = GreenMail(ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAP)); g.start()
        try {
            Imap.plainPort = g.imap.port
            val u = g.setUser("me@example.org", "me@example.org", "p"); val b = Profile.Box("", "imap", "me@example.org", "", "imap")
            fun raw(s: String) { g.managers.imapHostManager.getInbox(u).appendMessage(MimeMessage(null as javax.mail.Session?, s.replace("\n", "\r\n").byteInputStream()), javax.mail.Flags(), java.util.Date()) }
            Imap.connect(c, b, "127.0.0.1", "p"); Profile.setBoxes(c, listOf(b)); assertEquals(0, MailBoxes.read(c))
            raw("From: \"A\" <a@example.com>\nTo: me@example.org\nSubject: one\nContent-Type: multipart/mixed\n\nno boundary, a hole in the road\n")
            raw("From: \"B\" <b@example.com>\nTo: me@example.org\nSubject: two\nContent-Type: text/plain\nContent-Transfer-Encoding: x-nothing\n\nbroken lamp\n")
            raw("From: broken <<c@example.com>\nTo: <<<me@example.org\nSubject: three\nContent-Type: text/plain; charset=nope\n\nno light\n")
            raw("From: \"D\" <d@example.com>\nTo: me@example.org\nSubject: four\nContent-Type: text/plain\n\na good mail\n")
            repeat(12) { try { Imap.sync(c, b) } catch (_: MailFail) {} }; Filter.process(c)
            val all = FakeNet.messages().map { s(it, "text") }
            assertTrue(all.toString(), all.any { it.contains("a good mail") }); assertTrue(all.toString(), listOf("one", "two", "three").all { x -> all.any { it.contains(x) } })
            assertEquals("each one once", all.size, all.distinct().size)
        } finally { g.stop() }
    }

    @Test fun microsoftBoxGivesInboxAndSent() {
        Ms.setClient(c, "11111111-2222-3333-4444-555555555555"); assertTrue(Ms.ready(c))
        val b = Profile.Box("", "outlook", "me@example.net", "", "ms"); Profile.setBoxes(c, listOf(b)); assertTrue(MailBoxes.outlookOnScreen(c))
        Ms.connect(c, b, "r1"); MailBoxes.setOtherOutlook(c, false); assertFalse(MailBoxes.outlookOnScreen(c))
        fun one(id: String, k: String, from: String, name: String, to: String, text: String) = JSONObject().put("value", JSONArray().put(JSONObject().put("id", id).put("subject", "עץ שנפל").put(k, Fs.ts(now))
            .put("from", JSONObject().put("emailAddress", JSONObject().put("name", name).put("address", from))).put("toRecipients", JSONArray().put(JSONObject().put("emailAddress", JSONObject().put("address", to)))).put("body", JSONObject().put("content", text)))).toString()
        FakeNet.microsoft = { u, _ -> when { u.contains("/token") -> 200 to "{\"access_token\":\"a\",\"refresh_token\":\"r2\"}"
            u.contains("/inbox/") -> 200 to one("i1", "receivedDateTime", "dana@example.com", "דנה בדיקה", "me@example.net", "עץ נפל על המדרכה, אפשר לפנות?")
            else -> 200 to one("s1", "sentDateTime", "me@example.net", "אני", "dana@example.com", "צוות גינון בדרך") } }
        assertEquals(2, MailBoxes.read(c)); assertEquals("r2", MailBoxes.secret(c, b)); assertEquals(1, tickets().size)
        assertEquals("the same mails are not taken twice", 0, MailBoxes.read(c))
        assertTrue(MailBoxes.knows(c, "דנה בדיקה", "עץ שנפל עץ נפל על המדרכה"))
    }

    // ---------- the words and the screen ----------

    @Test fun onlyTheNewWordsOfAnAnswer() {
        assertEquals("מטפל בזה", MailText.own("מטפל בזה\n\nבתאריך יום ב׳, 28 בדצמ׳ 2026 ב-14:20 מאת דנה <d@example.com>:\n> יש בור"))
        assertEquals("מטפל בזה", MailText.own("מטפל בזה\nקבל את Outlook עבור Android\n____________\nמאת: דנה\nנשלח: היום"))
        assertTrue(MailText.body("Fwd: בור", "לטיפולך\n---------- Forwarded message ---------\nFrom: x\nיש בור").contains("יש בור"))
        assertEquals(MailText.subject("בור בכביש"), MailText.subject("Re: השב: בור בכביש")); assertEquals("", MailText.subject("שלום"))
    }

    @Test fun eachMailOnTheScreenHasItsOwnWriter() {
        fun n(t: String, web: Boolean = false, id: String = "", edit: Boolean = false) = MailText.Node(id, t, web, edit)
        val l = MailText.read(listOf(n("בור בכביש"), n("דנה בדיקה"), n("אל אני"), n("28/12/2026 09:10"), n("יש בור גדול", true), n("משה מחלקה"), n("28/12/2026 11:30"), n("נתקן מחר", true), n("לא ידוע מישהו"), n("מה קורה", true), n("טיוטה שלי", edit = true)), now) { it in setOf("דנה בדיקה", "משה מחלקה", "אני") }
        assertEquals(listOf("דנה בדיקה", "משה מחלקה", ""), l.map { it.from }); assertEquals(listOf("יש בור גדול", "נתקן מחר", "מה קורה"), l.map { it.body })
    }
}
