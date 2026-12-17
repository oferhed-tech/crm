package com.oferhed.crm

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * Opens only the small set of destinations the CRM legitimately needs.
 * Push commands and WebView bridge calls must never be able to launch arbitrary
 * Android intents (intent:, file:, content:, javascript:, ...).
 */
object Opener {
    private val allowedSchemes = setOf("whatsapp", "tel", "mailto", "sms", "smsto", "waze", "google.navigation", "geo")
    private val allowedHttpsHosts = setOf(
        "wa.me", "api.whatsapp.com", "chat.whatsapp.com",
        "waze.com", "www.waze.com",
        "google.com", "www.google.com", "maps.google.com"
    )

    fun isAllowed(raw: String): Boolean {
        val uri = try { Uri.parse(raw.trim()) } catch (_: Exception) { return false }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme in allowedSchemes) return true
        if (scheme != "https") return false
        val host = uri.host?.lowercase() ?: return false
        if (host !in allowedHttpsHosts) return false
        // google.com is allowed only for Maps links, not arbitrary Google pages.
        if ((host == "google.com" || host == "www.google.com") && !(uri.path ?: "").startsWith("/maps")) return false
        return true
    }

    /** true for allowlisted links that belong to another app, not to the CRM screen */
    fun isExternal(url: String): Boolean = isAllowed(url)

    fun open(c: Context, url: String): Boolean {
        val target = url.trim()
        if (!isAllowed(target)) return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // Do not let a crafted link grant access to our content providers.
                removeFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            c.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            if (target.startsWith("waze://")) {
                val q = Uri.parse(target).getQueryParameter("q") ?: ""
                if (q.isNotBlank()) return open(c, "google.navigation:q=" + Uri.encode(q))
            }
            Toast.makeText(c, "אין אפליקציה שיכולה לפתוח את זה", Toast.LENGTH_SHORT).show()
            false
        } catch (_: Exception) {
            false
        }
    }
}
