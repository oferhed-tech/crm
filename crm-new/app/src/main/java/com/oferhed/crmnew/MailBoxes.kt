package com.oferhed.crmnew

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One mail as it came straight from a mailbox. [mine]: written by the user. [bulk]: sent to a mailing list. */
data class MailIn(val id: String, val name: String, val mail: String, val to: List<String>, val subject: String, val text: String, val at: Long, val mine: Boolean, val bulk: Boolean = false)

/** A mailbox that could not be read, in words the user can act on. */
class MailFail(val why: String) : Exception(why)

/** Keeps a mailbox's password on this phone only, locked with a key that never leaves the phone's own key store. */
object Vault {
    /** Replaced in the tests, where there is no key store. */
    internal var key: () -> SecretKey = {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("mailboxes", null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("mailboxes", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()) }.generateKey()
    }
    fun lock(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(s.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }
    fun open(s: String): String? = try {
        val (iv, data) = s.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        String(Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }.doFinal(data), Charsets.UTF_8)
    } catch (_: Exception) { null }
}

/**
 * Which mailbox is read how, and when. A box has one way only:
 * - the Gmail account the sheet's script runs as: only through the sheet;
 * - a private box with its own password ([Imap]) or Microsoft's sign-in ([Ms]): straight from the phone;
 * - any other box: from the phone's notifications (and Outlook's screen).
 * For the first two, a notification is only a sign that it is time to look. Nothing in a mailbox is ever changed.
 */
object MailBoxes {
    fun p(c: Context) = c.getSharedPreferences("crmnew_mailbox", Context.MODE_PRIVATE)
    private const val SHEET = "sheet"

    fun keyOf(b: Profile.Box) = Fs.sha(b.type + "|" + b.address.lowercase()).take(10)
    fun direct(b: Profile.Box) = b.mode == "imap" || b.mode == "ms"
    private fun directs(c: Context) = Profile.boxes(c).filter { direct(it) && p(c).contains("secret_" + keyOf(it)) }
    /** The code of the mail app in a message of this box. */
    fun pkgOf(b: Profile.Box) = when (b.type) { "gmail" -> Profile.GMAIL; "outlook" -> Profile.OUTLOOK; else -> "imap" }

    fun secret(c: Context, b: Profile.Box) = p(c).getString("secret_" + keyOf(b), null)?.let { Vault.open(it) }
    fun setSecret(c: Context, b: Profile.Box, s: String) = p(c).edit().putString("secret_" + keyOf(b), Vault.lock(s)).commit()

    /** Forgets everything about a box: the password, and how far it was read. */
    fun forget(c: Context, b: Profile.Box) {
        val k = keyOf(b); val e = p(c).edit()
        p(c).all.keys.filter { it.contains("_$k") }.forEach { e.remove(it) }
        e.commit(); alert(c)
    }

    // ---------- what is read from the screen ----------

    /** Gmail's screen does not say which account a mail is of, so it is read only when no Gmail box is read directly. */
    fun gmailOnScreen(c: Context) = Profile.boxes(c).none { it.type == "gmail" && (SheetSync.bySheet(c, it) || it.mode == "imap") }
    private fun msBox(c: Context) = directs(c).firstOrNull { it.mode == "ms" }
    /** Is there another box in the phone's Outlook, that is not connected here? */
    fun otherOutlook(c: Context) = p(c).getBoolean("msOther", true)
    fun setOtherOutlook(c: Context, on: Boolean) = p(c).edit().putBoolean("msOther", on).apply()
    fun outlookOnScreen(c: Context) = msBox(c) == null || otherOutlook(c)

    /** Was this mail of a notification already read straight from the box? */
    fun knows(c: Context, sender: String, text: String): Boolean {
        val t = Fs.flat(text).take(30); if (t.length < 6) return false
        val who = Fs.flat(sender)
        return p(c).getString("recent", "").orEmpty().split("\n").any { val x = it.split("|"); x.size == 2 && x[0] == who && x[1].startsWith(t.take(x[1].length.coerceAtLeast(6))) }
    }
    private fun remember(c: Context, m: MailIn) {
        val l = p(c).getString("recent", "").orEmpty().split("\n").filter { it.isNotEmpty() }
        p(c).edit().putString("recent", (l + (Fs.flat(m.name) + "|" + Fs.flat(m.subject + m.text).take(40))).takeLast(80).joinToString("\n")).apply()
    }

    // ---------- one mail ----------

