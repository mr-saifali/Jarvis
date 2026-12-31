package com.jarvis.agent.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saif's advanced-learning loop: local spaced repetition across disciplines
 * and weekly cross-domain connections. Pure [LearningLogic], encrypted
 * on-device storage, zero Brain tokens unless Saif explicitly asks to reason.
 */
object LearningLogic {
    data class Card(
        val topic: String,
        val discipline: String,
        val ease: Double = 2.5,
        val intervalDays: Int = 1,
        val dueAt: Long = System.currentTimeMillis(),
        val reviews: Int = 0,
        val lastAt: Long = 0L
    )

    private val learnRx = Regex("""^(?:learn|seekho|study)\s*[: -]\s*(.+?)(?:\s*(?:\||,|discipline\s*[:=])\s*([a-zA-Z ]{2,20}))?$""", RegexOption.IGNORE_CASE)
    private val reviewRx = Regex("""^(?:reviewed|revision\s+done|yaad\s+ho\s+gaya)\s+(.+?)(?:\s+(\d))?$""", RegexOption.IGNORE_CASE)
    private val DAY = 86_400_000L

    fun learnCommand(prompt: String) = learnRx.matchEntire(prompt.trim())
    fun reviewCommand(prompt: String) = reviewRx.matchEntire(prompt.trim())
    fun looksLikeRevise(prompt: String) = Regex("""^(?:revise|aaj\s+kya\s+padhna\s+hai|learning\s+queue|revision)$""", RegexOption.IGNORE_CASE).matches(prompt.trim())
    fun looksLikeLinks(prompt: String) = Regex("""^(?:connections|cross\s+discipline|disciplines\s+jodo|connect\s+ideas)$""", RegexOption.IGNORE_CASE).matches(prompt.trim())

    fun add(cards: List<Card>, topic: String, discipline: String, now: Long): Pair<List<Card>, String> {
        val clean = topic.trim().take(120)
        val disc = discipline.trim().lowercase().ifBlank { ExecutionLogic.disciplineOf(clean) }
        val existing = cards.firstOrNull { it.topic.equals(clean, true) }
        val next = if (existing != null) cards.map { if (it == existing) existing.copy(discipline = disc) else it }
        else cards + Card(clean, disc, dueAt = now, lastAt = now)
        return next.take(80) to "Sir, '$clean' ($disc) learning queue me add hua. Aaj hi pehla review kar lenge."
    }

    fun review(cards: List<Card>, topic: String, quality: Int, now: Long): Pair<List<Card>, String> {
        val q = quality.coerceIn(1, 5)
        val found = cards.firstOrNull { it.topic.contains(topic.trim(), ignoreCase = true) }
            ?: return cards to "Sir, '$topic' jaisa card queue me nahi mila."
        val ease = (found.ease + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))).coerceIn(1.3, 3.0)
        val interval = if (q < 3) 1 else when (found.reviews) {
            0 -> 1; 1 -> 3; 2 -> 7; else -> (found.intervalDays * ease).toInt().coerceIn(7, 60)
        }
        val updated = found.copy(ease = ease, intervalDays = interval, dueAt = now + interval * DAY,
            reviews = found.reviews + 1, lastAt = now)
        return cards.map { if (it.topic == found.topic) updated else it } to
            "Sir, '${found.topic}' review ho gaya (quality $q/5). Agla review ${interval} din baad — spaced, 0 tokens."
    }

    fun due(cards: List<Card>, now: Long): String {
        val pending = cards.filter { it.dueAt <= now }.sortedBy { it.dueAt }
        return if (pending.isEmpty()) {
            "Sir, aaj koi revision due nahi hai. Naya topic seekhna ho to bolo \"learn: <topic>\"."
        } else "Sir, aaj ${pending.size} revision due hain: " +
            pending.take(6).joinToString(" | ") { "${it.topic} (${it.discipline})" } +
            ". Review ke baad bolo \"reviewed <topic> 4\"."
    }

    /** Deterministic cross-discipline prompts from Saif's own local interests. */
    fun crossLinks(cards: List<Card>, parked: List<ExecutionLogic.Parked>): List<String> {
        val byDisc = (cards.map { it.discipline to it.topic } +
            parked.map { it.discipline to it.text.take(60) })
            .filter { it.first != "general" }
            .groupBy { it.first }
        val keys = byDisc.keys.sorted()
        val out = mutableListOf<String>()
        for (i in keys.indices) {
            for (j in i + 1 until keys.size) {
                if (out.size >= 2) return out
                val a = byDisc[keys[i]]?.firstOrNull() ?: continue
                val b = byDisc[keys[j]]?.firstOrNull() ?: continue
                out.add("${keys[i]} ↔ ${keys[j]}: '$a' aur '$b' me kaunsa common pattern hai? (andaza — tum khud verify karo)")
            }
        }
        return out
    }
}

