package com.oferhed.crmnew

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Whose message it is: by number first, then by name. All names and numbers are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WhoTest : Base() {
    @Test fun numbersInEveryWriting() {
        for (x in listOf("050-000-0001", "+972 50-000-0001", "\u200e+972 50-000-0001\u200f", "00972500000001", "+972 (0)50-000-0001", "500000001", "0500000001")) assertEquals(x, "972500000001", Who.digits(x))
        assertEquals("447700900123", Who.digits("+44 7700 900123")); assertEquals("97230000001", Who.digits("03-000-0001"))
        assertEquals("", Who.numberIn("דנה 2024")); assertEquals("", Who.numberIn("ועד 0500000001")); assertEquals("+972 50-000-0001", Who.numberIn("\u202a+972 50-000-0001\u202c"))
    }

    @Test fun anUnsavedNumberIsKeptAndTheSavedNameJoinsIt() {
        write("+972 50-000-0001", "יש בור בכביש")
        assertEquals("+972 50-000-0001", tickets().single().phone)
        FakeContacts.list.add(FakeContacts.One(1, "דנה בדיקה", "0500000001"))
        write("דנה בדיקה", "מתי יתקנו?")
        val t = tickets().single()
        assertEquals("דנה בדיקה", t.name); assertEquals(listOf("+972 50-000-0001"), t.aliases)
        assertEquals(1, FakeNet.messages().count { s(it, "text") == "מתי יתקנו?" && s(it, "ticket") == t.id })
        write("+972 50-000-0001", "ועוד משהו"); assertEquals(1, tickets().size)
    }

    @Test fun theSameNameWithAnotherNumberIsAnotherPerson() {
        write("דנה בדיקה", "יש בור בכביש", hint = "+972500000001"); write("דנה בדיקה", "אין מים בבית", hint = "+972500000002")
        assertEquals(setOf("+972500000001", "+972500000002"), tickets().map { it.phone }.toSet())
        write("דנה בדיקה", "עוד על המים", hint = "0500000002")
        assertEquals(2, tickets().size); assertEquals("עוד על המים", tickets().first { it.phone.endsWith("2") }.lastText)
        assertFalse(Archive.samePerson(tickets()[0], tickets()[1]))
    }

    @Test fun oneContactWithTwoNumbersIsOnePerson() {
        FakeContacts.list.add(FakeContacts.One(1, "דנה בדיקה", "0500000001")); FakeContacts.list.add(FakeContacts.One(1, "דנה בדיקה", "0500000002"))
        write("דנה בדיקה", "יש בור בכביש", hint = "0500000001"); write("דנה בדיקה", "אין מים", hint = "0500000002")
        assertEquals(1, tickets().size)
    }

    @Test fun aClosedTicketIsFoundByItsNumber() {
        write("+972 50-000-0001", "יש בור בכביש")
        val id = tickets().single().id
        assertTrue(Fs.updateTicket(c, id, mapOf("status" to "closed", "summary" to "בור בכביש")))
        Filter.setReopenDays(c, 0)
        FakeContacts.list.add(FakeContacts.One(1, "דנה בדיקה", "0500000001"))
        write("דנה בדיקה", "אין מים בבית")
        val t = tickets().first { it.id != id }
        assertEquals(id, t.prev); assertEquals("0500000001", t.phone); assertEquals("closed", tickets().first { it.id == id }.status)
    }

    @Test fun aNicknameIsKnownByItsChat() {
        write("~דני", "יש בור בכביש", chat = "123@lid"); write("~דניאל", "מתי יתקנו?", chat = "123@lid")
        assertEquals(1, tickets().size); assertEquals("", Who.chatId("all_chats")); assertEquals("", tickets().single().phone)
    }

    @Test fun aMailIsMatchedByAddressAndByTheContact() {
        write("+972 50-000-0001", "יש בור בכביש")
        FakeContacts.list.add(FakeContacts.One(1, "דנה בדיקה", "0500000001", "dana@example.com"))
        Filter.incoming(c, "Dana B", "מייל: תמונות של הבור", Profile.GMAIL, now, mail = "dana@example.com"); Filter.process(c)
        assertEquals(1, tickets().size); assertEquals("dana@example.com", tickets().single().mail)
        Filter.incoming(c, "Someone else", "מייל: עוד תמונות", Profile.GMAIL, now, mail = "DANA@example.com"); Filter.process(c)
        assertEquals(1, tickets().size); assertEquals("com.whatsapp.w4b", tickets().single().waPkg)
    }

    @Test fun oldTicketsGetTheirNumberOnceAndATypedOneStays() {
        write("+972 50-000-0001", "יש בור"); write("אבי בדיקה", "יש בור")
        val a = tickets().first { it.name.startsWith("+") }; val b = tickets().first { it.name == "אבי בדיקה" }
        FakeNet.docs.values.forEach { it.getJSONObject("fields").remove("phone") }
        Fs.updateTicket(c, b.id, mapOf("phone" to "0500000009")); Fs.tickets(c, whole = true)
        Who.fillOnce(c, tickets())
        assertEquals("+972 50-000-0001", tickets().first { it.id == a.id }.phone); assertEquals("0500000009", tickets().first { it.id == b.id }.phone)
        write("אבי בדיקה", "עוד", hint = ""); assertEquals("0500000009", tickets().first { it.id == b.id }.phone)
    }

    @Test fun addingToTheContactsNamesTheTicket() {
        write("+972 50-000-0001", "יש בור בכביש")
        assertEquals("", Who.nameTicket(c, tickets().single()))
        FakeContacts.list.add(FakeContacts.One(1, "דנה בדיקה", "0500000001"))
        assertEquals("דנה בדיקה", Who.nameTicket(c, tickets().single())); assertEquals("דנה בדיקה", tickets().single().name)
        assertEquals("972500000001", Who.digits(Wa.phoneFor(c, tickets().single())))
    }
}
