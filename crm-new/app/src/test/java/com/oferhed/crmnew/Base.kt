package com.oferhed.crmnew

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.json.JSONObject
import org.junit.Before
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The phone's contacts of the tests: (contact id, name, number, mail). */
class FakeContacts : ContentProvider() {
    data class One(val id: Long, val name: String, val number: String, val mail: String = "")
    companion object { val list = ArrayList<One>() }
    override fun onCreate() = true
    override fun query(u: Uri, cols: Array<String>?, sel: String?, args: Array<String>?, sort: String?): Cursor {
        val path = u.path.orEmpty(); val last = u.lastPathSegment.orEmpty()
        val rows = when {
            path.contains("phone_lookup") -> list.filter { Who.nine(it.number) == Who.nine(last) }
            path.endsWith("/contacts") -> list
            path.contains("emails/lookup") -> list.filter { it.mail.equals(last, true) }
            sel?.startsWith("contact_id") == true -> list.filter { it.id.toString() == args!![0] }
            else -> list.filter { it.name == args!![0] }
        }
        return MatrixCursor(cols!!).apply { rows.forEach { r -> addRow(cols.map { k -> when (k) { "data1" -> r.number; "contact_id" -> r.id; else -> r.name } }) } }
    }
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}

/** Every flow test starts from an empty phone, an empty cloud and no internet. */
abstract class Base {
    protected lateinit var c: Context
    protected val wa = "com.whatsapp.w4b"
    protected val now get() = System.currentTimeMillis()

    private fun clear(o: Any, field: String) = (o::class.java.getDeclaredField(field).apply { isAccessible = true }.get(o) as MutableMap<*, *>).clear()

    @Before fun start() {
        FakeNet.install(); FakeNet.reset(); FakeContacts.list.clear(); People.clear()
        c = RuntimeEnvironment.getApplication()
        // the objects live as long as the test run: nothing of the last test stays
        for ((n, v) in listOf("list" to null, "index" to null, "modeCache" to null, "tasksRead" to null, "followRead" to null)) Fs::class.java.getDeclaredField(n).apply { isAccessible = true }.set(Fs, v)
        clear(Fs, "dirty"); clear(Ai, "resting"); clear(Ai, "lastAsk"); clear(Who, "byName")
        java.io.File(c.applicationInfo.dataDir, "shared_prefs").list()?.forEach { c.getSharedPreferences(it.removeSuffix(".xml"), 0).edit().clear().commit() }
        c.getSharedPreferences("crmnew", 0).edit().clear().putString("uid", "u").putString("refresh", "r").commit()
        Robolectric.buildContentProvider(FakeContacts::class.java).create("com.android.contacts")
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.READ_CONTACTS)
        Filter.setQuietSec(c, 0)
        Ai.setGeminiKey(c, "free")
    }

    protected fun write(who: String, text: String, at: Long = now, hint: String = "", chat: String = "") { Filter.incoming(c, who, text, wa, at, hint, chat = chat); Filter.process(c) }
    protected fun s(o: JSONObject, k: String) = o.optJSONObject(k)?.optString("stringValue") ?: ""
    protected fun tickets() = Fs.tickets(c)!!
    /** The minutes until the next try are over. */
    protected fun noWait() {
        val f = c.getSharedPreferences("crmnew_filter", 0); val all = JSONObject(f.getString("pending", "{}")!!)
        all.keys().forEach { all.getJSONObject(it).remove("retryAt") }; f.edit().putString("pending", all.toString()).commit()
    }
}