    /**
     * Puts a mail where it belongs: the user's own answer in the ticket of the one he wrote to, the manager's in the tasks,
     * a department's in the ticket it is about, anything else through the filter. False: could not be saved now, so it must come again.
     */
    fun take(c: Context, b: Profile.Box, m: MailIn): Boolean {
        val pkg = pkgOf(b); val told = System.currentTimeMillis() - m.at < 48 * 3_600_000L
        val from = "מייל" + (if (b.address.isBlank()) "" else " (${Boxes.typeName(b)})")
        if (m.mine) {
            val words = MailText.own(m.text); if (words.length < 2) return true
            val idx = Fs.indexOrNull(c) ?: return false
            val open = idx.values.filter { it.status != "closed" }.distinctBy { it.id }
            val to = m.to.mapNotNull { a -> open.firstOrNull { it.mail.equals(a, true) } }.distinctBy { it.id }
            val t = to.singleOrNull() ?: (if (to.isEmpty()) Said.bySubject(c, m.subject).let { id -> open.firstOrNull { it.id == id } } else null) ?: return true
            if (Filter.isFamily(c, t.name)) return true
            val n = Said.save(c, t, listOf(Fs.Shared(Profile.myLabel(c), "מייל: " + words.take(6000), m.at)), from, mail = true, told = told)
            if (n > 0) WaLog.read(c, t.name, "מייל ששלחת, נשמר")
            return n >= 0
        }
        val words = MailText.body(m.subject, m.text).trim()
        val text = (if (m.subject.isNotBlank()) m.subject.trim() + "\n" else "") + words
        if (text.isBlank() || Filter.isFamily(c, m.name)) return true
        if (Profile.isManager(c, m.name, m.mail)) { Tasks.fromManager(c, text, "mail", m.name, m.at); return true }
        remember(c, m)
        val about = Said.bySubject(c, m.subject)
        if (about.isNotEmpty() && Said.ofDept(Fs.depts(c) ?: return false, m.name, m.mail)) {
            val t = (Fs.indexOrNull(c) ?: return false).values.firstOrNull { it.id == about && it.status != "closed" }
            if (t != null) return Said.save(c, t, listOf(Fs.Shared(m.name, "מייל: " + words.take(6000), m.at, "dept")), from, mail = true, told = told) >= 0
        }
        Filter.incoming(c, m.name, "מייל: " + text.take(3000), pkg, m.at, mail = m.mail, bulk = m.bulk)
        MailLog.note(c, "${Boxes.typeName(b)} מ-${m.name}: נקלט ישירות")
        WaListener.lastSeen = "מייל ישיר מ-${b.address.ifBlank { Boxes.typeName(b) }}"
        return true
    }

