package com.oferhed.crmnew

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract

/**
 * Whose message is it. The phone number comes first, wherever it is known: in the name itself (an unsaved number), what the
 * notification passes along, or the contact saved under that name. Then the mail address, the chat's own id, and only then the name.
 * Two people with the same name and different numbers stay two people.
 */
object Who {
    /** Digits as WhatsApp's link needs them: 972... for an Israeli number in any way it is written, others as they are. */
    fun digits(s: String): String {
        var d = s.replace("(0)", "").filter { it.isDigit() }
        if (d.startsWith("00")) d = d.drop(2)
        return when {
            d.startsWith("9720") -> "972" + d.drop(4)
            d.startsWith("972") -> d
            d.startsWith("0") && d.length in 9..10 -> "972" + d.drop(1)
            // a mobile number without its 0
            d.length == 9 && d.startsWith("5") -> "972$d"
            else -> d
        }
    }

    private val ONLY = Regex("^\\+?[\\d\\s()\\-.\u00a0]+$")
    /** The number, when the whole name is a phone number; else "". */
    fun numberIn(name: String): String {
        val n = WaListener.clean(name)
        return if (ONLY.matches(n) && n.count { it.isDigit() } in 9..15) n else ""
    }

    /** What two ways of writing one number share: its last nine digits. "" when it is no number. */
    fun nine(s: String) = s.filter { it.isDigit() }.takeLast(9).takeIf { it.length == 9 }.orEmpty()

    // ---------- the phone's contacts ----------

    private fun may(c: Context) = c.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == android.content.pm.PackageManager.PERMISSION_GRANTED
    private val byName = HashMap<String, Pair<Long, List<List<String>>>>()

