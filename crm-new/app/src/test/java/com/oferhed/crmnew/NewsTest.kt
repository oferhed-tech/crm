package com.oferhed.crmnew

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar

/** Smart search, the morning summary and the shared hazard, on made-up tickets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewsTest : Base() {
    private fun t(id: String, name: String, summary: String, div: String = "", status: String = "work", opened: Long = now, hazard: String = "", last: String = "", moved: Long = now) =
        Fs.Ticket(id, name, last, "", 1, Fs.ts(moved), status, div, "", summary, false, "", emptyList(), "", 0, listOf("wa"), false, 0, opened = opened, hazard = hazard)
    private val day = 86_400_000L

    @Test fun aQuestionSendsNoNamesAndFindsByMeaning() {
        val all = listOf(t("1", "דנה בדיקה", "הפנס ליד הבית כבוי"), t("2", "אבי בדיקה", "פח מלא"), t("3", "רון בדיקה", "תאורת רחוב לא עובדת", status = "closed"), t("4", "גל בדיקה", "חושך ברחוב", opened = now - 90 * day, moved = now - 80 * day))
        FakeNet.text = { JSONObject().put("words", org.json.JSONArray(listOf("תאורה", "פנס", "תאורת", "חושך"))).put("status", org.json.JSONArray(listOf("open"))).put("from", java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(now - 10 * day)).toString() }
        val a = Search.ask(c, "מה פתוח על תאורה של דנה בדיקה ברחוב הרצל 10?", all)
        assertTrue(FakeNet.asked.none { it.third.contains("דנה") || it.third.contains("הרצל") }); assertFalse(a.simple)
        assertEquals(setOf("name", "place", "words", "status", "dates"), a.parts.map { it.kind }.toSet())
        assertEquals(listOf("1"), Search.find(all, a.parts.filter { it.kind !in setOf("name", "place") }).map { it.id })
        val n = FakeNet.asked.size; Search.ask(c, "מה פתוח על תאורה של דנה בדיקה ברחוב הרצל 10?", all); assertEquals("the same question costs nothing", n, FakeNet.asked.size)
        // a part that was taken off widens the search
        assertEquals(setOf("1", "4"), Search.find(all, a.parts.filter { it.kind in setOf("words", "status") }).map { it.id }.toSet())
    }

    @Test fun withoutTheAiASimpleQuestionIsUnderstood() {
        FakeNet.gemini = { _, _, _ -> 503 to "" }
        val all = listOf(t("1", "דנה בדיקה", "הפנס כבוי"), t("2", "אבי בדיקה", "פח מלא"), t("3", "רון בדיקה", "עמוד תאורה נפל", status = "closed"))
        val a = Search.ask(c, "כמה פניות פתוחות על תאורה החודש", all); assertTrue(a.simple)
        assertEquals(setOf("words", "status", "dates"), a.parts.map { it.kind }.toSet()); assertEquals(listOf("1"), Search.find(all, a.parts).map { it.id })
    }

    private fun groups(vararg l: Fs.Ticket) = Hazard.groups(c, l.toList())

    @Test fun twoSameThingsAreOfferedAndTwoStreetsNever() {
        val a = t("a", "דנה בדיקה", "בור בכביש ברחוב הרצל 10", "הנדסה"); val b = t("b", "אבי בדיקה", "בור גדול ברחוב הרצל 14", "הנדסה")
        val g = groups(a, b, t("x", "רון בדיקה", "בור ברחוב ויצמן 3", "הנדסה")).single()
        assertEquals(listOf("a", "b"), g.tickets.map { it.id }.sorted()); assertTrue(g.strong); assertEquals("בור, רחוב הרצל", g.title)
        // no street: department and kind are two things, offered under the folded line
        val m = groups(t("a", "דנה בדיקה", "הפנס לא עובד", "תאורה"), t("b", "אבי בדיקה", "חושך ברחוב שלנו", "תאורה")).single()
        assertFalse(m.strong); assertTrue(m.noStreet)
        assertTrue("only one thing", groups(t("a", "דנה בדיקה", "בור בכביש", "הנדסה"), t("b", "אבי בדיקה", "רעש בלילה", "הנדסה")).isEmpty())
        assertTrue("three weeks apart", groups(a, b.copy(opened = now - 21 * day)).isEmpty())
        assertTrue("the same person", groups(a, b.copy(name = a.name)).isEmpty())
        Hazard.refuse(c, listOf("a", "b")); assertTrue(groups(a, b).isEmpty())
    }

    @Test fun aConfirmedHazardIsUpdatedAndTakenBackTogether() {
        write("דנה בדיקה", "יש בור ברחוב הרצל 10"); write("אבי בדיקה", "בור ברחוב הרצל 14, מסוכן")
        val g = Hazard.groups(c, tickets()).single(); assertTrue(Hazard.confirm(c, g.tickets, g.title).isEmpty())
        val l = tickets(); assertEquals(1, l.map { it.hazard }.filter { it.isNotEmpty() }.toSet().size); assertEquals(2, Hazard.of(l, l[0]).size)
        write("רון בדיקה", "גם אצלי בור ברחוב הרצל"); assertEquals(listOf("רון בדיקה"), Hazard.groups(c, tickets()).single().fresh.map { it.name })
        FakeNet.asked.clear()
        val two = tickets().filter { it.hazard.isNotEmpty() }; val was = two.associate { it.id to it.status }
        val r = Hazard.update(c, two, mapOf("status" to "dept", "div" to "הנדסה", "dep" to "", "divManual" to true), "", "הועבר להנדסה"); assertTrue(r.failed.isEmpty())
        assertTrue(two.all { Fs.ticket(c, it.id)!!.let { x -> x.status == "dept" && x.div == "הנדסה" && x.now == "הועבר להנדסה" } }); assertTrue(FakeNet.asked.isEmpty())
        // one of them moved on: taking it back leaves it alone
        Fs.updateTicket(c, two[0].id, mapOf("status" to "res")); assertTrue(r.undo())
        assertEquals("res", Fs.ticket(c, two[0].id)!!.status); assertEquals(was[two[1].id], Fs.ticket(c, two[1].id)!!.status)
        assertEquals("שלום דנה, תודה על הפנייה. הנושא ידוע ונמצא בטיפול. אעדכן כשיהיה חדש.", Hazard.wordsFor(Hazard.READY, two.first { it.name.startsWith("דנה") }))
        assertEquals("שלום, x", Hazard.wordsFor("שלום ${Hazard.WHO}, x", two[0].copy(name = "050-0000000")))
    }

    @Test fun theMorningSummaryComesOnceAndWithoutNames() {
        write("דנה בדיקה", "יש בור בכביש"); FakeNet.asked.clear()
        val nm = shadowOf(c.getSystemService(android.app.NotificationManager::class.java))
        fun at(h: Int) = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, 5) }.timeInMillis
        Morning.check(c, at(8)); assertNull(nm.getNotification(5805)); Morning.check(c, at(14)); assertNull(nm.getNotification(5805))
        Morning.check(c, at(9)); val n = nm.getNotification(5805); assertNotNull(n)
        val text = n.extras.getCharSequence("android.text").toString(); assertTrue(text, text.contains("1 חדשות") && !text.contains("דנה")); assertTrue(FakeNet.asked.isEmpty())
        Notify.cancel(c, 5805); Morning.check(c, at(10)); assertNull(nm.getNotification(5805))
    }
}
