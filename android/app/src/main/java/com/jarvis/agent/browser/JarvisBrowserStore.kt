package com.jarvis.agent.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class BrowserPlace(val title: String, val url: String, val atMillis: Long = 0L)

/** On-device history and bookmarks for the personal browser (no cloud sync). */
object JarvisBrowserStore {
    private const val PREFS = "jarvis_personal_browser"
    private const val KEY_HISTORY = "history"
    private const val KEY_BOOKMARKS = "bookmarks"
    private const val MAX_HISTORY = 100
    private const val MAX_BOOKMARKS = 100

    fun recordHistory(context: Context, title: String, url: String, privateMode: Boolean) {
        if (privateMode || !url.startsWith("https://")) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val list = read(prefs.getString(KEY_HISTORY, "[]").orEmpty())
            .filterNot { it.url == url }
            .toMutableList()
        list.add(0, BrowserPlace(title, url, System.currentTimeMillis()))
        prefs.edit().putString(KEY_HISTORY, write(list.take(MAX_HISTORY))).apply()
    }

    fun history(context: Context): List<BrowserPlace> =
        read(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HISTORY, "[]").orEmpty())

    fun clearHistory(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_HISTORY).apply()
    }

    fun bookmarks(context: Context): List<BrowserPlace> =
        read(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_BOOKMARKS, "[]").orEmpty())

    fun isBookmarked(context: Context, url: String): Boolean = bookmarks(context).any { it.url == url }

    /** Adds or removes a bookmark; returns true when the URL is now bookmarked. */
    fun toggleBookmark(context: Context, title: String, url: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val list = read(prefs.getString(KEY_BOOKMARKS, "[]").orEmpty()).toMutableList()
        val existing = list.firstOrNull { it.url == url }
        val nowBookmarked = if (existing != null) {
            list.remove(existing)
            false
        } else {
            list.add(0, BrowserPlace(title, url, System.currentTimeMillis()))
            true
        }
        prefs.edit().putString(KEY_BOOKMARKS, write(list.take(MAX_BOOKMARKS))).apply()
        return nowBookmarked
    }

    private fun read(raw: String): List<BrowserPlace> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = obj.optString("url", "")
            if (url.isBlank()) null else BrowserPlace(
                title = obj.optString("title", ""),
                url = url,
                atMillis = obj.optLong("at", 0L)
            )
        }
    }.getOrDefault(emptyList())

    private fun write(places: List<BrowserPlace>): String = JSONArray().apply {
        for (p in places) {
            put(JSONObject().put("title", p.title).put("url", p.url).put("at", p.atMillis))
        }
    }.toString()
}