/**
 * Tier 1: win → 0-token deterministic routine.
 * Only safe/open/read/remember steps are stored; sends, payments, bookings and
 * form submissions are never replayed. Matching a prior win uses 0 Brain tokens.
 */
object WinRoutineLogic {
    data class WinRoutine(
        val goal: String,
        val keywords: List<String>,
        val steps: List<String>,
        val uses: Int = 0,
        val createdAt: Long = System.currentTimeMillis()
    )

    val safeSteps = setOf(
        "open_app", "open_url", "browser_navigate", "browser_read_dom", "browser_page_text",
        "browser_find", "browser_extract", "browser_tabs", "browser_research", "browser_windows",
        "web_search", "remember", "brightness", "volume", "flashlight", "dnd", "weather", "news",
        "math", "translate", "define", "wikipedia", "rss", "deck_list"
    )
    private val stopWords = setOf(
        "the", "a", "an", "and", "or", "to", "for", "of", "in", "on", "at", "by",
        "se", "ka", "ki", "ke", "ko", "me", "par", "aur", "ya", "karo", "karna",
        "mujhe", "mere", "mera", "batao", "dikhao", "kholo", "khol", "do", "hai", "how", "what", "please"
    )

    fun keywords(text: String): List<String> =
        text.lowercase().replace(Regex("[^a-z0-9 ]"), " ").split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in stopWords }.distinct().take(20)

    fun match(routines: List<WinRoutine>, prompt: String): WinRoutine? {
        val keys = keywords(prompt)
        if (keys.size < 2) return null
        return routines.map { r -> r to keys.count { it in r.keywords } }
            .filter { (_, n) -> n >= 2 }.maxByOrNull { it.second }?.first
    }

    fun promote(routines: List<WinRoutine>, goal: String, steps: List<String>, now: Long): List<WinRoutine> {
        val clean = goal.trim().take(140)
        val safe = steps.map { it.trim() }.filter { it in safeSteps }.distinct().take(6)
        val keys = keywords(clean)
        if (clean.length < 8 || keys.size < 2 || safe.isEmpty()) return routines
        val next = WinRoutine(clean, keys, safe, createdAt = now)
        return (listOf(next) + routines.filter { !it.goal.equals(clean, true) }).take(40)
    }
}

