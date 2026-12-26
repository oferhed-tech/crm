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

    fun typeName(b: Profile.Box) = if (b.type == "gmail") "ג'ימייל" else "אאוטלוק"

    /** What the user sees for a box: the address, and the label only if they chose one. */
    fun title(b: Profile.Box) = b.address.ifBlank { b.name.ifBlank { typeName(b) } }
    fun sub(b: Profile.Box) = listOf(typeName(b), b.kind, if (b.address.isNotBlank()) b.name else "").filter { it.isNotBlank() }.joinToString(" · ")

    /** "מחובר" when Gmail is read directly right now, otherwise "דרך התראות". */
    fun status(c: Context, b: Profile.Box) = if (SheetSync.gmailLive(c, b)) "מחובר" else "דרך התראות"

    fun line(c: Context, b: Profile.Box) = title(b) + " · " + sub(b) + " · " + status(c, b)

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
