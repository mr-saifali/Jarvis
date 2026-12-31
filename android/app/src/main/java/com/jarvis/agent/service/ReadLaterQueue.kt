package com.jarvis.agent.service

import android.content.Context
import com.jarvis.agent.browser.BrowserDomController
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-later queue — "read later https://..." bolo, Marcus chupke se hidden
 * background tab me page ka text phone par hi save kar leta hai. Koi upload nahi.
 */
object ReadLaterQueue {
    private const val PREFS = "marcus_read_later"
    private const val KEY_ITEMS = "items"
    private const val KEY_LAST = "last_fetch"
    private const val MAX_ITEMS = 30
    private const val FETCH_INTERVAL_MS = 15 * 60_000L

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun read(c: Context): JSONArray =
        runCatching { JSONArray(prefs(c).getString(KEY_ITEMS, "[]")) }.getOrDefault(JSONArray())
    private fun write(c: Context, arr: JSONArray) {
        prefs(c).edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    fun add(c: Context, rawUrl: String): String {
        val url = rawUrl.trim().trim('"', '\'', '<', '>')
        if (!BackgroundWatchlist.isHttpsUrl(url)) return "Sir, sirf https:// link hi save kar sakta hoon."
        val items = read(c)
        for (i in 0 until items.length()) {
            if (items.optJSONObject(i)?.optString("url") == url) return "Sir, ye link pehle se read-later me hai."
        }
        if (items.length() >= MAX_ITEMS) return "Sir, read-later list full hai ($MAX_ITEMS). Pehle ek hata do."
        items.put(
            JSONObject()
                .put("url", url)
                .put("title", runCatching { java.net.URL(url).host }.getOrDefault(url))
                .put("text", "")
                .put("addedAt", System.currentTimeMillis())
        )
        write(c, items)
        AutopilotLog.record(c, "readlater", "Save kiya: $url", false)
        return "${MarcusReplyStyle.next("done")} $url padhne ke liye save kar liya. Background me text bhi utha lunga."
    }

    fun remove(c: Context, query: String): String {
        val q = query.trim()
        val items = read(c)
        for (i in items.length() - 1 downTo 0) {
            val item = items.optJSONObject(i) ?: continue
            if (item.optString("url").contains(q, ignoreCase = true) || item.optString("title").contains(q, ignoreCase = true)) {
                items.remove(i)
                write(c, items)
                return "Sir, ye link read-later se hata diya."
            }
        }
        return "Sir, ye link read-later me nahi mila."
    }

    fun list(c: Context): String {
        val items = read(c)
        if (items.length() == 0) return "Sir, read-later khaali hai. 'read later https://...' bolo."
        return "Sir, ${items.length()} links padhne ke liye saved hain:\n" +
            (0 until items.length()).joinToString("\n") { i ->
                val it = items.optJSONObject(i) ?: return@joinToString ""
                "• ${it.optString("title")} — ${it.optString("url")} (${if (it.optString("text").isBlank()) "text aa raha hai" else "padhne ko taiyaar"})"
            }
    }

    fun read(c: Context): String {
        val items = read(c)
        val ready = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
            .filter { it.optString("text").isNotBlank() }
        if (ready.isEmpty()) return "Sir, abhi koi saved article padhne ko taiyaar nahi hai. Thoda wait karo ya 'read later list' dekho."
        return ready.take(3).joinToString("\n\n") { item ->
            "**${item.optString("title")}** (${item.optString("url")})\n${item.optString("text").take(1200)}"
        }
    }

    /** Heartbeat se chalta hai: ek tick me max 2 links ka local text save. */
    suspend fun fetchPending(c: Context): List<String> {
        val now = System.currentTimeMillis()
        val p = prefs(c)
        if (now - p.getLong(KEY_LAST, 0L) < FETCH_INTERVAL_MS) return emptyList()
        p.edit().putLong(KEY_LAST, now).apply()
        val items = read(c)
        if (items.length() == 0) return emptyList()
        BrowserDomController.bind(c)
        val notices = mutableListOf<String>()
        var fetched = 0
        for (i in 0 until items.length()) {
            if (fetched >= 2) break
            val item = items.optJSONObject(i) ?: continue
            if (item.optString("text").isNotBlank()) continue
            val url = item.optString("url")
            if (!BackgroundWatchlist.isHttpsUrl(url)) continue
            val text = runCatching {
                BrowserDomController.navigate(c, url, show = false)
                delay(300)
                BrowserDomController.pageText(c, 6000)
            }.getOrNull()
            if (text.isNullOrBlank() || text.startsWith("Error", ignoreCase = true) || text.startsWith("Refused", ignoreCase = true)) continue
            item.put("text", text)
            fetched++
            val msg = "Sir, '${item.optString("title")}' padhne ko save ho gaya. 'read later padho' bolo."
            notices.add(msg)
            AutopilotLog.record(c, "readlater", "Text save: ${item.optString("title")}", false)
        }
        write(c, items)
        return notices
    }
}
