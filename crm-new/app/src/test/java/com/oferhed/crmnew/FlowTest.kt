package com.oferhed.crmnew

import android.content.Context
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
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
class FlowTest {
    private lateinit var c: Context
    private val wa = "com.whatsapp.w4b"
    private val now get() = System.currentTimeMillis()

    @Before fun start() {
        FakeNet.install(); FakeNet.reset()
        c = RuntimeEnvironment.getApplication()
        c.getSharedPreferences("crmnew", 0).edit().clear().putString("uid", "u").putString("refresh", "r").commit()
        // the objects live as long as the test run: nothing of the last test stays
        for ((n, v) in listOf("list" to null, "index" to null, "modeCache" to null)) Fs::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Fs, v)
        (Fs::class.java.getDeclaredField("dirty").apply { isAccessible = true }.get(Fs) as MutableMap<*, *>).clear()
        (Ai::class.java.getDeclaredField("resting").apply { isAccessible = true }.get(Ai) as MutableMap<*, *>).clear()
        for (p in listOf("crmnew_filter", "crmnew_ai", "crmnew_archive", "crmnew_tasks", "crmnew_dept", "crmnew_sheet", "crmnew_walog")) c.getSharedPreferences(p, 0).edit().clear().commit()
        Filter.setQuietMin(c, 0)
        Ai.setGeminiKey(c, "free")
    }

    private fun write(who: String, text: String, at: Long = now) { Filter.incoming(c, who, text, wa, at); Filter.process(c) }
    private fun s(o: JSONObject, k: String) = o.optJSONObject(k)?.optString("stringValue") ?: ""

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
        // the light model rejected it, so the strong one was asked too
        assertEquals(2, FakeNet.asked.map { it.second }.distinct().size)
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
        val f = c.getSharedPreferences("crmnew_filter", 0); val all = JSONObject(f.getString("pending", "{}")!!)
        all.keys().forEach { all.getJSONObject(it).remove("retryAt") }; f.edit().putString("pending", all.toString()).commit()
        Filter.process(c)
        assertEquals(1, FakeNet.tickets().size); assertEquals(2, FakeNet.messages().count { s(it, "source") == "וואטסאפ עסקי" })
    }

    @Test fun busyAiEndsInUnclearAfterThreeTries() {
        FakeNet.gemini = { _, _, _ -> 503 to "" }
        write("דנה בדיקה", "יש בור בכביש")
        repeat(2) {
            val f = c.getSharedPreferences("crmnew_filter", 0); val all = JSONObject(f.getString("pending", "{}")!!)
            all.keys().forEach { all.getJSONObject(it).remove("retryAt") }; f.edit().putString("pending", all.toString()).commit()
            Filter.process(c)
        }
        assertEquals("unclear", Filter.unclear(c).single().state)
        Filter.accept(c, "דנה בדיקה")
        assertEquals(1, FakeNet.tickets().size); assertTrue(Filter.unclear(c).isEmpty())
        assertEquals("a ticket the user approved is never archived by the app", 1, Archive.restored(c).size)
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

    @Test fun thePaidKeyGoesFirstAndFallsBack() {
        Ai.setPaidKey(c, "paid")
        write("אבי בדיקה", "יש בור בכביש")
        assertEquals("paid", FakeNet.asked.first().first); assertFalse(Ai.paidPaused(c))
        FakeNet.asked.clear(); FakeNet.gemini = { k, _, _ -> if (k == "paid") 402 to "" else 200 to "request" }
        write("דנה בדיקה", "יש בור בכביש")
        assertEquals(listOf("paid", "free"), FakeNet.asked.map { it.first }); assertTrue(Ai.paidPaused(c))
        assertEquals(2, FakeNet.tickets().size)
        FakeNet.asked.clear(); write("גיל בדיקה", "יש בור בכביש")
        assertTrue(FakeNet.asked.all { it.first == "free" })
        assertTrue(Ai.keyLine(c), Ai.keyLine(c).contains("402"))
    }

    @Test fun anOpenChatIsReadOnlyWhenTurnedOnAndNeverOpensATicket() {
        Filter.fromScreen(c, "דנה בדיקה", listOf("יש בור בכביש" to now), wa); Filter.process(c)
        assertTrue(FakeNet.asked.isEmpty())
        Filter.setOpenChat(c, true)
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
