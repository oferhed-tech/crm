package com.oferhed.crmnew

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout

/**
 * Mailboxes and contacts, shared by the wizard and Settings:
 * picking a Gmail account that is already on the phone, a label the user chooses
 * (never guessed), the box's status, and filling the manager from a contact.
 */
object Boxes {
    const val PICK_GMAIL = 35
    const val PICK_MANAGER = 34

    fun typeName(b: Profile.Box) = when (b.type) { "gmail" -> "ג'ימייל"; "outlook" -> "אאוטלוק"; "yahoo" -> "יאהו"; "icloud" -> "iCloud"; "walla" -> "וואלה"; else -> "מייל" }

    /** What the user sees for a box: the address, and the label only if they chose one. */
    fun title(b: Profile.Box) = b.address.ifBlank { b.name.ifBlank { typeName(b) } }
    fun sub(b: Profile.Box) = listOf(typeName(b), b.kind, if (b.address.isNotBlank()) b.name else "").filter { it.isNotBlank() }.joinToString(" · ")

    fun status(c: Context, b: Profile.Box) = MailBoxes.state(c, b).second

    fun line(c: Context, b: Profile.Box) = title(b) + " · " + sub(b) + " · " + status(c, b)

    // ---------- adding a box ----------

    /** Every kind of box, one list: what is read through the phone, and private boxes that are read directly. */
    fun add(a: Activity, done: () -> Unit) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items.add("ג'ימייל שנמצא בטלפון" to { chooseGmail(a) })
        items.add("אאוטלוק, דרך ההתראות והמסך" to { byNotice(a, done) })
        if (Ms.ready(a)) items.add("אאוטלוק פרטי, בחיבור ישיר" to { microsoft(a, done) })
        Imap.KINDS.forEach { k -> items.add("${k.label}, בחיבור ישיר" to { private_(a, k, "", done) }) }
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("איזו תיבה להוסיף?").setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.setNegativeButton("ביטול", null).show()
    }

    private fun form(a: Activity, vararg v: View) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL; setPadding(50, 20, 50, 0); v.forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) } }
    private fun field(a: Activity, hint: String, type: Int, value: String = "") = EditText(a).apply { this.hint = hint; inputType = InputType.TYPE_CLASS_TEXT or type; setText(value) }
    private fun words(a: Activity, s: String) = android.widget.TextView(a).apply { text = s; textSize = 14f; setTextColor(Style.T.muted); textDirection = View.TEXT_DIRECTION_RTL; setPadding(0, 8, 0, 8) }
    private fun put(a: Activity, b: Profile.Box) = Profile.setBoxes(a, Profile.boxes(a).filterNot { it.type == b.type && it.address.equals(b.address, true) } + b)

    private fun byNotice(a: Activity, done: () -> Unit) {
        val addr = field(a, "כתובת המייל", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("אאוטלוק").setView(form(a, words(a, "נקרא מההתראות של אפליקציית המייל ומהמסך, ולכן ההתראות שלה צריכות להיות פעילות."), addr))
            .setPositiveButton("המשך") { _, _ -> val x = addr.text.toString().trim(); askLabel(a, "", x) { l -> put(a, Profile.Box("", "outlook", x, l)); done() } }
            .setNegativeButton("ביטול", null).show()
    }

    /** A private box with a password. It is checked with the server before anything is saved. */
    fun private_(a: Activity, k: Imap.Kind, address: String, done: () -> Unit) {
        val addr = field(a, "כתובת המייל", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, address)
        val pass = field(a, "הסיסמה", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val server = field(a, "שרת IMAP", InputType.TYPE_TEXT_VARIATION_URI, k.server)
        val note = words(a, "")
        val v = ArrayList<View>()
        v.add(words(a, k.help + "\n\nלתיבות פרטיות בלבד. הסיסמה פותחת את כל התיבה, ולכן היא נשמרת מוצפנת ורק בטלפון הזה: לא בגיבוי, לא בגיליון ולא בענן. האפליקציה קוראת מיילים שנכנסו ונשלחו מרגע החיבור, ולא משנה ולא מוחקת כלום."))
        if (k.link.isNotEmpty()) v.add(android.widget.Button(a).apply { text = "לפתוח את דף הסיסמאות"; setOnClickListener { try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(k.link))) } catch (_: Exception) {} } })
        v.add(addr); v.add(pass); if (k.server.isEmpty()) v.add(server); v.add(note)
        val d = AlertDialog.Builder(a, Style.dialogTheme()).setTitle(k.label).setView(android.widget.ScrollView(a).apply { addView(form(a, *v.toTypedArray())) })
            .setPositiveButton("בדיקה וחיבור", null).setNegativeButton("ביטול", null).create()
        d.setOnShowListener { val ok = d.getButton(AlertDialog.BUTTON_POSITIVE)
            ok.setOnClickListener {
                val x = addr.text.toString().trim().lowercase(); val host = server.text.toString().trim().ifEmpty { k.server }
                // Google shows its app password in four groups with spaces
                val pw = pass.text.toString().let { if (k.type == "imap" || k.type == "walla") it else it.replace(" ", "") }
                if (!x.contains("@") || pw.isEmpty() || host.isEmpty()) { note.text = "צריך כתובת, סיסמה" + (if (k.server.isEmpty()) " ושרת." else "."); return@setOnClickListener }
                val b = Profile.Box("", k.type, x, "", "imap")
                ok.isEnabled = false; note.text = "בודק מול השרת..."
                Thread {
                    val bad = try { Imap.connect(a.applicationContext, b, host, pw); "" } catch (e: MailFail) { e.why } catch (e: Exception) { "תקלה (${e.javaClass.simpleName})" }
                    a.runOnUiThread {
                        if (bad.isNotEmpty()) { note.text = "לא התחבר: $bad."; ok.isEnabled = true }
                        else { put(a, b); try { d.dismiss() } catch (_: Exception) {}; askLabel(a, "", x) { l -> put(a, b.copy(kind = l)); done() }; done() }
                    }
                }.start()
            } }
        d.show()
    }

    private fun microsoft(a: Activity, done: () -> Unit) {
        val note = words(a, "מבקש קוד ממיקרוסופט..."); var closed = false
        val d = AlertDialog.Builder(a, Style.dialogTheme()).setTitle("אאוטלוק פרטי").setView(form(a, note)).setPositiveButton("העתקה ופתיחת הדף", null).setNegativeButton("ביטול", null).create()
        d.setOnDismissListener { closed = true }; d.show()
        Thread {
            try {
                val ask = Ms.ask(a.applicationContext)
                a.runOnUiThread { note.text = "הקוד: ${ask.code}\nנכנסים לדף של מיקרוסופט, מקלידים את הקוד ומאשרים קריאת מיילים. אחר כך חוזרים לכאן."
                    d.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                        a.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("קוד", ask.code))
                        try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ask.link))) } catch (_: Exception) {} } }
                val (mail, keep) = Ms.wait(a.applicationContext, ask) { closed }
                val b = Profile.Box("", "outlook", mail, "", "ms"); Ms.connect(a.applicationContext, b, keep)
                a.runOnUiThread { put(a, b); closed = true; try { d.dismiss() } catch (_: Exception) {}; done()
                    AlertDialog.Builder(a, Style.dialogTheme()).setMessage("יש באפליקציית אאוטלוק בטלפון עוד תיבה, שלא חוברה כאן?")
                        .setPositiveButton("כן") { _, _ -> MailBoxes.setOtherOutlook(a, true) }.setNegativeButton("לא") { _, _ -> MailBoxes.setOtherOutlook(a, false) }.show() }
            } catch (e: Exception) { a.runOnUiThread { if (!closed) note.text = "לא התחבר: " + ((e as? MailFail)?.why ?: e.javaClass.simpleName) + "." } }
        }.start()
    }

    /** Takes a box off the list; for a connected one, its password is deleted from the phone. */
    fun remove(a: Activity, b: Profile.Box, done: () -> Unit) {
        fun off() { Profile.setBoxes(a, Profile.boxes(a) - b); if (MailBoxes.direct(b)) MailBoxes.forget(a, b); done() }
        if (!MailBoxes.direct(b)) { off(); return }
        AlertDialog.Builder(a, Style.dialogTheme()).setMessage("לנתק את ${b.address}? הסיסמה תימחק מהטלפון. פניות שכבר נפתחו נשארות.").setPositiveButton("ניתוק") { _, _ -> off() }.setNegativeButton("ביטול", null).show()
    }

    /** A connected box that lost its password (a new phone): the same form again. */
    fun again(a: Activity, b: Profile.Box, done: () -> Unit) { if (b.mode == "ms") microsoft(a, done) else Imap.kind(b.type)?.let { private_(a, it, b.address, done) } }

    /** What stopped, why, and a button to try now. */
    fun showFaults(a: Activity) {
        val f = MailBoxes.faults(a)
        fun time(at: Long) = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.US).format(java.util.Date(at))
        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("מיילים לא נכנסים")
            .setMessage(if (f.isEmpty()) "הכול עובד עכשיו, המיילים נכנסים." else f.joinToString("\n\n") { "${it.name}\nנקרא לאחרונה: ${time(it.since)}\nהסיבה: ${it.why}" } + "\n\nמיילים שהגיעו בינתיים לא הולכים לאיבוד, הם ייכנסו כשהקריאה תחזור.")
            .setPositiveButton("לסנכרן עכשיו") { _, _ ->
                android.widget.Toast.makeText(a, "מסנכרן...", android.widget.Toast.LENGTH_SHORT).show()
                Thread { if (SheetSync.on(a)) SheetSync.sync(a.applicationContext); MailBoxes.read(a.applicationContext)
                    a.runOnUiThread { if (!a.isFinishing) android.widget.Toast.makeText(a, if (MailBoxes.faults(a).isEmpty()) "הקריאה חזרה לעבוד" else "עדיין לא הצליח: " + MailBoxes.faults(a).first().why, android.widget.Toast.LENGTH_LONG).show() } }.start() }
            .setNegativeButton("סגירה", null).show()
    }

    /** Android's own account picker: shows the Google accounts on the phone, no permission needed. */
    fun chooseGmail(a: Activity) {
        try {
            a.startActivityForResult(AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null), PICK_GMAIL)
        } catch (e: Exception) {
            android.widget.Toast.makeText(a, "בחירת החשבון לא נפתחה. אפשר להקליד את הכתובת.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** After the picker: ask for a label, then add the box (or keep the one already listed). */
    fun picked(a: Activity, data: Intent?, done: () -> Unit) {
        val address = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.trim().orEmpty()
        if (address.isEmpty()) return
        if (Profile.boxes(a).any { it.address.equals(address, true) }) {
            android.widget.Toast.makeText(a, "התיבה הזאת כבר ברשימה", android.widget.Toast.LENGTH_SHORT).show(); done(); return
        }
        askLabel(a, "", address) { label ->
            Profile.setBoxes(a, Profile.boxes(a) + Profile.Box("", "gmail", address, label))
            SheetSync.bg(a, soon = true)
            done()
        }
    }

    /** The user picks the label: עבודה, פרטי, their own word, or none. Nothing is chosen for them. */
    fun askLabel(a: Activity, current: String, address: String, done: (String) -> Unit) {
        val items = arrayOf("עבודה", "פרטי", "שם אחר…", "בלי תווית")
        AlertDialog.Builder(a, Style.dialogTheme())
            .setTitle(if (address.isNotBlank()) "איך לקרוא לתיבה $address?" else "איך לקרוא לתיבה?")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> done("עבודה")
                    1 -> done("פרטי")
                    3 -> done("")
                    else -> {
                        val e = EditText(a).apply { hint = "למשל: מייל הלשכה"; setText(if (current in setOf("עבודה", "פרטי")) "" else current)
                            inputType = InputType.TYPE_CLASS_TEXT; textDirection = View.TEXT_DIRECTION_RTL }
                        val f = LinearLayout(a).apply { setPadding(50, 20, 50, 0); addView(e, LinearLayout.LayoutParams(-1, -2)) }
                        AlertDialog.Builder(a, Style.dialogTheme()).setTitle("שם לתיבה").setView(f)
                            .setPositiveButton("שמירה") { _, _ -> done(e.text.toString().trim()) }
                            .setNegativeButton("ביטול", null).show()
                    }
                }
            }.setNegativeButton("ביטול", null).show()
    }

    /** Change the label of a listed box, any time. */
    fun relabel(a: Activity, index: Int, done: () -> Unit) {
        val list = Profile.boxes(a)
        val b = list.getOrNull(index) ?: return
        askLabel(a, b.kind, b.address) { label ->
            Profile.setBoxes(a, list.mapIndexed { i, x -> if (i == index) x.copy(kind = label, name = "") else x })
            done()
        }
    }

    // ---------- the manager from the phone's contacts ----------

    fun chooseManager(a: Activity) {
        try {
            a.startActivityForResult(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI), PICK_MANAGER)
        } catch (e: Exception) {
            android.widget.Toast.makeText(a, "אנשי הקשר לא נפתחו", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun p(c: Context) = c.getSharedPreferences("crmnew_profile", Context.MODE_PRIVATE)

    /** Name and number come with the pick itself; the mail needs the contacts permission (asked once). */
    fun pickedManager(a: Activity, uri: Uri?): Profile.Manager? {
        uri ?: return null
        var name = ""; var phone = ""; var id = ""
        try {
            a.contentResolver.query(uri, arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID), null, null, null)?.use { c ->
                if (c.moveToFirst()) { name = c.getString(0) ?: ""; phone = c.getString(1) ?: ""; id = c.getString(2) ?: "" }
            }
        } catch (_: Exception) {}
        if (name.isBlank() && phone.isBlank()) return null
        val old = Profile.manager(a)
        val m = Profile.Manager(name, phone, mailOf(a, id) ?: old.mail)
        Profile.setManager(a, m)
        if (mailOf(a, id) == null && id.isNotBlank() && a.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            p(a).edit().putString("pendingMailOf", id).apply()
            a.requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 37)
        }
        return m
    }

    /** After the contacts permission: fill the manager's mail from the contact picked before. */
    fun afterPermission(a: Activity) {
        val id = p(a).getString("pendingMailOf", "") ?: ""
        if (id.isBlank()) return
        p(a).edit().remove("pendingMailOf").apply()
        val mail = mailOf(a, id) ?: return
        Profile.setManager(a, Profile.manager(a).copy(mail = mail))
    }

    private fun mailOf(c: Context, contactId: String): String? {
        if (contactId.isBlank() || c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            c.contentResolver.query(ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS),
                ContactsContract.CommonDataKinds.Email.CONTACT_ID + " = ?", arrayOf(contactId), null)?.use { cur ->
                if (cur.moveToFirst()) cur.getString(0)?.trim()?.takeIf { it.isNotEmpty() } else null
            }
        } catch (_: Exception) { null }
    }
}
