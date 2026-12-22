package com.oferhed.crm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Persistent outbox for intake events (WhatsApp notifications, missed calls, meetings).
 *
 * An event is written to disk before any network attempt and removed only after the
 * server accepts it. Every event carries a stable eventId/idempotencyKey, so a retry
 * after a timeout can be deduplicated by the Apps Script instead of creating a
 * second CRM message.
 */
object Net {
    private const val PREFS = "crm_outbox"
    private const val KEY = "queue"
    private const val DELIVERED_KEY = "delivered"
    private const val MAX_DELIVERED = 2000
    private const val MAX_QUEUE = 1000
    private const val MAX_ATTEMPTS = 60
    private val worker = Executors.newSingleThreadExecutor()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var appContext: Context? = null

    fun eventId(prefix: String, vararg parts: String): String {
        val raw = (listOf(prefix) + parts).joinToString("\u001f")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return prefix + "-" + digest.joinToString("") { "%02x".format(it) }.take(40)
    }

    /**
     * Queue [json] for delivery. Returns true when it is safely persisted (or was
     * already queued), not merely when a network attempt was started.
     */
    fun postJson(
        context: Context,
        url: String,
        json: String,
        eventId: String = "event-" + UUID.randomUUID(),
        done: ((Boolean) -> Unit)? = null
    ): Boolean {
        val ctx = context.applicationContext
        appContext = ctx
        val body = try {
            JSONObject(json).apply {
                if (!has("eventId")) put("eventId", eventId)
                if (!has("idempotencyKey")) put("idempotencyKey", eventId)
            }.toString()
        } catch (_: Exception) {
            json
        }

        val queued = synchronized(this) {
            if (loadDelivered(ctx).contains(eventId)) return@synchronized true
            val queue = load(ctx)
            if ((0 until queue.length()).any { queue.optJSONObject(it)?.optString("id") == eventId }) {
                true
            } else {
                while (queue.length() >= MAX_QUEUE) queue.remove(0)
                queue.put(JSONObject().apply {
                    put("id", eventId)
                    put("url", url)
                    put("body", body)
                    put("attempts", 0)
                    put("next", 0L)
                    put("created", System.currentTimeMillis())
                })
                save(ctx, queue)
            }
        }
        if (queued) flush(ctx)
        done?.invoke(queued)
        return queued
    }

    /** True when this event was already delivered or is waiting in the outbox. */
    fun isKnown(context: Context, eventId: String): Boolean = synchronized(this) {
        val ctx = context.applicationContext
        if (loadDelivered(ctx).contains(eventId)) return@synchronized true
        val queue = load(ctx)
        (0 until queue.length()).any { queue.optJSONObject(it)?.optString("id") == eventId }
    }

    /** Start/resume delivery. Safe to call on every app/service start. */
    fun flush(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        worker.execute { drain(ctx) }
    }

    private fun drain(ctx: Context) {
        while (true) {
            val item = synchronized(this) {
                val queue = load(ctx)
                val now = System.currentTimeMillis()
                (0 until queue.length())
                    .mapNotNull { queue.optJSONObject(it) }
                    .firstOrNull { it.optLong("next", 0L) <= now }
            } ?: return

            val id = item.optString("id")
            val ok = postOnce(item.optString("url"), item.optString("body"))
            var delayMs = 0L
            synchronized(this) {
                val queue = load(ctx)
                val index = (0 until queue.length()).firstOrNull {
                    queue.optJSONObject(it)?.optString("id") == id
                }
                if (index != null) {
                    if (ok) {
                        queue.remove(index)
                        rememberDelivered(ctx, id)
                    } else {
                        val current = queue.getJSONObject(index)
                        val attempts = current.optInt("attempts", 0) + 1
                        if (attempts >= MAX_ATTEMPTS) {
                            queue.remove(index)
                        } else {
                            delayMs = min(30L * 60_000L, 15_000L shl min(attempts, 7))
                            current.put("attempts", attempts)
                            current.put("next", System.currentTimeMillis() + delayMs)
                        }
                    }
                    save(ctx, queue)
                }
            }
            if (!ok && delayMs > 0) {
                // Other due events can still proceed; this one waits for its backoff.
                val hasDue = synchronized(this) {
                    val queue = load(ctx)
                    val now = System.currentTimeMillis()
                    (0 until queue.length()).any {
                        queue.optJSONObject(it)?.optLong("next", 0L)?.let { next -> next <= now } == true
                    }
                }
                if (!hasDue) {
                    scheduler.schedule({ appContext?.let { flush(it) } }, delayMs, TimeUnit.MILLISECONDS)
                    return
                }
            }
        }
    }

    private fun postOnce(url: String, json: String): Boolean {
        if (!url.startsWith("https://")) return false
        var con: HttpURLConnection? = null
        return try {
            con = URL(url).openConnection() as HttpURLConnection
            con.requestMethod = "POST"
            con.instanceFollowRedirects = false
            con.connectTimeout = 15_000
            con.readTimeout = 60_000 // a voice message is transcribed before the script answers
            con.doOutput = true
            con.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            con.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val code = con.responseCode
            if (code !in 200..399) return false
            // Apps Script may answer 200 with {"ok":false,...}; do not drop the event then.
            val response = try {
                con.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().take(4096) }
            } catch (_: Exception) { "" }
            !Regex("\\\"ok\\\"\\s*:\\s*false").containsMatchIn(response)
        } catch (_: Exception) {
            false
        } finally {
            con?.disconnect()
        }
    }

    private fun loadDelivered(ctx: Context): MutableSet<String> =
        (ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(DELIVERED_KEY, emptySet()) ?: emptySet()).toMutableSet()

    private fun rememberDelivered(ctx: Context, id: String) {
        val delivered = loadDelivered(ctx)
        delivered.add(id)
        while (delivered.size > MAX_DELIVERED) delivered.remove(delivered.first())
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(DELIVERED_KEY, delivered).apply()
    }

    private fun load(ctx: Context): JSONArray = try {
        JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]")
    } catch (_: Exception) {
        JSONArray()
    }

    private fun save(ctx: Context, queue: JSONArray): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, queue.toString()).commit()
}
