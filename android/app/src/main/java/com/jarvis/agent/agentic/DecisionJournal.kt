package com.jarvis.agent.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Saif keeps control over his own decisions. Marcus lays out options and
 * trade-offs, records Saif's own call, and reviews it later — never decides
 * or executes a big step on his behalf.
 */
object DecisionLogic {
    data class Decision(
        val id: String,
        val question: String,
        val options: List<String>,
        val chosen: String = "",
        val createdAt: Long = System.currentTimeMillis(),
        val reviewAt: Long = 0L
    )

    private val openRx = Regex("""^decide\s*[: -]\s*(.+?)(?:\s*(?:\||options?\s*[:=])\s*(.+))?$""", RegexOption.IGNORE_CASE)
    private val chooseRx = Regex("""^(?:choose|decision\s+lock|chuna)\s+([a-zA-Z0-9_-]+)\s+(.+)$""", RegexOption.IGNORE_CASE)

    fun openCommand(prompt: String) = openRx.matchEntire(prompt.trim())
    fun chooseCommand(prompt: String) = chooseRx.matchEntire(prompt.trim())
    fun looksLikeReview(prompt: String) = Regex("""^(?:decision\s+review|decisions|mere\s+faisle|faisla\s+review)$""", RegexOption.IGNORE_CASE).matches(prompt.trim())

    fun open(rows: List<Decision>, question: String, optionsRaw: String?, now: Long): Pair<List<Decision>, String> {
        val q = question.trim().take(180)
        val options = optionsRaw?.split(Regex("""\s*(?:/|;|,)\s*"""))?.map { it.trim() }
            ?.filter { it.isNotBlank() }?.take(5) ?: listOf("A: abhi karo", "B: aur research karo")
        val d = Decision("dec_" + UUID.randomUUID().toString().take(8), q, options, "", now, now + 14 * 86_400_000L)
        val lines = options.mapIndexed { i, o ->
            "• $o — kya milta hai / kya chhootta hai, aur ${if (i == 0) "sabse chhota test" else "alternative"} kya hai?"
        }
        return (listOf(d) + rows.take(39)) to
            "Sir, faisla aapka hai — main sirf options aur trade-offs rakh deta hoon:\n" +
            lines.joinToString("\n") + "\nDecision: \"${d.id}\" par apna call bolo \"choose ${d.id} <option>\"."
    }

    fun choose(rows: List<Decision>, id: String, choice: String): Pair<List<Decision>, String> {
        val found = rows.firstOrNull { it.id.equals(id, true) } ?: return rows to "Sir, '$id' jaisa faisla nahi mila."
        val match = found.options.firstOrNull { it.contains(choice.trim(), true) } ?: choice.trim().take(120)
        val next = rows.map { if (it.id == found.id) it.copy(chosen = match) else it }
        return next to "Sir, aapka faisla record kar liya: '${found.question.take(90)}' → '$match'. " +
            "Maine execute nahi kiya; 14 din baad review karke puchhunga kaise raha."
    }

    fun review(rows: List<Decision>, now: Long): String {
        val decided = rows.filter { it.chosen.isNotBlank() && it.reviewAt <= now }
        return if (decided.isEmpty()) {
            "Sir, abhi koi decision review due nahi hai. Aapke faisle yahan safe hain: ${rows.size} record."
        } else "Sir, ${decided.size} purane faisle review ke liye:\n" +
            decided.take(4).joinToString("\n") { "• '${it.question.take(80)}' → aapne chuna: '${it.chosen.take(80)}'. Kaise raha?" }
    }
}

object DecisionJournal {
    private const val PREFS = "marcus_decision_journal"
    private const val KEY = "decisions"
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun rows(c: Context): List<DecisionLogic.Decision> {
        val raw = OnDeviceVault.getString(c, KEY) ?: prefs(c).getString(KEY, "[]") ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val opts = mutableListOf<String>()
                runCatching {
                    val oa = o.optJSONArray("options") ?: JSONArray()
                    for (k in 0 until oa.length()) opts.add(oa.getString(k))
                }
                DecisionLogic.Decision(o.optString("id"), o.optString("question"), opts,
                    o.optString("chosen"), o.optLong("createdAt"), o.optLong("reviewAt"))
            }
        }.getOrDefault(emptyList())
    }

    private fun save(c: Context, rows: List<DecisionLogic.Decision>) {
        val a = JSONArray()
        rows.forEach {
            val oa = JSONArray(); it.options.forEach { o -> oa.put(o) }
            a.put(JSONObject().put("id", it.id).put("question", it.question).put("options", oa)
                .put("chosen", it.chosen).put("createdAt", it.createdAt).put("reviewAt", it.reviewAt))
        }
        val text = a.toString()
        if (OnDeviceVault.putString(c, KEY, text)) prefs(c).edit().remove(KEY).apply()
        else prefs(c).edit().putString(KEY, text).apply()
    }

    fun handle(c: Context, prompt: String): String? {
        val p = prompt.trim()
        val now = System.currentTimeMillis()
        val rows = rows(c)
        DecisionLogic.openCommand(p)?.let { m ->
            val (next, msg) = DecisionLogic.open(rows, m.groupValues[1], m.groupValues[2], now)
            save(c, next); return msg
        }
        DecisionLogic.chooseCommand(p)?.let { m ->
            val (next, msg) = DecisionLogic.choose(rows, m.groupValues[1], m.groupValues[2])
            save(c, next); return msg
        }
        if (DecisionLogic.looksLikeReview(p)) return DecisionLogic.review(rows, now)
        return null
    }
}
