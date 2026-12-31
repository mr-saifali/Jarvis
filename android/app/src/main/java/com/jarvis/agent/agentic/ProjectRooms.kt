package com.jarvis.agent.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Project rooms for Saif's own builds — seeded with Diemenu and Marcus.
 * Tracks last shipped item, next smallest step, URL, and a craft check.
 * Deterministic, encrypted on-device, zero Brain tokens.
 */
object ProjectLogic {
    data class Room(
        val name: String,
        val link: String = "",
        val nextStep: String = "",
        val lastShipped: String = "",
        val shippedAt: Long = 0L,
        val works: Boolean = false,
        val feel: Boolean = false,
        val impact: Boolean = false
    )

    val DEFAULT_ROOMS = listOf(
        Room("Diemenu", nextStep = "Ek real restaurant ka ek operational problem verify karo",
            works = false, feel = false, impact = false),
        Room("Marcus", nextStep = "Aaj ka ek chhota real feature ship karo aur receipt verify karo",
            works = false, feel = false, impact = false)
    )

    fun summary(rooms: List<Room>): String {
        val day = SimpleDateFormat("d MMM", Locale.ENGLISH)
        return "Sir, aapke project rooms:\n" + rooms.joinToString("\n") { r ->
            "• ${r.name}: last shipped = ${r.lastShipped.ifBlank { "abhi tak record nahi" }}" +
                (if (r.shippedAt > 0) " (${day.format(Date(r.shippedAt))})" else "") +
                " | agla step = ${r.nextStep.ifBlank { "likho" }}" +
                (if (r.link.isNotBlank()) " | ${r.link}" else "")
        }
    }

    fun update(rooms: List<Room>, name: String, action: String, value: String, now: Long): Pair<List<Room>, String> {
        val key = name.trim().take(40)
        val existing = rooms.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: Room(key)
        val updated = when (action) {
            "next" -> existing.copy(nextStep = value.trim().take(180))
            "link" -> existing.copy(link = value.trim().take(200))
            "ship" -> {
                val findings = CraftReview.review(value)
                existing.copy(
                    lastShipped = value.trim().take(180), shippedAt = now,
                    works = findings.none { it.lens == "works / evidence" },
                    feel = findings.none { it.lens == "looks & feels" },
                    impact = findings.none { it.lens == "user impact" }
                )
            }
            else -> existing
        }
        val next = (rooms.filterNot { it.name.equals(key, ignoreCase = true) } + updated).take(12)
        val msg = when (action) {
            "next" -> "Sir, '${updated.name}' ka agla chhota step: '${updated.nextStep}'."
            "link" -> "Sir, '${updated.name}' ka link save hua."
            "ship" -> "Sir, '${updated.name}' me ship record: '${updated.lastShipped}'. " +
                CraftReview.review(value).take(2).joinToString(" ") { "${it.lens}: ${it.note}" }
            else -> "Sir, project update nahi ho paya."
        }
        return next to msg
    }
}

object ProjectRooms {
    private const val PREFS = "marcus_project_rooms"
    private const val KEY = "rooms"
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun rooms(c: Context): List<ProjectLogic.Room> {
        val raw = OnDeviceVault.getString(c, KEY) ?: prefs(c).getString(KEY, "") ?: return ProjectLogic.DEFAULT_ROOMS
        val a = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        if (a.length() == 0) return ProjectLogic.DEFAULT_ROOMS
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            ProjectLogic.Room(o.optString("name"), o.optString("link"), o.optString("nextStep"),
                o.optString("lastShipped"), o.optLong("shippedAt"),
                o.optBoolean("works"), o.optBoolean("feel"), o.optBoolean("impact"))
        }
    }

    private fun save(c: Context, rooms: List<ProjectLogic.Room>) {
        val a = JSONArray()
        rooms.forEach {
            a.put(JSONObject().put("name", it.name).put("link", it.link).put("nextStep", it.nextStep)
                .put("lastShipped", it.lastShipped).put("shippedAt", it.shippedAt)
                .put("works", it.works).put("feel", it.feel).put("impact", it.impact))
        }
        val text = a.toString()
        if (OnDeviceVault.putString(c, KEY, text)) prefs(c).edit().remove(KEY).apply()
        else prefs(c).edit().putString(KEY, text).apply()
    }

    private val actionRx = Regex(
        """^project\s+([A-Za-z][A-Za-z0-9 .'-]{1,38}?)\s+(ship|next|link)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )

    fun handle(c: Context, prompt: String): String? {
        val p = prompt.trim()
        if (Regex("""^(?:projects|project\s+rooms|mere\s+projects)$""", RegexOption.IGNORE_CASE).matches(p)) {
            return ProjectLogic.summary(rooms(c))
        }
        actionRx.matchEntire(p)?.let { m ->
            val (next, msg) = ProjectLogic.update(
                rooms(c), m.groupValues[1], m.groupValues[2].lowercase(), m.groupValues[3], System.currentTimeMillis()
            )
            save(c, next)
            return msg
        }
        Regex("""^craft\s+(?:review\s+)?(.+)$""", RegexOption.IGNORE_CASE).matchEntire(p)?.let { m ->
            return CraftReview.format(m.groupValues[1])
        }
        return null
    }
}
