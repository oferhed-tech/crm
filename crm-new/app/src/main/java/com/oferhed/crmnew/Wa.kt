package com.oferhed.crmnew

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.widget.Toast

/**
 * Opens WhatsApp or a mail app with everything ready. The app itself never sends anything:
 * the user presses Send.
 */
object Wa {
    private fun installed(c: Context, pkg: String) = try { c.packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }

    fun digits(s: String): String {
        val d = s.filter { it.isDigit() }
        return when {
            d.startsWith("972") -> d
            d.startsWith("0") && d.length >= 9 -> "972" + d.drop(1)
            else -> d
        }
    }

    /** A phone number for a name, from the phone's contacts (only with the user's permission). */
    fun phoneOf(c: Context, name: String): String {
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return ""
        return try {
            c.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " = ?", arrayOf(WaListener.clean(name)), null)?.use { cur ->
                if (cur.moveToFirst()) cur.getString(0) ?: "" else ""
            } ?: ""
        } catch (e: Exception) { "" }
    }

    fun copy(c: Context, text: String) {
        c.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("text", text))
    }

    /**
     * Opens a WhatsApp chat with the text typed in. With no number, the text is copied and WhatsApp
     * opens, so the user picks the chat and pastes.
     */
    fun open(c: Context, phone: String, text: String, business: Boolean = true) {
        val pkg = when {
            business && installed(c, "com.whatsapp.w4b") -> "com.whatsapp.w4b"
            installed(c, "com.whatsapp") -> "com.whatsapp"
            installed(c, "com.whatsapp.w4b") -> "com.whatsapp.w4b"
            else -> null
        }
        val d = digits(phone)
        try {
            if (d.length >= 11) {
                val uri = Uri.parse("https://api.whatsapp.com/send?phone=$d" + (if (text.isNotBlank()) "&text=" + Uri.encode(text) else ""))
                c.startActivity(Intent(Intent.ACTION_VIEW, uri).apply { if (pkg != null) setPackage(pkg) }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            if (text.isNotBlank()) copy(c, text)
            val launch = pkg?.let { c.packageManager.getLaunchIntentForPackage(it) }
            if (launch != null) c.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Toast.makeText(c, if (text.isNotBlank()) "אין מספר שמור, לכן הטקסט הועתק. לבחור את הצ'אט ולהדביק." else "אין מספר שמור. לבחור את הצ'אט בוואטסאפ.", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(c, "וואטסאפ לא נפתח", Toast.LENGTH_SHORT).show()
        }
    }

    /** Opens the mail app with the sender and subject copied, to paste in its search. */
    fun openMail(c: Context, sender: String, subject: String, gmail: Boolean) {
        copy(c, (sender + " " + subject).trim())
        val pkg = if (gmail) Profile.GMAIL else Profile.OUTLOOK
        val launch = c.packageManager.getLaunchIntentForPackage(pkg) ?: c.packageManager.getLaunchIntentForPackage(if (gmail) Profile.OUTLOOK else Profile.GMAIL)
        if (launch == null) { Toast.makeText(c, "לא נמצאה אפליקציית מייל", Toast.LENGTH_SHORT).show(); return }
        c.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Toast.makeText(c, "השולח והנושא הועתקו. להדביק בחיפוש של אפליקציית המייל.", Toast.LENGTH_LONG).show()
    }
}
