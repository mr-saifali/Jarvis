package com.jarvis.agent.service

import android.content.Context
import com.jarvis.agent.browser.BrowserDomController
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlinx.coroutines.delay

/**
 * Background URL watchlist — Marcus chupke se HTTPS pages dekhta hai aur sirf
 * tab batata hai jab page ka text badle. Sab kuch phone par rehta hai: sirf
 * local SHA-256 hash compare, koi third-party upload nahi, screen disturb nahi.
 */
object BackgroundWatchlist {
    private const val PREFS = "marcus_background_watchlist"
    private const val KEY_ITEMS = "urls"
    private const val KEY_LAST_CHECK = "last_check"
    private const val MAX_ITEMS = 20
    private const val CHECK_INTERVAL_MS = 10 * 60_000L

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun read(c: Context): JSONArray = runCatching { JSONArray(prefs(c).getString(KEY_ITEMS, "[]")) }
        .getOrDefault(JSONArray())
    private fun write(c: Context, items: JSONArray) {
        prefs(c).edit().putString(KEY_ITEMS, items.toString()).apply()
    }

    fun isHttpsUrl(raw: String): Boolean = runCatching {
        val url = java.net.URL(raw.trim())
        url.protocol.equals("https", ignoreCase = true) && url.host.isNotBlank()
    }.getOrDefault(false)

    fun add(c: Context, rawUrl: String): String {
        val url = rawUrl.trim().trim('"', '\'', '<', '>')
        if (!isHttpsUrl(url)) return "Sir, sirf https:// wala link watchlist me aa sakta hai."
        val items = read(c)
        for (i in 0 until items.length()) {
            if (items.optJSONObject(i)?.optString("url") == url) {
                return "Sir, ye link pehle se watchlist me hai."
            }
        }
        if (items.length() >= MAX_ITEMS) return "Sir, watchlist full hai ($MAX_ITEMS links). Pehle ek hata do."
        items.put(JSONObject().put("url", url).put("hash", "").put("label", java.net.URL(url).host))
        write(c, items)
        return "${MarcusReplyStyle.next("done")} $url par nazar rakhunga. Kuch badla to khud bata dunga."
    }

    fun remove(c: Context, rawUrl: String): String {
        val url = rawUrl.trim()
        val items = read(c)
        for (i in items.length() - 1 downTo 0) {
            if (items.optJSONObject(i)?.optString("url").orEmpty().contains(url, ignoreCase = true)) {
                items.remove(i)
                write(c, items)
                return "Sir, ye link watchlist se hata diya."
            }
        }
        return "Sir, ye link watchlist me nahi mila."
    }

    fun list(c: Context): String {
        val items = read(c)
        if (items.length() == 0) return "Sir, abhi koi link watchlist me nahi. 'watch https://...' bolo."
        return "Sir, main in ${items.length()} links par nazar rakh raha hoon:\n" +
            (0 until items.length()).joinToString("\n") { "• ${items.optJSONObject(it)?.optString("label")} — ${items.optJSONObject(it)?.optString("url")}" }
    }

    /** Called from BackgroundHeartbeat; throttled to once per 10 minutes. */
    suspend fun check(c: Context): List<String> {
        val now = System.currentTimeMillis()
        val p = prefs(c)
        if (now - p.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL_MS) return emptyList()
        p.edit().putLong(KEY_LAST_CHECK, now).apply()
        val items = read(c)
        if (items.length() == 0) return emptyList()
        BrowserDomController.bind(c)
        val changes = mutableListOf<String>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val url = item.optString("url")
            if (!isHttpsUrl(url)) continue
            val text = runCatching {
                BrowserDomController.navigate(c, url, show = false)
                delay(300)
                BrowserDomController.pageText(c, 4000)
            }.getOrNull() ?: continue
            if (text.isBlank() || text.startsWith("Error", ignoreCase = true)) continue
            val hash = sha256(text)
            val old = item.optString("hash")
            item.put("hash", hash)
            if (old.isNotBlank() && old != hash) {
                changes.add("Sir, ${item.optString("label")} par kuch badla hai — abhi dekh lena: $url")
            }
        }
        write(c, items)
        return changes
    }

    internal fun sha256(text: String): String = runCatching {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        bytes.joinToString("") { "%02x".format(it) }
    }.getOrDefault(text.length.toString())
}
