package com.oferhed.crmnew

import android.net.Uri
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The user's own answers, the line "מצב עכשיו", and recordings that wait for their words. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReplyTest : Base() {
    private val dana = "דנה בדיקה"
    private fun due(key: String = "wa") {
        val p = c.getSharedPreferences("crmnew_journal", 0); val o = JSONObject(p.getString(key, "{}")!!)
        o.keys().asSequence().toList().forEach { k -> if (key == "wa") o.getJSONObject(k).put("due", 0) else o.put(k, 0) }; p.edit().putString(key, o.toString()).commit() }
    private fun idx() = Fs.indexOrNull(c)!!.values.first { it.name == dana }
    private fun ticket() = Fs.ticket(c, idx().id)!!
    private fun says(state: String, dept: String = "", line: String = "עניתי לתושבת") { FakeNet.text = { b -> if (b.contains("[התושב]") || b.contains("אני: ")) JSONObject().put("line", line).put("state", state).put("dept", dept).put("now", "המצב עכשיו").toString() else null } }
    private fun reply(text: String, at: Long = now) { assertTrue(Said.save(c, idx(), listOf(Fs.Shared(Profile.myLabel(c), text, at)), "וואטסאפ מהמסך", mail = false) > 0); due(); Journal.process(c) }
    private fun lines() = FakeNet.messages().filter { s(it, "source") == Fs.LOG && s(it, "kind") == "wa" }.map { s(it, "text") }

    @Test fun anAnswerMovesTheTicketToWaitingAndBack() {
        write(dana, "יש בור בכביש"); says("wait")
        reply("באיזה רחוב זה?")
        assertEquals("res", ticket().status); assertEquals(listOf("עניתי לתושבת"), lines()); assertEquals("המצב עכשיו", ticket().now)
        assertTrue(Auto.back(c, idx().id)); assertEquals("work", ticket().status)
        // the same words do not move it again
        val o = JSONObject().put("since", now).put("tries", 0).put("due", 0).put("msgs", org.json.JSONArray().put(JSONObject().put("t", "באיזה רחוב זה?").put("at", now - 1000)))
        c.getSharedPreferences("crmnew_journal", 0).edit().putString("wa", JSONObject().put(idx().id, o).toString()).commit(); Journal.process(c)
        assertEquals("work", ticket().status)
    }

    @Test fun anAnswerMovesToADepartmentButNotOverTheUsersChoice() {
        assertTrue(Fs.saveDept(c, Fs.Dept("d1", "תאורה", "", "", 3, false, 1))); assertTrue(Fs.saveDept(c, Fs.Dept("d2", "גינון", "", "", 3, false, 2)))
        write(dana, "הפנס לא עובד"); says("dept", "תאורה"); reply("העברתי לתאורה")
        assertEquals("dept", ticket().status); assertEquals("תאורה", ticket().div)
        assertTrue(Fs.updateTicket(c, idx().id, mapOf("status" to "work", "div" to "גינון", "divManual" to true)))
        c.getSharedPreferences("crmnew_journal", 0).edit().clear().commit()
        Thread.sleep(20); reply("העברתי שוב לתאורה")
        assertEquals("גינון", ticket().div); assertEquals("work", ticket().status)
    }

    @Test fun nothingClosesWithoutTheUser() {
        write(dana, "יש בור בכביש"); says("done"); reply("הבור תוקן, יום טוב")
        assertNotEquals("closed", ticket().status); assertTrue(ticket().solved)
    }

    @Test fun oneTalkIsOneLine() {
        write(dana, "יש בור בכביש"); says("none", line = "שורה ראשונה"); reply("בודק")
        says("none", line = "שורה מעודכנת"); reply("נשלח צוות", now + 1000)
        assertEquals(listOf("שורה מעודכנת"), lines())
    }

    @Test fun aSharedAnswerThatWasSentAsItIsIsNotReadByTheAi() {
        write(dana, "יש בור בכביש"); Hazard.opened(c, ticket(), "שלום דנה, הנושא בטיפול."); FakeNet.asked.clear()
        assertTrue(Said.save(c, idx(), listOf(Fs.Shared(Profile.myLabel(c), "שלום דנה, הנושא בטיפול.", now)), "וואטסאפ מהמסך", mail = false) > 0)
        assertEquals("{}", c.getSharedPreferences("crmnew_journal", 0).getString("wa", "{}"))
    }

    // ---------- recordings ----------

    private fun jobs() = org.json.JSONArray(c.getSharedPreferences("crmnew_later", 0).getString("jobs", "[]"))
    private fun hurry() { val a = jobs(); for (i in 0 until a.length()) a.getJSONObject(i).put("due", 0); c.getSharedPreferences("crmnew_later", 0).edit().putString("jobs", a.toString()).commit() }

    @Test fun wordsTakeThePlaceOfTheRecording() {
        write(dana, "יש בור בכביש"); val uri = Uri.parse("content://rec/1"); val at = now
        shadowOf(c.contentResolver).registerInputStreamSupplier(uri) { "sound".repeat(400).byteInputStream() }
        val text = "📞 שיחה מוקלטת\n${Later.WAITS}\n[הקלטה] $uri"
        Fs.enqueue(c, listOf(Fs.item(dana, text, "callrec", at, idx().id))); Fs.flush(c)
        FakeNet.gemini = { _, _, _ -> 503 to "" }
        Later.add(c, "call", dana, text, "callrec", at, uri, "audio/mp4", "📞 שיחה מוקלטת", tried = true)
        hurry(); Later.process(c)
        assertEquals(1, jobs().length()); assertEquals(2, jobs().getJSONObject(0).getInt("tries"))
        assertTrue(FakeNet.messages().any { s(it, "text") == text })
        Ai::class.java.getDeclaredField("resting").apply { isAccessible = true }.let { (it.get(Ai) as MutableMap<*, *>).clear() }
        FakeNet.gemini = { _, _, _ -> 200 to "request" }; FakeNet.text = { "בקצרה: ביקשה לתקן\nסיכום: הבור עדיין שם\nתמלול:\nשלום" }
        hurry(); Later.process(c)
        assertEquals(0, jobs().length())
        val m = FakeNet.messages().filter { s(it, "source") == "שיחה מוקלטת" }.map { s(it, "text") }
        assertEquals(1, m.size); assertTrue(m[0], m[0].contains("הבור עדיין שם") && m[0].contains("[הקלטה] $uri") && !m[0].contains(Later.WAITS))
    }

    @Test fun afterTwelveHoursItStopsAndCanBeTriedByHand() {
        val at = now; val uri = Uri.parse("content://rec/2")
        Later.add(c, "voice", dana, "🎤 הודעה קולית (0:10)", wa, at, uri, "audio/ogg", "🎤 הודעה קולית (0:10)", tried = true)
        val a = jobs(); a.getJSONObject(0).put("since", at - 13 * 3_600_000L).put("tries", 7).put("due", 0)
        c.getSharedPreferences("crmnew_later", 0).edit().putString("jobs", a.toString()).commit()
        shadowOf(c.contentResolver).registerInputStreamSupplier(uri) { "sound".repeat(400).byteInputStream() }
        FakeNet.gemini = { _, _, _ -> 503 to "" }; Later.process(c)
        val id = Later.idOf(dana, "🎤 הודעה קולית (0:10)", wa, at)
        assertTrue(Later.state(c, id), Later.state(c, id).startsWith("לא תומלל"))
        FakeNet.scribe = { 200 to "יש בור" }; Later.retryVoice(c, id, dana, "🎤 הודעה קולית (0:10)", wa, at); Later.process(c)
        assertEquals(0, jobs().length())
    }

    @Test fun aVoiceMessageInUnclearIsJudgedAgainWithItsWords() {
        FakeNet.gemini = { _, _, b -> 200 to if (b.contains("בור")) "request" else "noise" }
        val v = "🎤 הודעה קולית (0:10)"; val at = now
        Filter.incoming(c, dana, v, wa, at); Filter.process(c)
        assertEquals("unclear", Filter.unclear(c).single().state)
        assertTrue(Filter.words(c, dana, v, at, "$v: יש בור ענק")); Filter.process(c)
        assertEquals(1, FakeNet.tickets().size)
    }
}
