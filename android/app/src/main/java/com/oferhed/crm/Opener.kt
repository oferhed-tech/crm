package com.oferhed.crm

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/** Opens WhatsApp / dialer / Waze / mail straight away - no "open in app?" question. */
object Opener {

    /** true for links that belong to another app, not to the CRM screen */
    fun isExternal(url: String): Boolean {
        val u = url.lowercase()
        if (!u.startsWith("http")) return !u.startsWith("about:") && !u.startsWith("data:") && !u.startsWith("blob:") && !u.startsWith("javascript:")
        return u.contains("://wa.me/") || u.contains("api.whatsapp.com") || u.contains("waze.com/ul") ||
            u.contains("google.com/maps") || u.contains("maps.google.")
    }

    fun open(c: Context, url: String): Boolean {
        return try {
            val intent = if (url.startsWith("intent:")) {
                Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            } else {
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            c.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            // waze not installed -> fall back to the web address, which opens Google Maps / browser
            if (url.startsWith("waze://")) {
                val q = Uri.parse(url).getQueryParameter("q") ?: ""
                return open(c, "google.navigation:q=" + Uri.encode(q))
            }
            Toast.makeText(c, "אין אפליקציה שיכולה לפתוח את זה", Toast.LENGTH_SHORT).show()
            false
        } catch (e: Exception) {
            false
        }
    }
}
