package com.oferhed.crm

import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object Net {
    private val pool = Executors.newFixedThreadPool(2)

    /** POST JSON in the background. Apps Script answers with a redirect - the message is already saved by then. */
    fun postJson(url: String, json: String, done: ((Boolean) -> Unit)? = null) {
        pool.execute {
            var ok = false
            for (attempt in 1..3) {
                try {
                    val con = URL(url).openConnection() as HttpURLConnection
                    con.requestMethod = "POST"
                    con.instanceFollowRedirects = false
                    con.connectTimeout = 15000
                    con.readTimeout = 30000
                    con.doOutput = true
                    con.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    con.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    val code = con.responseCode
                    con.disconnect()
                    if (code in 200..399) { ok = true; break }
                } catch (e: Exception) {
                    // try again shortly (no network, timeout)
                }
                try { Thread.sleep(5000L * attempt) } catch (_: InterruptedException) {}
            }
            done?.invoke(ok)
        }
    }
}
