package com.oferhed.crm

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/** One screen with every step of the installation, each with a check mark when done. */
class SetupActivity : AppCompatActivity() {

    private lateinit var box: LinearLayout
    private val pickVoice = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        if (VoiceNotes.add(this, uri)) Toast.makeText(this, "תמלול הודעות קוליות פעיל ✔", Toast.LENGTH_LONG).show()
        else Toast.makeText(this, "זו לא תיקיית ההודעות הקוליות. צריך לבחור את התיקייה שהשם שלה נגמר ב-Voice Notes", Toast.LENGTH_LONG).show()
        render()
    }
    private val scan = registerForActivityResult(ScanContract()) { r ->
        val text = r.contents ?: return@registerForActivityResult
        if (Config.apply(this, text)) {
            Toast.makeText(this, "החיבור ל-CRM הוגדר ✔", Toast.LENGTH_LONG).show()
            PushService.start(this)
        } else Toast.makeText(this, "זה לא קוד ההתקנה של ה-CRM", Toast.LENGTH_LONG).show()
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(40, 50, 40, 60)
        }
        setContentView(ScrollView(this).apply { addView(box) })
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun hasNotifAccess(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)

    private fun hasOverlay(): Boolean = Settings.canDrawOverlays(this)

    private fun noBatteryLimit(): Boolean =
        (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    private fun canNotify(): Boolean = NotificationManagerCompat.from(this).areNotificationsEnabled()

    private fun render() {
        box.removeAllViews()
        title("התקנת CRM עוזר")
        note("עוברים על השלבים לפי הסדר. כל שלב שהושלם מסומן ב-✅")

        step(Config.isSet(this), "1. חיבור ל-CRM",
            "בגיליון ה-CRM במחשב: בתפריט CRM (או 🔧 התקנה) בוחרים \"קוד לטלפון (QR)\". סורקים כאן את הקוד.",
            if (Config.isSet(this)) "סריקה מחדש של קוד QR" else "סריקת קוד QR", always = true) {
            scan.launch(ScanOptions().setPrompt("כוון את המצלמה לקוד שבגיליון").setBeepEnabled(false).setOrientationLocked(false))
        }
        small("או הדבקת קוד ההתקנה כטקסט") { pasteDialog() }

        step(hasNotifAccess(), "2. קליטת הודעות וואטסאפ",
            "מאשרים ל-CRM עוזר גישה להתראות, כדי שהודעות חדשות ייכנסו ל-CRM (במקום MacroDroid).",
            "פתיחת הרשאת התראות") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        step(hasOverlay(), "3. פתיחת וואטסאפ מפקודות",
            "\"הצגה מעל אפליקציות אחרות\" – כדי שפקודה מ-Claude תפתח וואטסאפ / חיוג / Waze גם כשהאפליקציה ברקע.",
            "פתיחת ההרשאה") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        step(noBatteryLimit(), "4. בלי הגבלת סוללה",
            "כדי שהטלפון לא יכבה את האפליקציה ברקע.",
            "ביטול הגבלת סוללה") {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        if (Build.VERSION.SDK_INT >= 33) {
            step(canNotify(), "5. התראות", "כדי שיופיע \"CRM עוזר פעיל\" והאפליקציה תישאר מחוברת.", "אישור התראות") {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        }

        val calNames = CalendarSync.calendars(this).filter { it.first in CalendarSync.selected(this) }.joinToString(", ") { it.second }
        step(calNames.isNotEmpty(), if (Build.VERSION.SDK_INT >= 33) "6. פגישות מהיומן (רשות)" else "5. פגישות מהיומן (רשות)",
            if (calNames.isEmpty()) "בוחרים את היומן של הטלפון (Google או Outlook), ופגישות השבוע הקרוב ייכנסו ל-CRM לבד."
            else "יומן פגישות: $calNames",
            if (calNames.isEmpty()) "בחירת יומן" else "שינוי היומן", always = true) { chooseCalendars() }

        val voiceNum = if (Build.VERSION.SDK_INT >= 33) "7" else "6"
        step(VoiceNotes.isOn(this), "$voiceNum. תמלול הודעות קוליות (רשות)",
            if (VoiceNotes.isOn(this)) "פעיל. תיקייה: ${VoiceNotes.folderNames(this)}. הודעה קולית מתושב נכנסת ל-CRM כטקסט."
            else "מאשרים ל-CRM עוזר לקרוא רק את תיקיית ההודעות הקוליות של וואטסאפ, לא את כל הטלפון. כך הודעה קולית מתושב נכנסת ל-CRM כטקסט.",
            if (VoiceNotes.isOn(this)) "הוספת תיקייה נוספת" else "בחירת תיקיית ההודעות הקוליות", always = true) { chooseVoiceFolder() }
        if (VoiceNotes.isOn(this)) small("ביטול תמלול הודעות קוליות") { VoiceNotes.clear(this); render() }

        title("הגדרות")
        check("קליטת הודעות פעילה", Config.intakeOn(this)) { Config.setIntakeOn(this, it) }
        val prefs = getSharedPreferences("crm_config", MODE_PRIVATE)
        val pk = NotifListener.packages(this)
        check("לקלוט גם מוואטסאפ רגיל (לא רק ביזנס)", pk.contains("com.whatsapp")) { on ->
            val set = NotifListener.packages(this).toMutableSet()
            if (on) set.add("com.whatsapp") else set.remove("com.whatsapp")
            set.add("com.whatsapp.w4b")
            prefs.edit().putString("pkgs", set.joinToString(",")).apply()
        }
        check("לקלוט שיחות שלא נענו (במקום המקרו Crm 2)", CallReceiver.enabled(this)) { on ->
            CallReceiver.setEnabled(this, on)
            if (on) ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS), 2)
        }
        note(Config.summary(this))

        title("בדיקה")
        small("פתיחת וואטסאפ עם הודעת בדיקה") { Opener.open(this, "whatsapp://send?text=" + Uri.encode("בדיקה מ-CRM עוזר")) }

        val done = Button(this).apply {
            text = "סיום – למסך ה-CRM"
            setOnClickListener { startActivity(Intent(this@SetupActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)); finish() }
        }
        box.addView(done, lp(top = 40))
    }

    private fun chooseVoiceFolder() {
        val choices = arrayOf("וואטסאפ ביזנס", "וואטסאפ רגיל")
        AlertDialog.Builder(this).setTitle("מאיזה וואטסאפ לתמלל הודעות קוליות?")
            .setItems(choices) { _, i ->
                val business = i == 0
                AlertDialog.Builder(this).setTitle("בחירת התיקייה")
                    .setMessage("במסך שייפתח אמורה להופיע התיקייה \"" +
                        (if (business) "WhatsApp Business Voice Notes" else "WhatsApp Voice Notes") +
                        "\". לוחצים למטה \"שימוש בתיקייה הזו\" ואז \"אפשר\".\n\n" +
                        "אם נפתחה תיקייה אחרת: Android ← media ← " + (if (business) "com.whatsapp.w4b ← WhatsApp Business ← Media ← WhatsApp Business Voice Notes" else "com.whatsapp ← WhatsApp ← Media ← WhatsApp Voice Notes") + ".")
                    .setPositiveButton("המשך") { _, _ ->
                        try { pickVoice.launch(VoiceNotes.initialUri(business)) }
                        catch (e: Exception) { Toast.makeText(this, "לא הצלחתי לפתוח את בחירת התיקייה", Toast.LENGTH_LONG).show() }
                    }.setNegativeButton("ביטול", null).show()
            }.setNegativeButton("ביטול", null).show()
    }

    private fun chooseCalendars() {
        if (!CalendarSync.hasPermission(this)) {
            val prefs = getSharedPreferences("crm_config", MODE_PRIVATE)
            val askedBefore = prefs.getBoolean("calAsked", false)
            if (askedBefore && !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.READ_CALENDAR)) {
                // the phone no longer shows the question after a refusal: send them to the app's permissions
                AlertDialog.Builder(this).setTitle("צריך לאשר גישה ליומן")
                    .setMessage("הטלפון כבר לא שואל לבד. במסך שייפתח: הרשאות ← יומן ← לאפשר. ואז חוזרים לכאן ולוחצים שוב \"בחירת יומן\".")
                    .setPositiveButton("פתיחת ההרשאות") { _, _ ->
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }.setNegativeButton("ביטול", null).show()
                return
            }
            prefs.edit().putBoolean("calAsked", true).apply()
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_CALENDAR), 3); return
        }
        val cals = CalendarSync.calendars(this)
        if (cals.isEmpty()) {
            AlertDialog.Builder(this).setTitle("לא נמצא יומן בטלפון")
                .setMessage("ה-CRM קורא את היומן שמסונכרן לטלפון.\n\n" +
                    "יומן Outlook: באפליקציית Outlook ← הגדרות ← החשבון ← להפעיל \"סנכרון יומנים\".\n\n" +
                    "יומן Google: הגדרות הטלפון ← חשבונות ← Google ← להפעיל סנכרון של יומן Google.\n\n" +
                    "אחרי דקה חוזרים לכאן ולוחצים שוב \"בחירת יומן\".")
                .setPositiveButton("הבנתי", null).show()
            return
        }
        val sel = CalendarSync.selected(this).toMutableSet()
        val checked = cals.map { it.first in sel }.toBooleanArray()
        AlertDialog.Builder(this).setTitle("מאיזה יומן לקחת פגישות ל-CRM?")
            .setMultiChoiceItems(cals.map { it.second }.toTypedArray(), checked) { _, i, on ->
                if (on) sel.add(cals[i].first) else sel.remove(cals[i].first)
            }
            .setPositiveButton("שמירה") { _, _ ->
                CalendarSync.setSelected(this, sel)
                PushService.start(this)
                Thread { CalendarSync.sync(applicationContext) }.start()
                render()
            }.setNegativeButton("ביטול", null).show()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 3 && results.isNotEmpty() && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) chooseCalendars()
        render()
    }

    private fun pasteDialog() {
        val et = EditText(this).apply { hint = "{\"app\":...}"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        AlertDialog.Builder(this).setTitle("הדבקת קוד ההתקנה").setView(et)
            .setPositiveButton("שמירה") { _, _ ->
                if (Config.apply(this, et.text.toString())) { PushService.start(this); Toast.makeText(this, "נשמר ✔", Toast.LENGTH_SHORT).show() }
                else Toast.makeText(this, "הקוד לא תקין", Toast.LENGTH_LONG).show()
                render()
            }.setNegativeButton("ביטול", null).show()
    }

    /* ---------- small view helpers ---------- */
    private fun lp(top: Int = 12) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = top }

    private fun title(t: String) = box.addView(TextView(this).apply {
        text = t; textSize = 22f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.parseColor("#1F3A5F")); gravity = Gravity.START
    }, lp(36))

    private fun note(t: String) = box.addView(TextView(this).apply { text = t; textSize = 15f; setTextColor(Color.DKGRAY) }, lp())

    private fun step(ok: Boolean, head: String, desc: String, button: String, always: Boolean = false, action: () -> Unit) {
        box.addView(TextView(this).apply {
            text = (if (ok) "✅ " else "⬜ ") + head; textSize = 18f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (ok) Color.parseColor("#1B8A3A") else Color.BLACK)
        }, lp(30))
        note(desc)
        if (!ok || always) box.addView(Button(this).apply { text = button; setOnClickListener { action() } }, lp())
    }

    private fun small(t: String, action: () -> Unit) = box.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = t; setTextColor(Color.parseColor("#1F3A5F")); setOnClickListener { action() }
    }, lp(4))

    private fun check(t: String, on: Boolean, change: (Boolean) -> Unit) = box.addView(CheckBox(this).apply {
        text = t; textSize = 16f; isChecked = on; setOnCheckedChangeListener { _, v -> change(v) }
    }, lp())
}