    // ---------- when ----------

    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "mail").apply { isDaemon = true } }
    private val waiting = AtomicBoolean(false)
    @Volatile private var last = 0L

    /** Call often: every connected box is read at most every 3 minutes, or right away when [soon] (a mail notification came). Never waits. */
    fun bg(c: Context, soon: Boolean = false) {
        val app = c.applicationContext
        if (directs(app).isEmpty()) return
        val left = last + (if (soon) 20_000L else 180_000L) - System.currentTimeMillis()
        // a sign that comes right after a reading is kept and not dropped
        if (left > 0 && !soon) return
        if (!waiting.compareAndSet(false, true)) return
        worker.schedule({
            waiting.set(false); val got = read(app)
            // the notification can be faster than the mailbox: once more, a minute later
            if (soon && got == 0) worker.schedule({ read(app) }, 60, TimeUnit.SECONDS)
        }, left.coerceAtLeast(0), TimeUnit.MILLISECONDS)
    }

    /** Reads every connected box now. Returns how many mails were new. */
    @Synchronized fun read(c: Context, only: String = ""): Int {
        last = System.currentTimeMillis(); var got = 0
        for (b in directs(c)) {
            val k = keyOf(b); if (only.isNotEmpty() && k != only) continue
            try { got += if (b.mode == "ms") Ms.sync(c, b) else Imap.sync(c, b); worked(c, k) }
            catch (e: MailFail) { failed(c, k, e.why) }
            catch (e: Exception) { failed(c, k, "תקלה בקריאת התיבה (${e.javaClass.simpleName})") }
        }
        if (got > 0) try { Filter.process(c) } catch (_: Exception) {}
        return got
    }

    fun worked(c: Context, k: String = SHEET) {
        p(c).edit().putLong("ok_$k", System.currentTimeMillis()).remove("fail_$k").remove("why_$k").remove("tries_$k").remove("due_$k").apply()
        alert(c)
    }

    /** Tried again after 1, 5 and 15 minutes, and then with the hourly run. */
    fun failed(c: Context, k: String = SHEET, why: String) {
        val now = System.currentTimeMillis(); val tries = p(c).getInt("tries_$k", 0) + 1
        val e = p(c).edit().putLong("fail_$k", now).putString("why_$k", why).putInt("tries_$k", tries)
        if (tries <= 3) e.putLong("due_$k", now + longArrayOf(1, 5, 15)[tries - 1] * 60_000L) else e.remove("due_$k")
        e.commit()
        val next = p(c).all.filterKeys { it.startsWith("due_") }.values.mapNotNull { it as? Long }.minOrNull() ?: return
        c.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next,
            PendingIntent.getBroadcast(c, 60, Intent(c, MailAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }

    fun due(c: Context) {
        val now = System.currentTimeMillis()
        for ((k, v) in p(c).all.filterKeys { it.startsWith("due_") }) if ((v as? Long ?: 0) <= now + 5_000) {
            p(c).edit().remove(k).commit()
            if (k == "due_$SHEET") SheetSync.sync(c) else read(c, k.removePrefix("due_"))
        }
        alert(c)
    }

    /** Once an hour, also when the app is closed. */
    fun hourly(c: Context) {
        if (directs(c).isNotEmpty() && System.currentTimeMillis() - last > 180_000L) read(c)
        alert(c)
    }

    // ---------- when mails stop coming ----------

    class Fault(val key: String, val name: String, val since: Long, val why: String)
    private const val LATE = 3 * 3_600_000L

    /** Boxes that were read before, and now could not be for three hours. */
    fun faults(c: Context, now: Long = System.currentTimeMillis()): List<Fault> {
        val l = ArrayList<Pair<String, String>>()
        Profile.boxes(c).firstOrNull { SheetSync.bySheet(c, it) }?.let { l.add(SHEET to "ג'ימייל") }
        directs(c).forEach { l.add(keyOf(it) to it.address) }
        return l.mapNotNull { (k, name) ->
            val ok = p(c).getLong("ok_$k", if (k == SHEET) SheetSync.gmailOkAt(c) else 0L); val why = p(c).getString("why_$k", "").orEmpty()
            if (ok > 0 && now - ok >= LATE && p(c).getLong("fail_$k", 0) > ok) Fault(k, name, ok, why.ifBlank { "הסיבה לא ידועה" }) else null }
    }

    /** Told once for a fault, not at night, and taken away by itself when the mails come again. */
    fun alert(c: Context, now: Long = System.currentTimeMillis()) {
        val f = faults(c, now); val keys = f.map { it.key }.toSet()
        val told = p(c).getStringSet("told", emptySet())!!
        if (told.any { it !in keys }) { p(c).edit().putStringSet("told", told intersect keys).commit(); if (keys.isEmpty()) Notify.cancel(c, 5804) }
        val hour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        val news = f.filter { it.key !in told }
        if (news.isEmpty() || hour < 7 || hour >= 22) return
        p(c).edit().putStringSet("told", keys).commit()
        Notify.show(c, "מיילים לא נכנסים", news.joinToString("\n") { "מיילים מ-${it.name} לא נכנסים כבר ${(now - it.since) / 3_600_000L} שעות. הסיבה: ${it.why}." }, 5804, action = "mailfault")
    }

    /** For Settings: how a box is read, and whether it works. */
    fun state(c: Context, b: Profile.Box): Pair<Boolean, String> {
        val sheet = SheetSync.bySheet(c, b); val k = if (sheet) SHEET else keyOf(b)
        if (!sheet && !direct(b)) return true to "דרך התראות"
        if (!sheet && !p(c).contains("secret_$k")) return false to "לא מחובר בטלפון הזה, צריך לחבר שוב"
        val ok = p(c).getLong("ok_$k", if (sheet) SheetSync.gmailOkAt(c) else 0L); val why = p(c).getString("why_$k", "").orEmpty()
        fun time(at: Long) = if (at == 0L) "עוד לא" else java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date(at))
        return if (why.isEmpty()) true to ("מחובר" + (if (sheet) " דרך הגיליון" else " ישירות") + " · נקרא לאחרונה: ${time(ok)}")
            else false to "הקריאה האחרונה לא הצליחה: $why. נקרא לאחרונה: ${time(ok)}"
    }
}

class MailAlarm : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val r = goAsync()
        val work = Thread { try { MailBoxes.due(c.applicationContext) } catch (_: Exception) {} }
        Thread { work.start(); work.join(50_000); try { r.finish() } catch (_: Exception) {} }.start()
    }
}
