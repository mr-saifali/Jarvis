package com.jarvis.agent.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * On-device queue for "puchh kar btata hu" follow-ups.
 * Stores only the contact name and a short question snippet (no cloud, no LLM).
 */
object PendingReplyStore {
    private const val PREFS = "marcus_pending_replies"
    private const val KEY = "pending"
    private const val MAX = 10
    private const val TTL_MS = 24 * 60 * 60_000L

    data class Pending(
        val id: String,
        val pkg: String,
        val sender: String,
        val app: String,
        val question: String,
        val createdAt: Long = System.currentTimeMillis()
    )

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun read(c: Context): List<Pending> = runCatching {
        val arr = JSONArray(prefs(c).getString(KEY, "[]"))
        val now = System.currentTimeMillis()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val at = o.optLong("createdAt")
            if (now - at > TTL_MS) return@mapNotNull null
            Pending(
                id = o.optString("id"), pkg = o.optString("pkg"),
                sender = o.optString("sender"), app = o.optString("app"),
                question = o.optString("question"), createdAt = at
            )
        }
    }.getOrDefault(emptyList())

    private fun write(c: Context, items: List<Pending>) {
        val arr = JSONArray()
        items.take(MAX).forEach {
            arr.put(JSONObject().put("id", it.id).put("pkg", it.pkg).put("sender", it.sender)
                .put("app", it.app).put("question", it.question).put("createdAt", it.createdAt))
        }
        prefs(c).edit().putString(KEY, arr.toString()).apply()
    }

    fun add(c: Context, item: Pending) {
        val kept = read(c).filterNot { it.id == item.id || (it.sender.equals(item.sender, true) && it.pkg == item.pkg) }
        write(c, listOf(item) + kept)
    }

    fun get(c: Context, id: String): Pending? = read(c).firstOrNull { it.id == id }
    fun remove(c: Context, id: String) = write(c, read(c).filterNot { it.id == id })
    fun count(c: Context): Int = read(c).size
}
