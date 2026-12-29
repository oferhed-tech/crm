package com.oferhed.crmnew

import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Version 61. All names, numbers and addresses are invented. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SixtyOneTest : Base() {
    private val dana = "דנה בדיקה"
    /** As WhatsApp Business writes it on the user's phone. */
    private val mark = "🎤 נשלחה הודעה קולית (0:17)"
    private fun sound(n: Int): Uri = Uri.parse("content://rec/$n").also { shadowOf(c.contentResolver).registerInputStreamSupplier(it) { "sound".repeat(400).byteInputStream() } }
    private fun waiting(who: String) = Filter.unclear(c).single { it.sender == who }

    // ---------- 1-5, 10: messages without words ----------

    @Test fun theRealWordingOfAVoiceMessage() {
        for (x in listOf(mark, "🎤 הודעה קולית (0:17)", "נשלחה הקלטה (0:17)", "\u200f🎤 התקבלה הודעה קולית (0:17)", "🎤 Voice message (0:17)", "$mark: שלום, יש בור")) assertEquals(x, 17, VoiceNotes.seconds(x))
        assertEquals(3723, VoiceNotes.seconds("🎤 הודעה קולית (1:02:03)"))
        for (x in listOf(mark, "🎤 נשלחה הודעה קולית", "נשלחה הקלטה", "$mark:")) { assertTrue(x, Words.voiceNoWords(x)); assertFalse(x, Words.isNoise(x)); assertFalse(x, Words.isPicture(x)) }
        for (x in listOf("$mark: שלום, יש בור", "שלחתי לך הודעה קולית (0:17) אתמול", "הקלטה של השיחה עם המוקד", "הקלטה, תקשיב לה")) assertFalse(x, Words.voiceNoWords(x))
        assertFalse(Words.isVoice("שלחתי הודעה קולית (0:17)")); assertFalse(Words.isVoice("הקלטה, תקשיב לה"))
    }

    @Test fun messagesWithoutWordsAreKnown() {
        for (x in listOf("נשלח מסמך", "📄 דוח.pdf", "דוח שנתי.pdf (2 עמודים)", "📍 מיקום", "מיקום בזמן אמת", "👤 איש קשר", "🎥 סרטון (0:20)", "התקבלה תמונה", "📷 2 תמונות", "תמונה לצפייה חד-פעמית", "שיחה קולית שלא נענתה", "שיחת וידאו שלא נענתה", "Missed voice call"))
            { assertTrue(x, Words.isPicture(x)); assertTrue(x, Words.isNoise(x)) }
        for (x in listOf("🚫 הודעה זו נמחקה", "This message was deleted", "👾 סטיקר")) { assertTrue(x, Words.isNoise(x)); assertFalse(x, Words.isPicture(x)) }
        for (x in listOf("📷 בור ליד הבית", "המיקום של הבור ליד הגן", "שלחתי מסמך ולא ענו", "המסמך דוח.pdf לא נפתח לי", "אף שיחה שלא נענתה לא חזרתם אליה", "מיקום הפח לא נוח")) assertFalse(x, Words.isNoise(x))
        FakeNet.gemini = { _, _, _ -> 200 to "request" }
        write(dana, "נשלח מסמך"); write("גל בדיקה", mark)
        assertEquals("nothing to ask the AI about", 0, FakeNet.asked.size); assertEquals(0, FakeNet.tickets().size)
        assertEquals("rejected", waiting(dana).state); assertEquals("unclear", waiting("גל בדיקה").state)
    }

    @Test fun aVoiceMessageSaysWhyItWasNotWrittenAndJoinsAnOpenTicket() {
        var saved = false
        assertFalse("no folder: goes on like any message", VoiceNotes.handle(c, dana, mark, wa, 1000, { saved = true }) {}); assertFalse(saved)
        assertTrue(Later.state(c, Later.idOf(dana, mark, wa, 1000)).contains("לבחור את תיקיית"))
        val f = java.io.File(c.cacheDir, "a").apply { writeText("sound".repeat(400)) }
        FakeNet.scribe = { 404 to "no" }; FakeNet.gemini = { _, _, _ -> 404 to "" }; assertTrue(Ai.transcribe(c, f, "audio/ogg").why, "404" in Ai.transcribe(c, f, "audio/ogg").why)
        FakeNet.scribe = { 503 to "no" }; assertTrue("עמוס" in Ai.transcribe(c, f, "audio/ogg").why)
        FakeNet.scribe = { 401 to "no" }; assertTrue("המפתח" in Ai.transcribe(c, f, "audio/ogg").why)
    }

    @Test fun anOldMessageOfVersion60IsWrittenOutByTheButton() {
        val at = now; Fs.enqueue(c, listOf(Fs.item(dana, mark, wa, at))); Fs.flush(c); val t = tickets().single(); val m = Fs.ticketMessages(c, t.id)!!.single()
        VoiceNotes.keep(c, m.id, sound(1)); FakeNet.scribe = { 200 to "יש בור בכביש" }
        Later.retryVoice(c, m.id, dana, mark, wa, at); Later.process(c)
        assertEquals("🎤 הודעה קולית (0:17): יש בור בכביש", Fs.ticketMessages(c, t.id)!!.single().text); assertEquals("✓ תומלל", Later.state(c, m.id))
    }

    @Test fun lateWordsTakeTheirPlaceAndMakeNoSecondCopy() {
        val at = now; Fs.enqueue(c, listOf(Fs.item(dana, mark, wa, at))); Fs.flush(c)
        Filter.voiceDone(c, dana, mark, wa, at, "🎤 הודעה קולית (0:17): יש בור"); Filter.process(c)
        assertEquals(listOf("🎤 הודעה קולית (0:17): יש בור"), Fs.ticketMessages(c, tickets().single().id)!!.map { it.text })
    }

    // ---------- 9: before the key ----------

    @Test fun whatCameBeforeTheKeyIsCheckedWhenItComes() {
        c.getSharedPreferences("crmnew_ai", 0).edit().clear().commit()
        write(dana, "יש בור בכביש"); assertTrue(waiting(dana).why.contains("אין מפתח")); assertEquals(0, FakeNet.tickets().size)
        Ai.setGeminiKey(c, "free"); repeat(100) { if (FakeNet.tickets().isEmpty()) Thread.sleep(30) }
        assertEquals(dana, tickets().single().name); assertTrue(Filter.unclear(c).isEmpty())
    }

    // ---------- 14: the address decides ----------

    private val box = Profile.Box("", "imap", "me@example.org", "", "imap")
    private fun mail(name: String, from: String, text: String, at: Long = now) = assertTrue(MailBoxes.take(c, box, MailIn("", name, from, listOf("me@example.org"), "נושא", text, at, false))).also { Filter.process(c) }

    @Test fun aMailInSomeoneElsesNameWaitsForTheUser() {
        mail(dana, "dana@example.com", "יש בור בכביש"); val t = tickets().single(); FakeContacts.list.add(FakeContacts.One(1, dana, "0500000001"))
        mail(dana, "stranger@example.net", "שלחו לי את הפרטים שלי")
        assertEquals(1, Fs.ticketMessages(c, t.id)!!.size); assertEquals(1, tickets().size); assertTrue(waiting(dana).why, waiting(dana).why.contains("stranger@example.net"))
        mail(dana, "DANA@example.com", "עדיין יש בור"); assertTrue(Fs.ticketMessages(c, t.id)!!.any { it.text.contains("עדיין יש בור") })
        // the user approves the stranger: a ticket of his own, without the number of the real one
        mail(dana, "stranger@example.net", "שוב אני"); Filter.accept(c, dana)
        assertEquals(2, tickets().size); val other = tickets().first { it.id != t.id }; assertEquals("stranger@example.net", other.mail); assertEquals("", other.phone)
        assertTrue(Fs.ticketMessages(c, t.id)!!.none { it.text.contains("שוב אני") })
        mail(dana, "stranger@example.net", "ועוד אחת"); assertTrue(Fs.ticketMessages(c, other.id)!!.any { it.text.contains("ועוד אחת") })
    }

    @Test fun theManagerIsKnownByHisWholeAddress() {
        val boss = "מנהל בדיקה"; Profile.setManager(c, Profile.Manager(boss, "", "boss@example.com"))
        assertTrue(Profile.isManager(c, "Boss", "boss@example.com")); assertTrue(Profile.isManager(c, boss))
        assertFalse(Profile.isManager(c, boss, "boss@example.net")); assertFalse(Profile.isManager(c, "x", "theboss@example.com")); assertFalse(Profile.isManager(c, "x", "boss@example.com.evil.net"))
        mail(boss, "boss@example.net", "תעביר לי את הרשימה"); assertTrue(Fs.tasks(c)!!.isEmpty()); assertEquals("unclear", waiting(boss).state); assertEquals(0, FakeNet.tickets().size)
        mail("Boss", "boss@example.com", "להכין דוח"); assertEquals(1, Fs.tasks(c)!!.size)
        // a mail that was saved badly says nothing, and the name still works
        Profile.setManager(c, Profile.Manager(boss, "", "boss.example")); assertTrue(Profile.isManager(c, boss, "boss@example.net"))
        assertFalse(Profile.mailFits("boss.example")); assertTrue(Profile.mailFits("")); assertTrue(Profile.mailFits(" boss@example.co.il "))
    }

    @Test fun aDepartmentsPersonIsKnownByTheAddress() {
        val d = listOf(Fs.Dept("1", "גינון", "רון בדיקה", "ron@example.com", 3, false, 0))
        assertTrue(Said.ofDept(d, "רון בדיקה")); assertTrue(Said.ofDept(d, "R", "ron@example.com")); assertFalse(Said.ofDept(d, "רון בדיקה", "ron@example.net"))
        assertTrue(Said.ofDept(listOf(Fs.Dept("1", "גינון", "רון בדיקה", "0500000009", 3, false, 0)), "רון בדיקה", "ron@example.net"))
    }

    // ---------- 15: hiding ----------

    @Test fun everyNumberThatIdentifiesIsHidden() {
        fun hid(x: String, n: String) = Words.mask("פרטים $x תודה").let { assertEquals(x, "פרטים $n תודה", it) }
        for (x in listOf("050.123.4567", "050 123 45 67", "(050) 1234567", "(050) 123-4567", "050 1234567", "+972 50-123-4567", "+972 (0)50 1234567", "972501234567", "00972501234567", "03.123.4567", "03 1234567")) hid(x, "[טלפון]")
        for (x in listOf("012 345 678", "012-345-678", "0-1234567-8", "012345678", "12345678-2")) hid(x, Words.HIDDEN_ID)
        for (x in listOf("4580123412341234", "4580 1234 1234 1234", "4580-1234-1234-1234", "3712 123456 12345")) hid(x, "[מספר כרטיס]")
        for (x in listOf("12-345-678901", "10/123/45678901", "IL62 0108 0000 0009 9999 999")) hid(x, "[חשבון בנק]")
        assertEquals("דרכון מספר [מספר מזהה]", Words.mask("דרכון מספר 12345678")); assertEquals("חשבון בנק [חשבון בנק]", Words.mask("חשבון בנק 1234567"))
        hid("12-345-67", "[מספר רכב]"); hid("123-45-678", "[מספר רכב]"); assertEquals("רכב מספר [מספר רכב] חוסם", Words.mask("רכב מספר 12345678 חוסם"))
    }

    @Test fun datesHoursSumsAndHousesStay() {
        for (x in listOf("ב-05.03.2026 בשעה 10:30", "מיום 02/03/2026 עד 05/03/2026", "05.03.2026 10", "02 03 2026 5", "בין 08:00 ל-16:30", "שילמתי 1,234,567 שקל", "חשבון ארנונה 12345 שקל", "חשבון ארנונה 450 ש\"ח", "פנייה מספר 123456",
            "3 פחים, 12 שקיות ו-250 מטר", "התקשרתי 3 פעמים ב-106", "קו 10 לא הגיע ב-7:15", "מאז 2024 ועד 2026", "סעיף 12.3.4")) assertEquals(x, x, Words.mask(x))
    }

    @Test fun namesTheAppKnowsAreHidden() {
        FakeContacts.list.add(FakeContacts.One(1, "רותם לדוגמה", "0500000001")); FakeContacts.list.add(FakeContacts.One(2, "גן אורן", "0500000002")); FakeContacts.list.add(FakeContacts.One(3, "יובל", "0500000003"))
        write("שקד בדיקה", "יש בור בכביש"); People.load(c)
        People.setStaff(listOf(Fs.Dept("1", "גינון", "ירדן ניסיון", "", 3, false, 0))); People.load(c)
        assertEquals("דיברתי עם [שם] ועם [שם], ו[שם] לא ענתה", Journal.hide("דיברתי עם רותם לדוגמה ועם ירדן ניסיון, ושקד בדיקה לא ענתה", dana))
        assertEquals("[התושב] ליד גן אורן ביובל", Journal.hide("$dana ליד גן אורן ביובל", dana))
        FakeNet.asked.clear(); write("אביב בדיקה", "רותם לדוגמה אמרה שיש הצפה"); assertTrue(FakeNet.asked.isNotEmpty()); assertTrue(FakeNet.asked.none { "רותם" in it.third })
    }
}
