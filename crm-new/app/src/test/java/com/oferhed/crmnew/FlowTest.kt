package com.oferhed.crmnew

import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The way of a message from the notification to a ticket, on made-up names and words, without the internet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FlowTest : Base() {
    @Test fun aRequestBecomesATicket() {
        write("דנה בדיקה", "יש בור בכביש ליד הבית")
        assertEquals(listOf("דנה בדיקה"), FakeNet.tickets().map { s(it, "name") })
        assertEquals(0, Fs.pending(c)); assertTrue(Filter.unclear(c).isEmpty())
    }

    @Test fun aRejectedMessageWaitsAndIsJudgedWithTheNext() {
        FakeNet.gemini = { _, _, b -> 200 to if (b.contains("דחוף לי")) "request" else "noise" }
        write("דנה בדיקה", "דיברתי איתך אתמול")
        assertEquals("rejected", Filter.unclear(c).single().state)
        assertTrue(FakeNet.tickets().isEmpty())
        // the newer engine rejected it, so the other one was asked too
        assertEquals(listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite"), FakeNet.asked.map { it.second })
        write("דנה בדיקה", "דחוף לי תשובה")
        assertEquals(1, FakeNet.tickets().size); assertEquals(2, FakeNet.messages().count { s(it, "sender") == "דנה בדיקה" })
    }

    @Test fun anIdNumberIsNeverRejectedNorSent() {
        FakeNet.gemini = { _, _, _ -> 200 to "noise" }
        write("דנה בדיקה", "123456782")
        assertEquals("unclear", Filter.unclear(c).single().state)
        assertTrue(FakeNet.asked.none { it.third.contains("123456782") })
    }

    @Test fun theSameMessageTwiceIsOneMessage() {
        val at = now
        write("דנה בדיקה", "יש בור בכביש", at); write("דנה בדיקה", "יש בור בכביש", at)
        assertEquals(1, FakeNet.messages().count { s(it, "sender") == "דנה בדיקה" })
    }

    @Test fun withoutAConnectionNothingIsLost() {
        FakeNet.firestoreDown = true
        write("דנה בדיקה", "יש בור בכביש")
        assertEquals(1, Filter.waitingCount(c)); assertTrue(FakeNet.asked.isEmpty())
        FakeNet.firestoreDown = false
        write("דנה בדיקה", "מתי יתקנו?")
        // the wait after a failure is still on; it is over in five minutes
        noWait(); Filter.process(c)
        assertEquals(1, FakeNet.tickets().size); assertEquals(2, FakeNet.messages().count { s(it, "source") == "וואטסאפ עסקי" })
    }

    @Test fun busyAiWaitsAndEndsInUnclear() {
        FakeNet.gemini = { _, _, _ -> 503 to "" }
        write("דנה בדיקה", "יש בור בכביש")
        repeat(3) { assertEquals("later", Filter.unclear(c).single().state); noWait(); Filter.process(c) }
        assertEquals("later", Filter.unclear(c).single().state)
        noWait(); Filter.process(c)
        assertEquals("unclear", Filter.unclear(c).single().state)
        Filter.accept(c, "דנה בדיקה")
        assertEquals(1, FakeNet.tickets().size); assertTrue(Filter.unclear(c).isEmpty())
        assertEquals("a ticket the user approved is never archived by the app", 1, Archive.restored(c).size)
    }

    @Test fun aRequestTheFirstEngineMissedIsFoundByTheSecond() {
        FakeNet.gemini = { _, m, _ -> 200 to if (m.contains("3.1")) "request" else "noise" }
        write("דנה בדיקה", "דיברתי איתך אתמול")
        assertEquals(1, FakeNet.tickets().size)
        FakeNet.gemini = { _, m, _ -> 200 to if (m.contains("3.1")) "unclear" else "noise" }
        write("אבי בדיקה", "דיברתי איתך אתמול")
        assertEquals("unclear", Filter.unclear(c).single().state)
    }

    @Test fun theFirstAnswerIsKeptWhileTheSecondEngineIsBusy() {
        FakeNet.gemini = { _, m, _ -> if (m.contains("3.1")) 503 to "" else 200 to "noise" }
        write("דנה בדיקה", "דיברתי איתך אתמול")
        assertEquals("later", Filter.unclear(c).single().state); assertTrue(FakeNet.tickets().isEmpty())
        FakeNet.asked.clear(); FakeNet.gemini = { _, _, _ -> 200 to "noise" }
        noWait(); Filter.process(c)
        assertEquals(listOf("gemini-3.1-flash-lite"), FakeNet.asked.map { it.second })
        assertEquals("rejected", Filter.unclear(c).single().state)
    }

    @Test fun theSecondLookWaitsForAQuietMinute() {
        Filter.setQuietSec(c, 1); FakeNet.gemini = { _, _, _ -> 200 to "noise" }
        Filter.incoming(c, "דנה בדיקה", "דיברתי איתך אתמול", wa, now); Thread.sleep(1100); Filter.process(c)
        assertEquals(1, FakeNet.asked.size); assertEquals(1, Filter.waitingCount(c)); assertTrue(Filter.unclear(c).isEmpty())
        Filter.process(c); assertEquals(1, FakeNet.asked.size)
    }

    @Test fun aFinishedDailyQuotaIsRememberedUntilTheReset() {
        FakeNet.gemini = { _, m, _ -> if (m.contains("3.5")) 429 to "GenerateRequestsPerDayPerProjectPerModel" else 200 to "request" }
        write("דנה בדיקה", "יש בור בכביש"); write("אבי בדיקה", "יש בור בכביש")
        assertEquals(1, FakeNet.asked.count { it.second.contains("3.5") }); assertEquals(2, FakeNet.tickets().size)
        assertFalse(Ai.outOfQuota(c)); assertTrue(Ai.keyLine(c), Ai.keyLine(c).contains("3.5"))
        val n = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Jerusalem")).apply { timeInMillis = Ai.nextReset(1767000000000L) }
        assertEquals(10, n.get(java.util.Calendar.HOUR_OF_DAY)); assertTrue(Ai.usage(c), Ai.usage(c).contains("סינון, בדיקה ראשונה: 3"))
    }

    @Test fun aMailIsCheckedTwiceLikeWhatsApp() {
        FakeNet.gemini = { _, _, _ -> 200 to "noise" }
        Filter.incoming(c, "דנה בדיקה", "מייל: עדכון שבועי על מה שקורה", Profile.OUTLOOK, now); Filter.process(c)
        assertEquals(2, FakeNet.asked.size); assertEquals("rejected", Filter.unclear(c).single().state)
    }

    @Test fun groupsAreKnownByTheirMark() {
        val me = androidx.core.app.Person.Builder().setName("אני").build()
        fun note(title: String, by: String, group: Boolean): Boolean {
            val s = androidx.core.app.NotificationCompat.MessagingStyle(me).setGroupConversation(group)
                .addMessage("יש בור", now, androidx.core.app.Person.Builder().setName(by).build())
            if (group) s.setConversationTitle(title)
            val n = androidx.core.app.NotificationCompat.Builder(c, "x").setSmallIcon(android.R.drawable.ic_menu_call).setContentTitle(title).setStyle(s).build()
            n.extras.putCharSequence(android.app.Notification.EXTRA_TITLE, title)
            return WaListener.isGroup(n, androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n))
        }
        assertTrue(note("קבוצה בדיקה", "דנה בדיקה", true)); assertTrue(note("קבוצה בדיקה: +972 50-000-0000", "+972 50-000-0000", false))
        assertFalse(note("+972 50-000-0000", "+972 50-000-0000", false)); assertFalse(note("דנה: גינון", "דנה: גינון", false)); assertFalse(note("דנה בדיקה", "דנה", false))
    }

    @Test fun movingFromVersion58() {
        val o = JSONObject()
        fun put(k: String, group: Boolean, why: String) = o.put(k, JSONObject().put("sender", k).put("pkg", wa).put("state", "unclear").put("expire", now + 86_400_000L).put("group", group).put("why", why)
            .put("msgs", JSONArray().put(JSONObject().put("t", "דיברתי איתך אתמול").put("at", now).put("pkg", wa))))
        put("קבוצה: אבי", true, "x"); put("דנה בדיקה", false, "לא נראתה בקשה, אבל הבדיקה השנייה לא הצליחה כרגע"); put("גיל בדיקה", false, "לא ברור")
        c.getSharedPreferences("crmnew_filter", 0).edit().putString("pending", o.toString()).commit()
        FakeNet.gemini = { _, _, _ -> 200 to "noise" }
        Filter.process(c)
        assertEquals(mapOf("גיל בדיקה" to "unclear", "דנה בדיקה" to "rejected"), Filter.unclear(c).associate { it.sender to it.state })
    }

    @Test fun aClosedArchivedTicketComesBack() {
        write("דנה בדיקה", "יש בור בכביש")
        val id = Fs.tickets(c)!!.single().id
        assertTrue(Fs.updateTicket(c, id, mapOf("status" to "closed", "archived" to true, "summary" to "בור בכביש")))
        assertTrue(Fs.tickets(c)!!.single().archived)
        write("דנה בדיקה", "הבור עדיין שם")
        val t = Fs.tickets(c)!!.single()
        assertEquals("new", t.status); assertFalse(t.archived)
    }

    @Test fun thePaidKeyStepsInOnlyWhenTheFreeOneIsSilent() {
        Ai.setPaidKey(c, "paid")
        write("אבי בדיקה", "יש בור בכביש")
        assertEquals(listOf("free"), FakeNet.asked.map { it.first })
        FakeNet.asked.clear(); FakeNet.gemini = { k, _, _ -> if (k == "free") 503 to "" else 200 to "request" }
        write("דנה בדיקה", "יש בור בכביש")
        assertEquals(listOf("free", "free", "paid"), FakeNet.asked.map { it.first }); assertEquals(2, FakeNet.tickets().size)
        // no balance: it rests, and the message waits instead of being lost
        FakeNet.asked.clear(); FakeNet.gemini = { k, _, _ -> if (k == "paid") 402 to "" else 503 to "" }
        write("גיל בדיקה", "יש בור בכביש")
        assertTrue(Ai.paidPaused(c)); assertTrue(Ai.keyLine(c), Ai.keyLine(c).contains("402")); assertEquals("later", Filter.unclear(c).single().state)
        // without a free key the paid one does everything
        Ai.setGeminiKey(c, ""); Ai.setPaidKey(c, "paid2"); FakeNet.asked.clear(); FakeNet.gemini = { _, _, _ -> 200 to "request" }
        write("רון בדיקה", "יש בור בכביש")
        assertEquals("paid2", FakeNet.asked.first().first)
    }

    @Test fun anOpenChatIsReadOnlyWhenTurnedOnAndNeverOpensATicket() {
        Filter.fromScreen(c, "דנה בדיקה", listOf("יש בור בכביש" to now), wa); Filter.process(c)
        Filter.setOpenChat(c, true)
        Filter.fromScreen(c, "דנה בדיקה", listOf("יש בור בכביש" to now), wa); Filter.process(c)
        assertTrue("never on the free key", FakeNet.asked.isEmpty())
        Ai.setPaidKey(c, "paid")
        Filter.fromScreen(c, "דנה בדיקה", listOf("יש בור בכביש" to now, "ישן" to now - 2 * 86_400_000L), wa); Filter.process(c)
        assertEquals(listOf("יש בור בכביש"), Filter.unclear(c).single().msgs.map { it.first }); assertTrue(FakeNet.tickets().isEmpty())
        FakeNet.gemini = { _, _, _ -> 200 to "noise" }
        Filter.fromScreen(c, "אבי בדיקה", listOf("נתראה בערב אצל אמא" to now), wa); Filter.process(c)
        assertEquals(1, Filter.unclear(c).size)
    }

    @Test fun aManagerTaskWaitsForTheConnection() {
        FakeNet.firestoreDown = true
        val at = now
        Tasks.fromManager(c, "להכין דוח", "wa", "מנהל בדיקה", at)
        FakeNet.firestoreDown = false
        Tasks.fromManager(c, "להכין דוח", "wa", "מנהל בדיקה", at)
        Tasks.flush(c); Tasks.flush(c)
        assertEquals(listOf("להכין דוח"), FakeNet.docs.filterKeys { it.contains("/tasks/") }.values.map { s(it.getJSONObject("fields"), "text") })
    }

    @Test fun theSheetSaysWhyItFailed() {
        SheetSync.set(c, "https://script.google.com/x", "1")
        FakeNet.sheet = { 200 to "<html>sign in</html>" }
        assertFalse(SheetSync.sync(c)); assertTrue(SheetSync.status(c), SheetSync.status(c).contains("לאשר שוב"))
        FakeNet.sheet = { 404 to "" }
        assertFalse(SheetSync.sync(c)); assertTrue(SheetSync.status(c).contains("404"))
        FakeNet.sheet = { 200 to "{\"ok\":true}" }
        assertTrue(SheetSync.sync(c)); assertFalse(SheetSync.status(c).contains("לא הצליח"))
    }

    @Test fun theBackupHoldsNoKeysAndComesBack() {
        Ai.setPaidKey(c, "paid"); Ai.setRules(c, "כלל"); Filter.setFamily(c, setOf("אמא")); Filter.setReopenDays(c, 9)
        val f = Backup.make(c)
        assertFalse(f.contains("\"free\"") || f.contains("\"paid\"") || f.contains("refresh"))
        c.getSharedPreferences("crmnew_filter", 0).edit().clear().commit(); Ai.setRules(c, "")
        assertTrue(Backup.put(c, f)); assertEquals(setOf("אמא"), Filter.family(c)); assertEquals(9, Filter.reopenDays(c)); assertEquals("כלל", Ai.rules(c))
        assertFalse(Backup.put(c, "{}")); assertFalse(Backup.put(c, "x"))
    }

    @Test fun aDepartmentIsRemindedAfterItsDays() {
        write("דנה בדיקה", "יש בור בכביש")
        val id = Fs.tickets(c)!!.single().id
        Fs.updateTicket(c, id, mapOf("status" to "dept", "deptAt" to now - 3 * 86_400_000L, "deptId" to "d1"))
        val t = Fs.tickets(c)!!.single()
        val on = Fs.Dept("d1", "תשתיות", "רון", "0500000000", 3, true, 1)
        assertEquals(on, DeptRemind.deptOf(t, listOf(on)))
        assertTrue(DeptRemind.due(t, on, 0, now))
        assertFalse(DeptRemind.due(t, on.copy(auto = false), 0, now)); assertFalse(DeptRemind.due(t, on.copy(days = 4), 0, now)); assertFalse(DeptRemind.due(t, on, now, now))
        // sent again: counted from the start
        Fs.updateTicket(c, id, mapOf("status" to "work")); Fs.updateTicket(c, id, mapOf("status" to "dept"))
        assertFalse(DeptRemind.due(Fs.tickets(c)!!.single(), on, 0, now))
    }

    @Test fun aVoiceMessageIsSavedAtOnceAndJoinsWithItsWords() {
        write("דנה בדיקה", "יש בור בכביש")
        val at = now; val voice = "🎤 הודעה קולית (0:12)"
        Filter.incoming(c, "דנה בדיקה", voice, wa, at, hold = true); Filter.process(c)
        assertEquals(1, Filter.waitingCount(c)); assertEquals(1, FakeNet.messages().count { s(it, "sender") == "דנה בדיקה" })
        Filter.voiceDone(c, "דנה בדיקה", voice, wa, at, "$voice: מתי יתקנו")
        assertEquals(0, Filter.waitingCount(c)); assertTrue(FakeNet.messages().any { s(it, "text").endsWith("מתי יתקנו") })
        assertEquals(1, FakeNet.tickets().size)
        // from someone new, without words: it waits for the user
        Filter.incoming(c, "אבי בדיקה", voice, wa, at, hold = true); Filter.voiceDone(c, "אבי בדיקה", voice, wa, at, ""); Filter.process(c)
        assertEquals("unclear", Filter.unclear(c).single().state)
    }

    @Test fun familyIsNeverTaken() {
        Filter.setFamily(c, setOf("אמא")); write("אמא", "יש בור בכביש"); Filter.setOpenChat(c, true)
        Filter.fromScreen(c, "אמא", listOf("יש בור בכביש" to now), wa); Filter.process(c)
        assertTrue(FakeNet.asked.isEmpty()); assertEquals(0, Filter.waitingCount(c))
    }

    @Test fun theListIsNotReadAgainForNothing() {
        write("דנה בדיקה", "יש בור בכביש")
        val a = Fs.tickets(c)!!; FakeNet.docs.keys.filter { it.contains("/tickets/") }.forEach { FakeNet.docs.remove(it) }
        assertEquals(a, Fs.tickets(c)); assertEquals(0, Fs.tickets(c, whole = true)!!.size)
    }

    @Test fun theScreensOpen() {
        c.getSharedPreferences("crmnew_profile", 0).edit().putBoolean("wizard", true).putBoolean("wizardDone", true).commit()
        c.getSharedPreferences("crmnew", 0).edit().putBoolean("openSettings", true).commit()
        Ai.setPaidKey(c, "paid")
        val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        a.pause()
        Robolectric.buildActivity(SignInActivity::class.java).setup()
        write("דנה בדיקה", "יש בור בכביש")
        val i = android.content.Intent(c, TicketActivity::class.java).putExtra("id", Fs.tickets(c)!!.single().id)
        Robolectric.buildActivity(TicketActivity::class.java, i).setup().pause()
    }
}
