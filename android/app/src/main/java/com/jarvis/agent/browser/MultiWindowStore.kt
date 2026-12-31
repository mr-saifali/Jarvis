package com.jarvis.agent.browser

import android.content.Context
import com.jarvis.agent.agentic.OnDeviceVault
import org.json.JSONArray
import org.json.JSONObject

/** Persists the up-to-6 on-screen pane descriptors on-device (encrypted where available). */
object MultiWindowStore {
    private const val PREFS = "marcus_multi_screen"
    private const val KEY = "panes"
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(c: Context): List<MultiWindowLogic.Pane> {
        val raw = OnDeviceVault.getString(c, KEY) ?: prefs(c).getString(KEY, "") ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<MultiWindowLogic.Pane>()
        for (i in 0 until minOf(arr.length(), MultiWindowLogic.MAX_PANES)) {
            val o = arr.optJSONObject(i) ?: continue
            val kind = if (o.optString("kind").equals("APP", true)) MultiWindowLogic.Kind.APP else MultiWindowLogic.Kind.WEB
            out.add(MultiWindowLogic.Pane(
                id = o.optString("id").ifBlank { "w${i + 1}" },
                kind = kind,
                title = o.optString("title").ifBlank { "Screen ${i + 1}" },
                url = o.optString("url"),
                app = o.optString("app"),
                expanded = o.optBoolean("expanded")
            ))
        }
        return out
    }

    fun save(c: Context, panes: List<MultiWindowLogic.Pane>) {
        val arr = JSONArray()
        panes.take(MultiWindowLogic.MAX_PANES).forEach {
            arr.put(JSONObject()
                .put("id", it.id).put("kind", it.kind.name).put("title", it.title.take(100))
                .put("url", it.url.take(600)).put("app", it.app.take(100)).put("expanded", it.expanded))
        }
        val text = arr.toString()
        if (!OnDeviceVault.putString(c, KEY, text)) prefs(c).edit().putString(KEY, text).apply()
        else prefs(c).edit().remove(KEY).apply()
    }
}
