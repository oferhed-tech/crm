package com.oferhed.crmnew

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.Switch

/** The styles: navy and light blue (the default), black-white minimal, dark, warm. Chosen in Settings. */
object Style {
    data class Pal(
        val name: String, val dark: Boolean,
        val bg: Int, val surface: Int, val border: Int, val text: Int, val sub: Int, val muted: Int,
        val accent: Int, val onAccent: Int, val soft: Int, val mine: Int,
        val ok: Int, val warn: Int, val danger: Int, val serifTitle: Boolean,
        /** A dark navy header over a light page. */
        val navyHead: Boolean = false
    )

    val LIGHT = Pal("שחור-לבן", false,
        0xFFFAFAF8.toInt(), 0xFFFFFFFF.toInt(), 0xFFEBEBE6.toInt(), 0xFF111111.toInt(), 0xFF3A3A36.toInt(), 0xFF6B6B66.toInt(),
        0xFF111111.toInt(), 0xFFFFFFFF.toInt(), 0xFFF2F2EE.toInt(), 0xFFEBEBE6.toInt(),
        0xFF1B7F3B.toInt(), 0xFF8A5A00.toInt(), 0xFFA33A24.toInt(), false)
    val DARK = Pal("כהה", true,
        0xFF0E1014.toInt(), 0xFF171A21.toInt(), 0xFF262A33.toInt(), 0xFFF2EFE8.toInt(), 0xFFD8D4CA.toInt(), 0xFF9A9890.toInt(),
        0xFFC9A45C.toInt(), 0xFF14110A.toInt(), 0xFF22262F.toInt(), 0xFF2E2818.toInt(),
        0xFF8FC79A.toInt(), 0xFFE0B26A.toInt(), 0xFFF0B48A.toInt(), false)
    val WARM = Pal("חם", false,
        0xFFF5EFE3.toInt(), 0xFFFFFCF6.toInt(), 0xFFE6DCCB.toInt(), 0xFF2A2420.toInt(), 0xFF5A4B3A.toInt(), 0xFF7A6E60.toInt(),
        0xFF9A6324.toInt(), 0xFFFFFFFF.toInt(), 0xFFEFE6D6.toInt(), 0xFFF1E3CC.toInt(),
        0xFF2F6B3A.toInt(), 0xFF8A5A00.toInt(), 0xFF9C3F22.toInt(), true)
    val NAVY = Pal("כחול כהה וענבר", false,
        0xFFF6F1E7.toInt(), 0xFFFFFDF8.toInt(), 0xFFE8DFCD.toInt(), 0xFF1F2430.toInt(), 0xFF4A4F5C.toInt(), 0xFF7D8290.toInt(),
        0xFFD9952A.toInt(), 0xFF1A1405.toInt(), 0xFFF8EBD2.toInt(), 0xFFF2E6CF.toInt(),
        0xFF2F6B3A.toInt(), 0xFF8A5A00.toInt(), 0xFFA33A24.toInt(), false, navyHead = true)
    val ALL = listOf("navy" to NAVY, "light" to LIGHT, "dark" to DARK, "warm" to WARM)

    /** The amber of the "דחוף" tag, the same in every style. */
    const val GOLD = 0xFFE2A23B.toInt()
    const val ON_GOLD = 0xFF1A1405.toInt()

    /** One color per status, for the bar on the side of a card and the dots. */
    /** The back arrow at the top of an inner screen (points right, the way back in Hebrew). */
    fun back(a: android.app.Activity, click: () -> Unit) = android.widget.TextView(a).apply {
        text = "→"; textSize = 20f; gravity = android.view.Gravity.CENTER; setTextColor(T.text)
        contentDescription = "חזרה"
        background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(T.soft) }
        setOnClickListener { click() }
    }

    /** True when the header is dark (dark styles and the navy header). */
    fun darkHead() = T.dark || T.navyHead

    fun statusColor(k: String) = when (k) {
        "new" -> 0xFF2E7DD7.toInt(); "work" -> 0xFFF2A93B.toInt(); "dept" -> 0xFFE07B39.toInt()
        "res" -> 0xFF7B61C9.toInt(); else -> 0xFF4C9A68.toInt()
    }

    lateinit var T: Pal

    fun key(c: Context): String {
        val p = c.getSharedPreferences("crmnew", Context.MODE_PRIVATE)
        // version 23: navy and light blue becomes the style once; the others stay in Settings
        if (!p.getBoolean("navy23", false)) { p.edit().putBoolean("navy23", true).putString("style", "navy").apply() }
        return p.getString("style", "navy") ?: "navy"
    }
    fun set(c: Context, k: String) = c.getSharedPreferences("crmnew", Context.MODE_PRIVATE).edit().putString("style", k).apply()

    /** Call before super.onCreate in every screen. */
    fun apply(a: Activity, dialog: Boolean = false) {
        T = ALL.firstOrNull { it.first == key(a) }?.second ?: NAVY
        a.setTheme(when {
            dialog && T.dark -> android.R.style.Theme_Material_Dialog_NoActionBar
            dialog -> android.R.style.Theme_Material_Light_Dialog_NoActionBar
            T.dark -> android.R.style.Theme_Material_NoActionBar
            else -> android.R.style.Theme_Material_Light_NoActionBar
        })
        if (!dialog) {
            a.window.statusBarColor = T.bg
            a.window.navigationBarColor = T.bg
            @Suppress("DEPRECATION")
            a.window.decorView.systemUiVisibility = if (T.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }

    fun dialogTheme() = if (T.dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert

    fun title(): Typeface = if (T.serifTitle) Typeface.create(Typeface.SERIF, Typeface.BOLD) else Typeface.DEFAULT_BOLD

    /** Thin rounded buttons and themed fields, on a whole screen. */
    fun paint(v: View, density: Float) {
        when (v) {
            is Button -> {
                v.isAllCaps = false
                v.stateListAnimator = null
                v.setTextColor(T.accent)
                v.background = GradientDrawable().apply {
                    cornerRadius = 12 * density; setColor(T.surface); setStroke((1 * density).toInt(), T.border)
                }
                v.minHeight = (40 * density).toInt(); v.minimumHeight = (40 * density).toInt()
            }
            is EditText -> { v.setTextColor(T.text); v.setHintTextColor(T.muted) }
            is Switch -> v.setTextColor(T.text)
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) paint(v.getChildAt(i), density)
    }
}