    /** The numbers saved under exactly this name, a list for each contact (two people can have the same name). */
    fun contacts(c: Context, name: String): List<List<String>> {
        synchronized(byName) { byName[name]?.let { if (System.currentTimeMillis() - it.first < 600_000) return it.second } }
        if (name.isBlank() || !may(c)) return emptyList()
        val out = LinkedHashMap<Long, ArrayList<String>>()
        try {
            val p = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            c.contentResolver.query(p, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.CONTACT_ID),
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + "=?", arrayOf(name), null)?.use { cur ->
                while (cur.moveToNext()) { val n = cur.getString(0) ?: continue; if (nine(n).isNotEmpty()) out.getOrPut(cur.getLong(1)) { ArrayList() }.add(n) }
            }
        } catch (_: Exception) { return emptyList() }
        val list = out.values.toList()
        synchronized(byName) { if (byName.size > 2000) byName.clear(); byName[name] = System.currentTimeMillis() to list }
        return list
    }
    fun forget(name: String) { synchronized(byName) { byName.remove(name) } }

    /** The name a number is saved under in the contacts, or "". */
    fun nameOf(c: Context, phone: String): String {
        if (nine(phone).isEmpty() || !may(c)) return ""
        return try {
            c.contentResolver.query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phone)),
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { cur -> if (cur.moveToFirst()) cur.getString(0).orEmpty() else "" } ?: ""
        } catch (_: Exception) { "" }
    }

    /** The number of the contact who holds this mail address, or "". */
    private fun numberByMail(c: Context, mail: String): String {
        if (mail.isBlank() || !may(c)) return ""
        return try {
            val id = c.contentResolver.query(Uri.withAppendedPath(ContactsContract.CommonDataKinds.Email.CONTENT_LOOKUP_URI, Uri.encode(mail)),
                arrayOf(ContactsContract.CommonDataKinds.Email.CONTACT_ID), null, null, null)?.use { cur -> if (cur.moveToFirst()) cur.getLong(0) else null } ?: return ""
            c.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID + "=?", arrayOf(id.toString()), null)?.use { cur -> if (cur.moveToFirst()) cur.getString(0).orEmpty() else "" } ?: ""
        } catch (_: Exception) { "" }
    }

    /** The one number that is surely this person's, or "": in the name, from the notification, or the only one saved under the name. */
    fun numberOf(c: Context, sender: String, hint: String = "", mail: String = ""): String =
        numberIn(sender).ifEmpty { hint.takeIf { nine(it).isNotEmpty() }.orEmpty() }
            .ifEmpty { contacts(c, WaListener.clean(sender)).flatten().distinctBy { nine(it) }.singleOrNull().orEmpty() }
            .ifEmpty { numberByMail(c, mail) }

    // ---------- which ticket ----------

    /** [ticket]: the person's ticket, the open one if there is one. [other]: there is a ticket of that name, but it is someone else's.
     *  [strange]: a mail in the name of someone the app knows, from another address. */
    class Match(val ticket: Fs.Idx?, val other: Boolean = false, val strange: Boolean = false)

    private fun numbersOf(t: Fs.Idx) = (listOf(t.phone, numberIn(t.name)) + t.names.map { numberIn(it) }).map { nine(it) }.filter { it.isNotEmpty() }.toSet()
    private val BEST = compareBy<Fs.Idx>({ if (it.status == "closed") 0 else 1 }, { it.updated })

    fun find(c: Context, sender: String, hint: String = "", mail: String = "", chat: String = "", idx: Map<String, Fs.Idx> = Fs.index(c)): Match {
        val name = WaListener.clean(sender)
        if (mail.isNotBlank()) return byMail(c, name, mail, idx)
        val sure = nine(numberIn(name).ifEmpty { hint })
        val saved = contacts(c, name)
        val mine = HashSet<String>()
        if (sure.isNotEmpty()) mine.add(sure)
        // two contacts with the same name: only the one that holds the number we know
        val fit = if (sure.isEmpty()) saved else saved.filter { l -> l.any { nine(it) == sure } }
        fit.flatten().forEach { mine.add(nine(it)) }
        val all = idx.values.distinctBy { it.id }
        if (mine.isNotEmpty()) {
            all.filter { t -> numbersOf(t).any { it in mine } }.maxWithOrNull(BEST)?.let { return Match(it) }
            // an open ticket without a number, whose name is saved in the contacts with this one
            all.filter { it.status != "closed" && numbersOf(it).isEmpty() && contacts(c, WaListener.clean(it.name)).flatten().any { n -> nine(n) in mine } }
                .maxByOrNull { it.updated }?.let { return Match(it) }
        }
        if (chat.isNotEmpty()) chatTicket(c, chat)?.let { id -> all.firstOrNull { it.id == id } }?.let { return Match(it) }
        val same = idx[name] ?: return Match(null)
        val his = numbersOf(same)
        // the same name, but both numbers are known and they are not the same person's
        if (sure.isNotEmpty() && his.isNotEmpty() && his.none { it in mine }) return Match(null, true)
        return Match(same)
    }

    /** A mail: its address decides. The name on it is written by the sender, so it counts only while no other address of that person is known. */
    private fun byMail(c: Context, name: String, mail: String, idx: Map<String, Fs.Idx>): Match {
        val all = idx.values.distinctBy { it.id }
        all.filter { it.mail.equals(mail, true) }.maxWithOrNull(BEST)?.let { return Match(it) }
        fun holding(n: Set<String>) = if (n.isEmpty()) null else all.filter { t -> numbersOf(t).any { it in n } }.maxWithOrNull(BEST)
        // the address is saved in the phone's contacts
        holding(setOf(nine(numberByMail(c, mail))) - "")?.let { return Match(it) }
        val same = holding(contacts(c, name).flatten().map { nine(it) }.toSet()) ?: idx[name]
        if (Profile.isManagerName(c, name) && Profile.addressIn(Profile.manager(c).mail).let { it.isNotEmpty() && !it.equals(mail, true) }) return Match(null, same != null, true)
        if (same == null) return Match(null)
        return if (same.mail.isNotBlank()) Match(null, true, true) else Match(same)
    }

    /** The id of a second person's ticket: by the number, or by the mail address. */
    fun ownId(c: Context, sender: String, hint: String, mail: String) =
        if (mail.isNotBlank()) Fs.sha("mail:" + mail.lowercase()) else idByNumber(numberOf(c, sender, hint))

    /** A ticket of a second person with the same name can't take the id made from the name. */
    fun idByNumber(number: String) = Fs.sha("tel:" + nine(number))

    // ---------- a chat's own id (on this phone only) ----------
    // WhatsApp marks each chat with an id. For someone who shows only a nickname it is all there is to know him by.

    private fun p(c: Context) = c.getSharedPreferences("crmnew_chats", Context.MODE_PRIVATE)
    /** Only an id that is really of one chat. */
    fun chatId(raw: String?): String = raw?.trim()?.takeIf { it.endsWith("@lid") || it.endsWith("@s.whatsapp.net") }.orEmpty()
    private fun chatTicket(c: Context, chat: String): String? = p(c).getString("t_" + Fs.sha(chat).take(12), null)
    fun keepChat(c: Context, chat: String, ticket: String) { if (chat.isNotEmpty() && ticket.isNotEmpty()) p(c).edit().putString("t_" + Fs.sha(chat).take(12), ticket).apply() }

    // ---------- once: numbers for tickets from before ----------

    /** Tickets that are named by a number, or by a name with one number in the contacts, get it in their "phone". Nothing else changes. */
    fun fillOnce(c: Context, tickets: List<Fs.Ticket>) {
        val p = p(c)
        if (p.getBoolean("filled", false)) return
        var ok = true
        for (t in tickets) {
            if (t.phone.isNotBlank()) continue
            val n = numberIn(t.name).ifEmpty { t.aliases.firstNotNullOfOrNull { a -> numberIn(a).takeIf { it.isNotEmpty() } }.orEmpty() }
                .ifEmpty { if (t.status == "closed") "" else contacts(c, WaListener.clean(t.name)).flatten().distinctBy { nine(it) }.singleOrNull().orEmpty() }
            if (n.isNotEmpty() && !Fs.updateTicket(c, t.id, mapOf("phone" to n), mark = false)) ok = false
        }
        if (ok) p.edit().putBoolean("filled", true).apply()
    }

    // ---------- adding to the contacts ----------

    const val ADD = 61

    /** The phone's own screen for a new contact, or for adding the number to one that exists. The user saves there; the app writes nothing in the contacts. */
    fun add(a: android.app.Activity, phone: String, name: String, existing: Boolean) {
        val i = if (existing) Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
            else Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
        val d = digits(phone)
        i.putExtra(ContactsContract.Intents.Insert.PHONE, if (d.startsWith("972")) "0" + d.drop(3) else if (phone.trim().startsWith("+")) "+$d" else phone)
            .putExtra(ContactsContract.Intents.Insert.PHONE_TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            .putExtra("finishActivityOnSaveCompleted", true)
        if (!existing && numberIn(name).isEmpty()) i.putExtra(ContactsContract.Intents.Insert.NAME, name.trimStart('~', ' '))
        try { a.startActivityForResult(i, ADD) }
        catch (_: Exception) { android.widget.Toast.makeText(a, "אפליקציית אנשי הקשר לא נפתחה", android.widget.Toast.LENGTH_LONG).show() }
    }

    /**
     * After the user saved the contact: the ticket takes the name, and the old name stays as an alias, so messages under either one
     * join it. Returns the new name, or "" when the number is not in the contacts or nothing changed.
     */
    fun nameTicket(c: Context, t: Fs.Ticket): String {
        val phone = t.phone.ifBlank { numberIn(t.name) }
        val n = WaListener.clean(nameOf(c, phone))
        if (n.isEmpty() || n == WaListener.clean(t.name)) return ""
        forget(n); forget(t.name)
        return if (Fs.rename(c, t.id, n, t.name)) n else ""
    }
}
