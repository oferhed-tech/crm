package com.oferhed.crmnew

import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

/** Version 60: recordings again, the order, the name, and a new person's phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SixtyTest : Base() {
    private val dana = "דנה בדיקה"
    private val mark = "🎤 הודעה קולית (0:10)"
    private fun prefs() = c.getSharedPreferences("crmnew", 0)
    private fun all(v: View): List<View> = if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf(v)
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun wait(what: String, ok: () -> Boolean) { repeat(100) { shadowOf(Looper.getMainLooper()).idle(); if (ok()) return; Thread.sleep(50) }; fail(what) }
    private fun modeOff() = Fs::class.java.getDeclaredField("modeCache").apply { isAccessible = true }.set(Fs, null)
    private fun userPhone() { prefs().edit().clear().putString("mode", "users").putString("uid", "u").putString("refresh", "r").putString("email", "x@example.com").commit(); modeOff(); Fs.mode(c) }
    private fun engines() = synchronized(FakeNet.asked) { FakeNet.asked.map { it.second } }
    private fun sound(n: Int): Uri = Uri.parse("content://rec/$n").also { shadowOf(c.contentResolver).registerInputStreamSupplier(it) { "sound".repeat(400).byteInputStream() } }

    // ---------- recordings ----------

    @Test fun theEngineForRecordingsGoesFirstAndTheLightOnesAreItsBackup() {
        val f = java.io.File(c.cacheDir, "a").apply { writeText("sound".repeat(400)) }
        FakeNet.scribe = { 200 to "יש בור ברחוב" }
        assertEquals("יש בור ברחוב", Ai.transcribe(c, f, "audio/ogg").words); assertEquals(listOf("gemini-transcribe-1"), engines())
        FakeNet.asked.clear(); FakeNet.scribe = { 429 to "quota" }; FakeNet.text = { "מילים מהגיבוי" }
        assertEquals("מילים מהגיבוי", Ai.transcribe(c, f, "audio/ogg").words); assertEquals("gemini-transcribe-1", engines()[0]); assertTrue(engines().size > 1)
        FakeNet.asked.clear(); Ai.transcribe(c, f, "audio/amr"); assertFalse("gemini-transcribe-1" in engines())
    }

    @Test fun aCallsWordsGoInAtOnceAndItsSummaryLater() {
        write(dana, "יש בור בכביש"); val t = tickets().single(); val uri = sound(1)
        val text = "📞 שיחה מוקלטת (2:00 דק')\n${CallRecs.NONE}\n[הקלטה] $uri"
        Fs.enqueue(c, listOf(Fs.item(dana, text, "callrec", now, t.id))); Fs.flush(c)
        fun line() = Fs.ticketMessages(c, t.id)!!.first { it.text.contains("[הקלטה]") }
        FakeNet.scribe = { 200 to "שלום, הבור עדיין שם" }; FakeNet.gemini = { _, _, _ -> 503 to "" }
        val id = line().id
        Later.retryCall(c, line()); Later.process(c)
        assertTrue(line().text, line().text.contains("הבור עדיין שם") && line().text.contains(Later.SUMMARY)); assertTrue(Later.state(c, id), Later.state(c, id).startsWith("תומלל. הסיכום"))
        FakeNet.gemini = { _, _, _ -> 200 to "request" }; FakeNet.text = { "{\"line\":\"בור\",\"summary\":\"ביקשה לתקן את הבור.\"}" }
        Later.retryCall(c, line()); Later.process(c)
        assertTrue(line().text, line().text.contains("סיכום: ביקשה לתקן") && line().text.contains("הבור עדיין שם") && !line().text.contains(Later.SUMMARY)); assertEquals("✓ תומלל", Later.state(c, id))
        // a new press that fails leaves the old words
        FakeNet.scribe = { 503 to "" }; FakeNet.gemini = { _, _, _ -> 503 to "" }; val before = line().text
        Later.retryCall(c, line()); Later.process(c); assertEquals(before, line().text); assertTrue(Later.state(c, id).contains("ניסיון נוסף"))
    }

    @Test fun aVoiceMessageThatIsWrittenOutCanBeWrittenAgain() {
        val at = now; val old = "$mark: מילים לא נכונות"
        Fs.enqueue(c, listOf(Fs.item(dana, "שלום", wa, at - 1000))); Fs.flush(c); val t = tickets().single()
        Fs.enqueue(c, listOf(Fs.item(dana, old, wa, at, t.id))); Fs.flush(c)
        val m = Fs.ticketMessages(c, t.id)!!.first { it.text == old }
        // the app does not know where the recording is
        Later.retryVoice(c, m.id, dana, old, wa, at); Later.process(c)
        assertTrue(Later.state(c, m.id).isNotEmpty()); assertTrue(Fs.ticketMessages(c, t.id)!!.any { it.text == old })
        VoiceNotes.keep(c, m.id, sound(2)); FakeNet.scribe = { 200 to "המילים הנכונות" }
        Later.retryVoice(c, m.id, dana, old, wa, at); Later.process(c)
        val now = Fs.ticketMessages(c, t.id)!!.map { it.text }; assertTrue(now.toString(), "$mark: המילים הנכונות" in now && old !in now)
    }

    // ---------- the main screen ----------

    @Test fun orderTitleSearchAndTheUnclearScreen() {
        Profile.setWizardDone(c); Profile.setMe(c, "דני כהן")
        write("ישנה בדיקה", "עץ נפל ברחוב", now - 7_200_000); write("חדשה בדיקה", "אין תאורה", now - 3_600_000)
        FakeNet.gemini = { _, _, _ -> 200 to "noise" }; write("רעש בדיקה", "בוקר טוב לכולם")
        write("קולית בדיקה", mark)
        val a = Robolectric.buildActivity(MainActivity::class.java, Intent()).setup().get(); val root = a.window.decorView
        wait("list") { texts(root).any { it.contains("ישנה בדיקה") } }
        val l = texts(root); assertTrue("המוקד של דני" in l)
        assertTrue(l.indexOfFirst { it.contains("חדשה בדיקה") } < l.indexOfFirst { it.contains("ישנה בדיקה") })
        assertTrue(l.any { it.contains("החדשות ביותר") }); assertTrue(l.none { it.contains("רעש בדיקה") || it.contains("קולית בדיקה") })
        wait("button") { texts(root).any { it.startsWith("לא ברור · 1") } }
        all(root).filterIsInstance<TextView>().first { it.text.startsWith("לא ברור ·") }.performClick()
        wait("unclear") { texts(root).any { it.contains("קולית בדיקה") } }
        assertTrue(texts(root).any { it.startsWith("↻ תמלל שנית") }); assertTrue(texts(root).none { it.contains("רעש בדיקה") })
        all(root).filterIsInstance<TextView>().first { it.text.startsWith("נפסלו") }.performClick()
        assertTrue(texts(root).any { it.contains("רעש בדיקה") }); a.onBackPressed()
        wait("back") { texts(root).any { it.contains("חדשה בדיקה") } }
        val m = all(root).first { it.contentDescription == "חיפוש" }; m.performClick(); assertTrue(all(root).filterIsInstance<android.widget.EditText>().any { it.parent.let { p -> (p as View).visibility == View.VISIBLE } })
    }

    // ---------- the first system stays as it was ----------

    @Test fun theFirstSystemKeepsItsNameAndADeletedDepartment() {
        assertEquals("המוקד של עופר", Profile.title(c)); assertTrue(Profile.isMe(c, "עופר"))
        c.getSharedPreferences("crmnew_profile", 0).edit().clear().putString("me", "עופר כהן").commit()
        assertEquals("המוקד של עופר", Profile.title(c)); assertTrue(Profile.isMe(c, "עופר") && Profile.isMe(c, "עופר כהן"))
        Profile.setMe(c, "דני"); assertTrue(Profile.isMe(c, "עופר") && Profile.isMe(c, "עופר כהן") && Profile.isMe(c, "דני"))
        Fs.depts(c); val d = Fs.depts(c)!!; assertTrue(d.size > 15); assertTrue(Fs.deleteDept(c, d.last().id))
        assertEquals(d.size - 1, Fs.depts(c)!!.size)
        val before = FakeNet.docs.size; assertFalse(Fs.deleteMine(c)); assertEquals(before, FakeNet.docs.size)
        assertTrue(FakeNet.docs.keys.none { it.contains("/settings/") || it.contains("/users/") })
        assertFalse(Fs.saveCloud(c, mapOf("sheet" to "x"))); assertTrue(FakeNet.docs.keys.none { it.contains("/settings/") })
    }

    // ---------- a new person ----------

    @Test fun nothingIsWrittenBeforeTheChoiceOfDepartments() {
        userPhone(); assertEquals("המוקד שלי", Profile.title(c)); assertFalse(Profile.isMe(c, "עופר"))
        assertEquals(0, Fs.depts(c)!!.size); assertTrue(FakeNet.docs.isEmpty())
        Fs.pickDepts(c, "empty"); assertEquals(0, Fs.depts(c)!!.size); assertTrue(Fs.deptsMade(c)); assertTrue(FakeNet.docs.keys.none { it.contains("/departments/") })
    }

    @Test fun theSecondPhoneGetsTheSameDepartmentsAndSheet() {
        userPhone(); Fs.pickDepts(c, "city"); val d = Fs.depts(c)!!; assertTrue(d.size >= 15); assertEquals(15, d.count { it.parent.isEmpty() })
        assertTrue(FakeNet.docs.keys.all { "/hamoked-users/" in it && "/users/u/" in it })
        for (x in d) assertTrue(Fs.deleteDept(c, x.id)); assertEquals(0, Fs.depts(c)!!.size)
        assertTrue(Fs.saveCloud(c, mapOf("sheet" to "s1", "sheetUrl" to "https://x")))
        // another phone of the same user
        c.getSharedPreferences("crmnew_usersheet", 0).edit().clear().commit(); userPhone(); assertFalse(Fs.deptsMade(c))
        assertTrue(Fs.loadCloud(c)); assertTrue(Fs.deptsMade(c)); assertEquals(0, Fs.depts(c)!!.size); assertEquals("s1", UserSheet.id(c))
    }

    @Test fun deletingTakesOnlyThisUsersDocuments() {
        userPhone(); Fs.pickDepts(c, "city"); Fs.depts(c); write(dana, "יש בור בכביש"); assertEquals(1, tickets().size)
        val other = "projects/hamoked-users/databases/(default)/documents/users/z/tickets/t"; FakeNet.docs[other] = org.json.JSONObject().put("name", other).put("fields", org.json.JSONObject())
        val invite = "projects/hamoked-users/databases/(default)/documents/invites/x@example.com"; FakeNet.docs[invite] = org.json.JSONObject().put("name", invite)
        assertTrue(Fs.deleteMine(c)); assertEquals(setOf(other, invite), FakeNet.docs.keys.toSet())
    }

    @Test fun aRemovedUserIsToldSoAndNoConnectionIsNotRemoval() {
        userPhone(); Profile.setWizardDone(c); FakeNet.blocked = true
        val a = Robolectric.buildActivity(MainActivity::class.java, Intent()).setup().get(); val root = a.window.decorView
        val chk = MainActivity::class.java.getDeclaredMethod("checkAccess").apply { isAccessible = true }
        wait("removed") { chk.invoke(a); texts(root).any { it.contains("הוצא מרשימת המוזמנים") } }
        val show = MainActivity::class.java.getDeclaredMethod("show", String::class.java).apply { isAccessible = true }
        show.invoke(a, "settings"); wait("settings") { "מחיקת הנתונים שלי" in texts(root) }
        val t = texts(root); assertTrue(t.any { it.contains("הפניות שלך שמורות באזור שלך") }); assertTrue(t.none { it.contains("רק אתה רואה") || it.contains("נעול") })
        all(root).filterIsInstance<TextView>().first { it.text.toString() == "מחיקת הנתונים שלי" }.performClick()
        val d1 = ShadowAlertDialog.getLatestAlertDialog(); d1.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertNotSame(d1, ShadowAlertDialog.getLatestAlertDialog())
    }

    @Test fun theFirstSystemHasNoSignOutOrDelete() {
        Profile.setWizardDone(c); val a = Robolectric.buildActivity(MainActivity::class.java, Intent()).setup().get()
        MainActivity::class.java.getDeclaredMethod("show", String::class.java).apply { isAccessible = true }.invoke(a, "settings")
        val t = texts(a.window.decorView); assertTrue(t.none { it == "מחיקת הנתונים שלי" || it == "יציאה מהחשבון" })
        ShadowAlertDialog.reset(); Account.leave(a); Account.deleteAll(a); assertNull(ShadowAlertDialog.getLatestAlertDialog())
    }

    private fun walk(): List<List<String>> {
        val a = Robolectric.buildActivity(WizardActivity::class.java, Intent()).setup().get()
        val step = WizardActivity::class.java.getDeclaredField("step").apply { isAccessible = true }; val draw = WizardActivity::class.java.getDeclaredMethod("draw").apply { isAccessible = true }
        val n = WizardActivity::class.java.getDeclaredMethod("getSTEPS").apply { isAccessible = true }.invoke(a) as Int
        return (0 until n).map { step.setInt(a, it); draw.invoke(a); texts(a.window.decorView) }
    }

    @Test fun everyPageOfTheWizard() {
        val old = walk(); assertEquals(9, old.size); assertTrue(old.none { p -> p.any { it.contains("רשימה של עירייה") } })
        userPhone(); val p = walk(); assertEquals(10, p.size)
        val family = p.indexOfFirst { "משפחה וחברים" in it }; val allow = p.indexOfFirst { x -> x.any { it.contains("וואטסאפ רגיל") } }
        assertTrue(family in 0 until allow); assertTrue(p[allow].any { it.contains("הגדרה מוגבלת") } && p[allow].any { it.contains("וואטסאפ עסקי") })
        assertTrue(p[2].any { it.contains("חיבור ישיר") } && p[2].any { it.contains("רק מההתראות") })
        assertTrue(p.any { x -> x.any { it.contains("רשימה ריקה") } } && p.any { x -> "בדיקת המפתח" in x && "פתיחת הדף של המפתח" in x })
    }
}
