package com.jarvis.agent.browser

import android.content.Context
import com.jarvis.agent.agentic.OnDeviceVault
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Persistent browser sessions, checkpoints and research briefs — all on-device,
 * encrypted via Android Keystore where available, zero Brain tokens.
 * Login cookies persist in the WebView profile itself and are shared between
 * the hidden background tabs and the visible Jarvis Browser, so a session a
 * user finishes visibly is already available to the next background task.
 */
object BrowserSessionStore {
    data class Session(
        val id: String,
        val label: String,
        val goal: String,
        val startUrl: String,
        val lastUrl: String,
        val tabId: String,
        val status: String,
        val checkpoint: String,
        val lastBrief: String,
        val note: String,
        val createdAt: Long,
        val updatedAt: Long
    )

    private const val PREFS = "marcus_browser_sessions"
    private const val KEY = "sessions"
    private const val MAX = 24

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun sessions(c: Context): List<Session> {
        val raw = OnDeviceVault.getString(c, KEY) ?: prefs(c).getString(KEY, "") ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<Session>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                Session(
                    id = o.optString("id"),
                    label = o.optString("label"),
                    goal = o.optString("goal"),
                    startUrl = o.optString("startUrl"),
                    lastUrl = o.optString("lastUrl"),
                    tabId = o.optString("tabId"),
                    status = o.optString("status").ifBlank { "paused" },
                    checkpoint = o.optString("checkpoint"),
                    lastBrief = o.optString("lastBrief"),
                    note = o.optString("note"),
                    createdAt = o.optLong("createdAt"),
                    updatedAt = o.optLong("updatedAt")
                )
            )
        }
        return out
    }

    private fun save(c: Context, rows: List<Session>) {
        val arr = JSONArray()
        rows.take(MAX).forEach { s ->
            arr.put(
                JSONObject()
                    .put("id", s.id).put("label", s.label).put("goal", s.goal)
                    .put("startUrl", s.startUrl).put("lastUrl", s.lastUrl).put("tabId", s.tabId)
                    .put("status", s.status).put("checkpoint", s.checkpoint.take(3000))
                    .put("lastBrief", s.lastBrief.take(6000)).put("note", s.note.take(400))
                    .put("createdAt", s.createdAt).put("updatedAt", s.updatedAt)
            )
        }
        val text = arr.toString()
        if (!OnDeviceVault.putString(c, KEY, text)) prefs(c).edit().putString(KEY, text).apply()
        else prefs(c).edit().remove(KEY).apply()
    }

    fun upsert(c: Context, s: Session): Session {
        val all = sessions(c).filter { it.id != s.id }
        save(c, listOf(s) + all)
        return s
    }

    fun create(
        c: Context,
        label: String,
        goal: String,
        startUrl: String,
        tabId: String,
        now: Long = System.currentTimeMillis()
    ): Session {
        val id = "sess_" + UUID.randomUUID().toString().take(8)
        return upsert(
            c, Session(id, label.take(100), goal.take(400), startUrl, startUrl, tabId,
                "running", "", "", "", now, now)
        )
    }

    fun find(c: Context, idOrLabel: String): Session? {
        val q = idOrLabel.trim()
        if (q.isBlank()) return null
        val all = sessions(c)
        return all.firstOrNull { it.id.equals(q, true) }
            ?: all.firstOrNull { it.label.contains(q, true) || it.goal.contains(q, true) }
    }

    fun update(
        c: Context,
        id: String,
        status: String? = null,
        lastUrl: String? = null,
        checkpoint: String? = null,
        brief: String? = null,
        note: String? = null,
        now: Long = System.currentTimeMillis()
    ): Session? {
        val s = find(c, id) ?: return null
        return upsert(
            c, s.copy(
                status = status ?: s.status,
                lastUrl = lastUrl ?: s.lastUrl,
                checkpoint = checkpoint ?: s.checkpoint,
                lastBrief = brief ?: s.lastBrief,
                note = note ?: s.note,
                updatedAt = now
            )
        )
    }

    fun pendingHandoff(c: Context): Session? = sessions(c).firstOrNull { it.status == "waiting_user" }

    fun resumable(c: Context): List<Session> =
        sessions(c).filter { it.status in setOf("waiting_user", "paused", "running", "queued") }

    fun remove(c: Context, id: String): Boolean {
        val s = find(c, id) ?: return false
        save(c, sessions(c).filter { it.id != s.id })
        return true
    }

    private val timeFmt = SimpleDateFormat("d MMM h:mm a", Locale.ENGLISH)

    fun summary(c: Context): String {
        val rows = sessions(c)
        if (rows.isEmpty()) return "Koi saved browser session nahi hai."
        return "Browser sessions (${rows.size}):\n" + rows.take(8).joinToString("\n") { s ->
            val whenText = runCatching { timeFmt.format(Date(s.updatedAt)) }.getOrDefault("")
            "- ${s.id} [${s.status}] ${s.label.take(60)} | ${s.lastUrl.take(90)}${if (whenText.isBlank()) "" else " | $whenText"}" +
                if (s.note.isNotBlank()) "\n  note: ${s.note.take(140)}" else ""
        }
    }
}
