package com.oferhed.crmnew

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything one user sets for themselves (in the first-run wizard or in Settings).
 * Nothing here is fixed in the code, so anyone can install the app and set their own.
 */
object Profile {
    private fun p(c: Context) = c.getSharedPreferences("crmnew_profile", Context.MODE_PRIVATE)

    /** How the user's own messages are labelled in a ticket. */
    fun me(c: Context): String { former(c); return p(c).getString("me", "") ?: "" }
    fun setMe(c: Context, v: String) {
        val was = former(c) + me(c); val now = v.trim()
        p(c).edit().putStringSet(FORMER, was.filter { it.isNotEmpty() && it != now }.toSet()).putString("me", now).apply()
    }

    private const val FORMER = "former"
    /**
     * Names the user's own messages were saved under before. The first system has one from the time a single name was
     * fixed in the code: it is written once in that system's own settings, and no other phone knows it.
     */
    private fun former(c: Context): Set<String> {
        p(c).getStringSet(FORMER, null)?.let { return it }
        if (Fs.isUsers(c)) return emptySet()
        val e = p(c).edit().putStringSet(FORMER, setOf(FIRST))
        if (p(c).getString("me", "").isNullOrBlank()) e.putString("me", FIRST)
        e.commit()
        return setOf(FIRST)
    }
    private const val FIRST = "עופר"

    /** The title at the top of the app: "המוקד של" and the user's first name. */
    fun title(c: Context): String = me(c).trim().split(Regex("\\s+")).first().let { if (it.isEmpty()) "המוקד שלי" else "המוקד של $it" }

    /** Is this the user himself, under the name he has now or one he had before? */
    fun isMe(c: Context, sender: String): Boolean {
        val s = WaListener.clean(sender)
        return s == "אני" || s in former(c) || (me(c).isNotEmpty() && s == me(c))
    }
    fun myLabel(c: Context): String = me(c).ifEmpty { "אני" }

    /** A few words about the office, for the AI ("לשכת סגן ראש העיר", "מוקד שירות"...). */
    fun org(c: Context): String = p(c).getString("org", "") ?: ""
    fun setOrg(c: Context, v: String) = p(c).edit().putString("org", v.trim()).apply()

    // ---------- the manager ----------

    data class Manager(val name: String, val phone: String, val mail: String) {
        val set get() = name.isNotBlank() || phone.isNotBlank() || mail.isNotBlank()
    }

    fun manager(c: Context) = Manager(p(c).getString("mName", "") ?: "", p(c).getString("mPhone", "") ?: "", p(c).getString("mMail", "") ?: "")
    fun setManager(c: Context, m: Manager) = p(c).edit()
        .putString("mName", m.name.trim()).putString("mPhone", m.phone.trim()).putString("mMail", m.mail.trim().lowercase()).apply()

    private fun digits(s: String) = s.filter { it.isDigit() }.let { if (it.startsWith("972")) "0" + it.drop(3) else it }

    private val ADDRESS = Regex("[^\\s@<>\"',;:()]+@[^\\s@<>\"',;:()]+\\.[^\\s@<>\"',;:()]{2,}")
    /** The mail address in a text ("name <a@b.co.il>"), or "". */
    fun addressIn(s: String) = ADDRESS.find(s)?.value?.lowercase()?.trim('.').orEmpty()
    /** Is this a whole mail address? An empty one is fine: the mail is not a must. */
    fun mailFits(s: String) = s.isBlank() || ADDRESS.matches(s.trim())
    const val BAD_MAIL = "כתובת המייל של המנהל לא שלמה. היא צריכה להיראות כמו name@example.com"

    /**
     * Is this WhatsApp / mail / call from the manager? By the number, the name as saved, or the address. A name can be written by
     * anyone in a mail, so when both the sender's address and the manager's are known only the address counts, whole.
     */
    fun isManager(c: Context, sender: String, extra: String = ""): Boolean {
        val m = manager(c)
        if (!m.set) return false
        val s = WaListener.clean(sender)
        val from = addressIn(extra).ifEmpty { addressIn(s) }; val his = addressIn(m.mail)
        if (from.isNotEmpty() && his.isNotEmpty()) return from == his
        if (isManagerName(c, s)) return true
        val d = digits(s)
        return m.phone.isNotBlank() && d.length >= 9 && digits(m.phone).takeLast(9) == d.takeLast(9)
    }
    fun isManagerName(c: Context, sender: String) = manager(c).name.let { it.isNotBlank() && WaListener.clean(sender) == WaListener.clean(it) }

    // ---------- mailboxes ----------

    /** type: gmail | outlook. kind: the label the user chose (עבודה, פרטי, their own word, or empty).
     *  mode: kept for older saves; whether Gmail is read directly is decided live by SheetSync.gmailLive. */
    data class Box(val name: String, val type: String, val address: String, val kind: String, val mode: String = "notif")

    fun boxes(c: Context): List<Box> {
        val list = try {
            val a = JSONArray(p(c).getString("boxes", "[]"))
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                Box(it.optString("name"), it.optString("type"), it.optString("address"), it.optString("kind"), it.optString("mode", "notif"))
            }
        } catch (e: Exception) { emptyList() }
        // up to version 17 the wizard put "עבודה" on a Gmail box by itself; the user now picks the label
        if (!p(c).getBoolean("labels18", false)) {
            p(c).edit().putBoolean("labels18", true).apply()
            val fixed = list.map { if (it.type == "gmail" && it.kind == "עבודה" && it.name.isBlank()) it.copy(kind = "") else it }
            if (fixed != list) { setBoxes(c, fixed); return fixed }
        }
        return list
    }

    fun setBoxes(c: Context, list: List<Box>) = p(c).edit().putString("boxes", JSONArray().apply {
        list.forEach { put(JSONObject().put("name", it.name).put("type", it.type).put("address", it.address).put("kind", it.kind).put("mode", it.mode)) }
    }.toString()).apply()

    const val GMAIL = "com.google.android.gm"
    const val OUTLOOK = "com.microsoft.office.outlook"

    /** The mailbox a mail notification belongs to, or null when no listed box fits (then it is ignored). */
    fun boxFor(c: Context, pkg: String, account: String): Box? {
        val type = when (pkg) { GMAIL -> "gmail"; OUTLOOK -> "outlook"; else -> return null }
        val mine = boxes(c).filter { it.type == type }
        if (mine.isEmpty()) return null
        val acc = account.lowercase()
        return mine.firstOrNull { it.address.isNotBlank() && acc.contains(it.address.lowercase()) }
            ?: mine.firstOrNull { it.address.isBlank() }
            ?: if (acc.isBlank() && mine.size == 1) mine[0] else null
    }

    // ---------- first run ----------

    fun wizardDone(c: Context) = p(c).getBoolean("wizard", false)
    fun setWizardDone(c: Context) = p(c).edit().putBoolean("wizard", true).apply()
}
