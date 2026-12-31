package com.oferhed.crmnew

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the WhatsApp assistant sends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BotTest : Base() {
    private val num = "+972 53-760-4885"
    private fun send(what: String, talk: String = "", reply: String = "", name: String = num, phone: String = "972537604885", code: String = BotIn.code(c), summary: String = "-", missing: String = "-"): Boolean {
        val ok = BotIn.take(c, mapOf("code" to code, "what" to what, "name" to name, "phone" to phone, "topic" to "חינוך", "person" to "רותי לוי", "summary" to summary, "missing" to missing, "reply" to reply, "talk" to talk))
        BotIn.process(c); Fs.dropIndex(); return ok
    }
    private fun t() = Fs.openTicketOf(c, num)?.let { Fs.ticket(c, it.id) }
    private fun texts(kind: String? = null) = FakeNet.messages().filter { s(it, "source") != Fs.LOG && (kind == null || s(it, "kind") == kind) }.map { s(it, "text") }

    @Test fun nothingWithoutTheCode() {
        assertFalse(send("DONE", "תושב: אין הסעה¦#", "תודה רבה לך", code = "")); BotIn.code(c)
        assertFalse(send("DONE", "תושב: אין הסעה¦#", "תודה רבה לך", code = "wrong"))
        assertNull(t()); assertEquals(0, FakeNet.messages().size)
    }

    @Test fun aFinishedTalkIsATicketWithASummary() {
        assertTrue(send("DONE", "תושב: אין הסעה לבן שלי¦#", "תודה רותי, הכול רשום", summary = "אין הסעה לבית ספר הרצל"))
        assertEquals("new", t()!!.status)
        assertEquals(listOf("תודה רותי, הכול רשום"), texts("bot"))
        assertEquals(1, texts().count { it == "אין הסעה לבן שלי" })
        val note = FakeNet.messages().single { s(it, "source") == "הערה" }.let { s(it, "text") }
        assertTrue(note, note.contains("רותי לוי") && note.contains("אין הסעה לבית ספר הרצל") && !note.contains("חסר"))
    }

    @Test fun whatTheListenerTookIsNotSavedTwice() {
        FakeNet.gemini = { _, _, _ -> 200 to "noise" }
        write(num, "אין הסעה לבן שלי"); assertNull(t())
        send("ASK", "תושב: אין הסעה לבן שלי¦#", "באיזה בית ספר הוא לומד?")
        assertEquals("res", t()!!.status); assertEquals(1, texts().count { it == "אין הסעה לבן שלי" }); assertEquals(1, FakeNet.tickets().size)
    }

    @Test fun askingAndThenDone() {
        send("ASK", "תושב: אין הסעה¦#", "באיזה בית ספר הוא לומד?"); assertEquals("res", t()!!.status)
        write(num, "הרצל"); assertEquals("work", t()!!.status)
        send("DONE", "תושב: אין הסעה¦#עוזר: באיזה בית ספר הוא לומד?¦#תושב: הרצל¦#", "תודה, הכול רשום"); assertEquals("new", t()!!.status)
        assertEquals(1, FakeNet.tickets().size); assertEquals(1, texts().count { it == "הרצל" }); assertEquals(2, texts("bot").size)
    }

    @Test fun aTicketInHandStaysWhereItIs() {
        write(num, "יש בור בכביש"); assertTrue(Fs.updateTicket(c, t()!!.id, mapOf("status" to "dept")))
        send("ASK", "תושב: מה קורה עם הבור¦#", "אעביר לעופר את השאלה"); assertEquals("dept", t()!!.status)
        send("DONE", "תושב: מה קורה עם הבור¦#", "הכול רשום ומועבר"); assertEquals("dept", t()!!.status)
    }

    @Test fun itsWordsAreNotTheUsers() {
        write(num, "יש בור בכביש"); val i = Fs.openTicketOf(c, num)!!
        send("ASK", "תושב: יש בור בכביש¦#", "באיזה רחוב הבור נמצא?")
        assertEquals(0, Said.save(c, i, listOf(Fs.Shared(Profile.myLabel(c), "באיזה רחוב הבור נמצא?", now)), "וואטסאפ מההתראה", mail = false))
        assertEquals("res", t()!!.status)
        assertTrue(Said.save(c, i, listOf(Fs.Shared(Profile.myLabel(c), "אני מטפל בזה אישית", now)), "וואטסאפ מהמסך", mail = false) > 0)
    }

    @Test fun aMissedCallOpensNothing() {
        assertTrue(send("CALL", reply = "ראינו שהתקשרת, במה אפשר לעזור?")); assertNull(t()); assertTrue(BotIn.wrote(c, "ראינו שהתקשרת, במה אפשר לעזור?"))
    }

    @Test fun familyIsNotTaken() {
        Filter.setFamily(c, setOf("אמא")); send("DONE", "תושב: הברז דולף¦#", "תודה, הכול רשום", name = "אמא", phone = "")
        assertEquals(0, FakeNet.tickets().size)
    }

    @Test fun waitsForTheInternet() {
        FakeNet.firestoreDown = true; assertTrue(send("DONE", "תושב: אין הסעה¦#", "תודה, הכול רשום")); assertEquals(0, FakeNet.tickets().size)
        FakeNet.firestoreDown = false; Fs.dropIndex(); BotIn.process(c); Fs.dropIndex()
        assertEquals("new", t()!!.status); assertEquals(1, FakeNet.messages().count { s(it, "source") == "הערה" })
        BotIn.process(c); assertEquals(1, FakeNet.messages().count { s(it, "source") == "הערה" })
    }
}
