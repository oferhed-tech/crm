package com.oferhed.crmnew

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

/** The screens open and show what they should, with made-up tickets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreensTest : Base() {
    private fun all(v: View): List<View> = if (v is ViewGroup) listOf(v) + (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf(v)
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown || true }.map { it.text.toString() }
    private fun wait(what: String, ok: () -> Boolean) { repeat(100) { shadowOf(Looper.getMainLooper()).idle(); if (ok()) return; Thread.sleep(50) }; fail(what) }

    @Test fun theMainScreenWithAHazardAQuestionAndTheSettings() {
        Profile.setWizardDone(c); Profile.setMe(c, "אני")
        write("דנה בדיקה", "יש בור ברחוב הרצל 10"); write("אבי בדיקה", "בור ברחוב הרצל 14, מסוכן")
        val a = Robolectric.buildActivity(MainActivity::class.java, Intent()).setup().get(); val root = a.window.decorView
        wait("the hazard line") { texts(root).any { it.contains("2 תושבים דיווחו") && it.contains("הרצל") } }
        all(root).filterIsInstance<TextView>().first { it.text.contains("2 תושבים דיווחו") }.performClick()
        val d = ShadowAlertDialog.getLatestAlertDialog(); assertTrue(texts(d.window!!.decorView).any { it.contains("דנה בדיקה") }); d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        wait("linked") { tickets().all { it.hazard.isNotEmpty() } }
        wait("the linked line") { texts(root).any { it.contains("🔗") && it.contains("2 תושבים") } }
        FakeNet.text = { "{\"words\":[\"בור\",\"בורות\"],\"status\":[\"open\"]}" }
        all(root).filterIsInstance<EditText>().first().setText("מה פתוח על בורות?"); all(root).filterIsInstance<TextView>().first { it.text.toString() == "שאלה" }.performClick()
        wait("the answer") { texts(root).any { it.contains("הבנתי") && it.contains("2 פניות") } }
        val show = MainActivity::class.java.getDeclaredMethod("show", String::class.java).apply { isAccessible = true }
        for (b in listOf(Profile.Box("", "gmail", "x@example.com", ""), Profile.Box("", "yahoo", "y@example.com", "פרטי", "imap"))) Profile.setBoxes(c, Profile.boxes(c) + b)
        show.invoke(a, "settings"); wait("settings") { texts(root).any { it == "סיכום הבוקר" } }
        assertTrue(texts(root).any { it.contains("צריך לחבר שוב") }); assertTrue(texts(root).any { it == "ניתוק" })
        for (t in listOf("tasks", "meetings", "depts", "inbox")) { show.invoke(a, t); shadowOf(Looper.getMainLooper()).idle() }
        Boxes.add(a) {}; val list = ShadowAlertDialog.getLatestAlertDialog(); val names = (0 until list.listView.adapter.count).map { list.listView.adapter.getItem(it).toString() }
        assertTrue(names.toString(), names.any { it.startsWith("יאהו") } && names.none { it.startsWith("אאוטלוק פרטי") })
        Boxes.private_(a, Imap.kind("yahoo")!!, "", {}); Boxes.showFaults(a); Morning.open(a); wait("morning") { texts(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView).any { it.contains("חדשות (") } }
    }

    @Test fun aTicketShowsItsHazardAndARecordingThatWaits() {
        write("דנה בדיקה", "יש בור ברחוב הרצל 10"); val id = tickets().single().id
        Fs.updateTicket(c, id, mapOf("hazard" to "h1"))
        Fs.enqueue(c, listOf(Fs.item("דנה בדיקה", "📞 שיחה מוקלטת\n${CallRecs.NONE}\n[הקלטה] content://rec/9", "callrec", now, id))); Fs.flush(c)
        val a = Robolectric.buildActivity(TicketActivity::class.java, Intent().putExtra("id", id)).setup().get(); val root = a.window.decorView
        wait("the ticket") { texts(root).any { it.contains("מפגע משותף") } }
        all(root).filterIsInstance<TextView>().firstOrNull { it.text.contains("יומן") }?.performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(root).joinToString("|"), texts(root).any { it.contains("תמלל שנית") })
    }

    @Test fun theWizardShowsTheMailboxes() {
        val a = Robolectric.buildActivity(WizardActivity::class.java, Intent()).setup().get()
        val step = WizardActivity::class.java.declaredFields.first { it.name == "step" || it.name == "page_" || it.name == "at" }.apply { isAccessible = true }; step.setInt(a, 2)
        WizardActivity::class.java.getDeclaredMethod("draw").apply { isAccessible = true }.invoke(a)
        assertTrue(texts(a.window.decorView).any { it.contains("וואלה") })
    }
}