object LearningEngine {
    private const val PREFS = "marcus_learning_queue"
    private const val KEY = "cards"
    private const val WIN_KEY = "win_routines"
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun winRoutines(c: Context): List<WinRoutineLogic.WinRoutine> {
        val raw = OnDeviceVault.getString(c, WIN_KEY) ?: prefs(c).getString(WIN_KEY, "[]") ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val keys = (0 until (o.optJSONArray("keywords")?.length() ?: 0)).mapNotNull {
                    o.optJSONArray("keywords")?.optString(it)
                }
                val steps = (0 until (o.optJSONArray("steps")?.length() ?: 0)).mapNotNull {
                    o.optJSONArray("steps")?.optString(it)
                }
                WinRoutineLogic.WinRoutine(o.optString("goal"), keys, steps, o.optInt("uses"), o.optLong("createdAt"))
            }
        }.getOrDefault(emptyList())
    }

    private fun saveWinRoutines(c: Context, list: List<WinRoutineLogic.WinRoutine>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("goal", it.goal)
                .put("keywords", JSONArray(it.keywords))
                .put("steps", JSONArray(it.steps))
                .put("uses", it.uses).put("createdAt", it.createdAt))
        }
        val text = a.toString()
        if (OnDeviceVault.putString(c, WIN_KEY, text)) prefs(c).edit().remove(WIN_KEY).apply()
        else prefs(c).edit().putString(WIN_KEY, text).apply()
    }

    /** Called after a verified win; persists a 0-token deterministic replay if safe steps exist. */
    fun recordVerifiedWin(c: Context, goal: String, steps: List<String>, now: Long = System.currentTimeMillis()): Boolean {
        val before = winRoutines(c)
        val after = WinRoutineLogic.promote(before, goal, steps, now)
        if (after.size == before.size && after.firstOrNull()?.goal == before.firstOrNull()?.goal) return false
        saveWinRoutines(c, after)
        return true
    }

    fun cards(c: Context): List<LearningLogic.Card> {
        val raw = OnDeviceVault.getString(c, KEY) ?: prefs(c).getString(KEY, "[]") ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                LearningLogic.Card(o.optString("topic"), o.optString("discipline", "general"),
                    o.optDouble("ease", 2.5), o.optInt("intervalDays", 1), o.optLong("dueAt"),
                    o.optInt("reviews"), o.optLong("lastAt"))
            }
        }.getOrDefault(emptyList())
    }

    private fun save(c: Context, cards: List<LearningLogic.Card>) {
        val a = JSONArray()
        cards.forEach {
            a.put(JSONObject().put("topic", it.topic).put("discipline", it.discipline)
                .put("ease", it.ease).put("intervalDays", it.intervalDays).put("dueAt", it.dueAt)
                .put("reviews", it.reviews).put("lastAt", it.lastAt))
        }
        val text = a.toString()
        if (OnDeviceVault.putString(c, KEY, text)) prefs(c).edit().remove(KEY).apply()
        else prefs(c).edit().putString(KEY, text).apply()
    }

    fun handle(c: Context, prompt: String): String? {
        val p = prompt.trim()
        val now = System.currentTimeMillis()
        WinRoutineLogic.match(winRoutines(c), p)?.let { r ->
            saveWinRoutines(c, winRoutines(c).map { if (it.goal == r.goal) it.copy(uses = it.uses + 1) else it })
            return "Sir, ye pehle solved ho chuka hai — '${r.goal.take(70)}'. 0 Brain tokens me deterministic routine replay: ${r.steps.joinToString(" → ")}. (Sirf safe read/open/remember steps.)"
        }
        val cards = cards(c)
        LearningLogic.learnCommand(p)?.let { m ->
            val (next, msg) = LearningLogic.add(cards, m.groupValues[1], m.groupValues[2], now)
            save(c, next); return msg
        }
        LearningLogic.reviewCommand(p)?.let { m ->
            val q = m.groupValues[2].toIntOrNull() ?: 4
            val (next, msg) = LearningLogic.review(cards, m.groupValues[1], q, now)
            save(c, next); return msg
        }
        if (LearningLogic.looksLikeRevise(p)) return LearningLogic.due(cards, now)
        if (LearningLogic.looksLikeLinks(p)) {
            val links = LearningLogic.crossLinks(cards, ExecutionEngine.state(c).parked)
            return if (links.isEmpty()) {
                "Sir, abhi do alag disciplines se topics nahi hain. \"learn: <topic>\" ya \"park: <idea>\" bolo, phir connections nikalunga."
            } else "Sir, aaj ke cross-discipline connections (andaza, verify tum karenge):\n" + links.joinToString("\n") { "• $it" }
        }
        return null
    }
}
