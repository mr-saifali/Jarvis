package com.jarvis.agent.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Saif's execution guard: park new ideas, hold ONE commitment, keep self-promises,
 * and count what actually shipped (never plans as achievements).
 *
 * Pure [ExecutionLogic] is JVM-testable; [ExecutionEngine] only persists JSON
 * on-device via [OnDeviceVault] (zero Brain tokens, zero network).
 */
object ExecutionLogic {
    data class Commitment(val text: String, val step: String, val startedAt: Long)
    data class Parked(val id: String, val text: String, val discipline: String, val createdAt: Long)
    data class Promise(val id: String, val text: String, val dueAt: Long?, val kept: Boolean, val createdAt: Long)
    data class Ship(val id: String, val text: String, val works: Boolean, val feel: Boolean, val impact: Boolean, val at: Long)
    data class State(
        val commitment: Commitment? = null,
        val parked: List<Parked> = emptyList(),
        val promises: List<Promise> = emptyList(),
        val shipped: List<Ship> = emptyList()
    )

    val parkRx = Regex("""^(?:park|idea(?:|:)?|naya\s+idea|idea\s+park\s+karo)\s+(.+)$""", RegexOption.IGNORE_CASE)
    val commitRx = Regex("""^(?:one\s+thing|abhi\s+ek\s+kaam|abhi\s+kya|commit(?:ment)?)\s*(?:[:-]\s*(.+))?$""", RegexOption.IGNORE_CASE)
    val setCommitRx = Regex("""^(?:abhi\s+ye\s+karo|focus\s+kaam|set\s+commitment)\s*[: -]\s*(.+)$""", RegexOption.IGNORE_CASE)
    val promiseRx = Regex("""^(?:promise|vaada|self\s+promise)\s*[: -]\s*(.+?)(?:\s+(?:by|tak)\s+(.+))?$""", RegexOption.IGNORE_CASE)
    val shipRx = Regex("""^(?:ship|shipped|ship\s+karo)\s*[: -]\s*(.+)$""", RegexOption.IGNORE_CASE)
    val eveningRx = Regex("""^(?:promises|mere\s+vaade|shaam\s+ka\s+check|vaade\s+kaise\s+rahe)$""", RegexOption.IGNORE_CASE)
    val reportRx = Regex("""^(?:shipped\s+vs\s+planned|kya\s+ship\s+hua|weekly\s+review|work\s+report)$""", RegexOption.IGNORE_CASE)
    private val disciplineWords = listOf(
        "science" to "science", "math" to "maths", "psychology" to "psychology",
        "philosophy" to "philosophy", "ai" to "ai", "design" to "design",
        "business" to "business", "restaurant" to "business", "diemenu" to "business",
        "code" to "tech", "marcus" to "tech", "physics" to "science", "economics" to "business"
    )

    fun disciplineOf(text: String): String {
        val l = text.lowercase()
        return disciplineWords.firstOrNull { l.contains(it.first) }?.second ?: "general"
    }

    fun looksLikePark(prompt: String) = parkRx.matches(prompt.trim())
    fun looksLikePromise(prompt: String) = promiseRx.matches(prompt.trim())
    fun looksLikeShip(prompt: String) = shipRx.matches(prompt.trim())
    fun looksLikeEvening(prompt: String) = eveningRx.matches(prompt.trim())
    fun looksLikeReport(prompt: String) = reportRx.matches(prompt.trim())
    fun looksLikeCommitment(prompt: String) = commitRx.matches(prompt.trim()) || setCommitRx.matches(prompt.trim())

    fun firstStep(text: String): String {
        val clean = text.trim().trimEnd('.', '!')
        return when {
            clean.length <= 60 -> " iska pehla 15-min step likho aur shuru karo"
            else -> " isko ek 15-min ke real step me todo aur shuru karo"
        }
    }

    fun park(state: State, text: String, now: Long, focusActive: Boolean = false): Pair<State, String> {
        val clean = text.trim().take(240)
        val item = Parked("idea_" + UUID.randomUUID().toString().take(8), clean, disciplineOf(clean), now)
        val next = state.copy(parked = (listOf(item) + state.parked).take(60))
        val back = if (state.commitment != null) {
            "Abhi '${state.commitment.text.take(70)}' pe kaam chal raha hai${state.commitment.step}."
        } else "Abhi koi active commitment nahi hai — ek chuno aur uska pehla step shuru karo."
        val msg = (if (focusActive) "Focus mode me naya idea aaya, park kar diya: " else "Park kar diya: ") +
            "'$clean' (${disciplineOf(clean)}). $back"
        return next to msg
    }

    fun commit(state: State, text: String?, now: Long): Pair<State, String> {
        if (text.isNullOrBlank()) {
            return state to if (state.commitment != null) {
                "Sir, abhi sirf EK kaam chal raha hai: '${state.commitment.text.take(90)}'${state.commitment.step}. Baaki ${state.parked.size} ideas parked hain."
            } else "Sir, abhi koi active commitment nahi. Bolo \"abhi ye karo: <ek kaam>\" ya \"one thing\"."
        }
        val clean = text.trim().take(160)
        val c = Commitment(clean, firstStep(clean), now)
        return state.copy(commitment = c) to "Sir, abhi sirf EK commitment: '$clean'${c.step}. Baaki sab parked rehne do."
    }

    fun promise(state: State, text: String, dueAt: Long?, now: Long): Pair<State, String> {
        val clean = text.trim().take(180)
        val p = Promise("pr_" + UUID.randomUUID().toString().take(8), clean, dueAt, false, now)
        return state.copy(promises = listOf(p) + state.promises.take(59)) to
            "Sir, apne naam ka vaada yaad rakh liya: '$clean'${dueAt?.let { " (${SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH).format(Date(it))} tak)" }.orEmpty()}. Shaam ko imaandaari se check karunga."
    }

    fun keepPromise(state: State, id: String): Pair<State, String> {
        val found = state.promises.firstOrNull { it.id.equals(id, true) || it.text.contains(id, true) } ?: return state to "Sir, '$id' jaisa koi vaada nahi mila."
        val next = state.copy(promises = state.promises.map { if (it.id == found.id) it.copy(kept = true) else it })
        return next to "Sir, vaada nibhaya: '${found.text.take(100)}'."
    }

    fun ship(state: State, text: String, now: Long, craft: Triple<Boolean, Boolean, Boolean> = Triple(true, true, true)): Pair<State, String> {
        val clean = text.trim().take(180)
        val s = Ship("sh_" + UUID.randomUUID().toString().take(8), clean, craft.first, craft.second, craft.third, now)
        val stillActive = state.commitment?.let { !clean.contains(it.text.take(25), true) && !it.text.contains(clean.take(25), true) } ?: false
        val next = state.copy(
            shipped = listOf(s) + state.shipped.take(99),
            commitment = if (stillActive) state.commitment else null
        )
        return next to "Sir, ship hua: '$clean'. ${if (!stillActive) "Active commitment clear." else "Abhi wala commitment chal raha hai."} Plan nahi, kaam gina."
    }

    fun evening(state: State, now: Long): String {
        val pending = state.promises.filter { !it.kept }
        val kept = state.promises.count { it.kept }
        val shippedToday = state.shipped.count { SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(Date(it.at)) ==
            SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(Date(now)) }
        return when {
            state.promises.isEmpty() && state.shipped.isEmpty() ->
                "Sir, aaj koi vaada ya shipped kaam record nahi hai. Ek chhota real step batao, usse ginein."
            pending.isEmpty() ->
                "Sir, ${kept} mein se ${kept} vaade nibhaye, aaj $shippedToday kaam ship hua. Seedhi baat: record saaf hai."
            else -> "Sir, ${state.promises.size} vaade mein se $kept nibhaye, ${pending.size} baaki hain: " +
                pending.take(3).joinToString(" | ") { "'${it.text.take(70)}'" } +
                ". Aaj $shippedToday kaam ship hua. Motivation nahi, agla step chuno."
        }
    }

    fun report(state: State): String {
        val shipped = state.shipped.size
        val parked = state.parked.size
        val pending = state.promises.count { !it.kept }
        return "Sir, work report (plan nahi, shipping): $shipped kaam ship hue, $parked ideas parked, " +
            "$pending vaade baaki, active commitment: ${state.commitment?.text?.take(70) ?: "koi nahi"}. " +
            "I intent: let your work speak louder than your ambitions."
    }
}

object ExecutionEngine {
    private const val PREFS = "marcus_execution_guard"
    private const val KEY = "state"
    private const val DAY_MS = 86_400_000L

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun state(c: Context): ExecutionLogic.State {
        val raw = OnDeviceVault.getString(c, KEY) ?: prefs(c).getString(KEY, "") ?: return ExecutionLogic.State()
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return ExecutionLogic.State()
        val commitment = o.optJSONObject("commitment")?.let {
            ExecutionLogic.Commitment(it.optString("text"), it.optString("step"), it.optLong("startedAt"))
        }
        val parked = mutableListOf<ExecutionLogic.Parked>()
        runCatching {
            val a = o.optJSONArray("parked") ?: JSONArray()
            for (i in 0 until a.length()) {
                val x = a.optJSONObject(i) ?: continue
                parked.add(ExecutionLogic.Parked(x.optString("id"), x.optString("text"), x.optString("discipline"), x.optLong("createdAt")))
            }
        }
        val promises = mutableListOf<ExecutionLogic.Promise>()
        runCatching {
            val a = o.optJSONArray("promises") ?: JSONArray()
            for (i in 0 until a.length()) {
                val x = a.optJSONObject(i) ?: continue
                val due = x.optLong("dueAt", -1L)
                promises.add(ExecutionLogic.Promise(x.optString("id"), x.optString("text"),
                    if (due > 0) due else null, x.optBoolean("kept"), x.optLong("createdAt")))
            }
        }
        val shipped = mutableListOf<ExecutionLogic.Ship>()
        runCatching {
            val a = o.optJSONArray("shipped") ?: JSONArray()
            for (i in 0 until a.length()) {
                val x = a.optJSONObject(i) ?: continue
                shipped.add(ExecutionLogic.Ship(x.optString("id"), x.optString("text"),
                    x.optBoolean("works"), x.optBoolean("feel"), x.optBoolean("impact"), x.optLong("at")))
            }
        }
        return ExecutionLogic.State(commitment, parked, promises, shipped)
    }

    private fun save(c: Context, s: ExecutionLogic.State) {
        val o = JSONObject()
        s.commitment?.let {
            o.put("commitment", JSONObject().put("text", it.text).put("step", it.step).put("startedAt", it.startedAt))
        }
        val p = JSONArray(); s.parked.forEach {
            p.put(JSONObject().put("id", it.id).put("text", it.text).put("discipline", it.discipline).put("createdAt", it.createdAt))
        }
        val pr = JSONArray(); s.promises.forEach {
            pr.put(JSONObject().put("id", it.id).put("text", it.text).put("dueAt", it.dueAt ?: JSONObject.NULL)
                .put("kept", it.kept).put("createdAt", it.createdAt))
        }
        val sh = JSONArray(); s.shipped.forEach {
            sh.put(JSONObject().put("id", it.id).put("text", it.text).put("works", it.works)
                .put("feel", it.feel).put("impact", it.impact).put("at", it.at))
        }
        val text = o.put("parked", p).put("promises", pr).put("shipped", sh).toString()
        if (!OnDeviceVault.putString(c, KEY, text)) prefs(c).edit().putString(KEY, text).apply()
        else prefs(c).edit().remove(KEY).apply()
    }

    fun handle(c: Context, prompt: String): String? {
        val p = prompt.trim()
        val now = System.currentTimeMillis()
        val s = state(c)
        ExecutionLogic.parkRx.matchEntire(p)?.let { m ->
            val (next, msg) = ExecutionLogic.park(s, m.groupValues[1], now, FocusMode.isActive(c))
            save(c, next); return msg
        }
        ExecutionLogic.setCommitRx.matchEntire(p)?.let { m ->
            val (next, msg) = ExecutionLogic.commit(s, m.groupValues[1], now)
            save(c, next); return msg
        }
        if (ExecutionLogic.commitRx.matches(p)) {
            val (next, msg) = ExecutionLogic.commit(s, ExecutionLogic.commitRx.matchEntire(p)?.groupValues?.get(1), now)
            save(c, next); return msg
        }
        ExecutionLogic.promiseRx.matchEntire(p)?.let { m ->
            val rawDue = m.groupValues[2].trim()
            val due = when {
                rawDue.contains("kal") || rawDue.contains("tomorrow") -> now + DAY_MS
                rawDue.contains("aaj") || rawDue.contains("today") -> now + 8 * 3_600_000L
                else -> null
            }
            val (next, msg) = ExecutionLogic.promise(s, m.groupValues[1], due, now)
            save(c, next); return msg
        }
        Regex("""^(?:promise\s+kept|vaada\s+nibhaya)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(p)?.let { m ->
            val (next, msg) = ExecutionLogic.keepPromise(s, m.groupValues[1])
            save(c, next); return msg
        }
        ExecutionLogic.shipRx.matchEntire(p)?.let { m ->
            val (next, msg) = ExecutionLogic.ship(s, m.groupValues[1], now)
            save(c, next)
            LearningEngine.recordVerifiedWin(c, m.groupValues[1], listOf("remember"), now)
            return msg
        }
        Regex("""^(?:win\s+routine|save\s+win)\s*[: -]\s*(.+?)\s*\|\s*(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(p)?.let { m ->
                val steps = m.groupValues[2].split(",").map { it.trim() }
                val saved = LearningEngine.recordVerifiedWin(c, m.groupValues[1], steps, now)
                return if (saved) "Sir, verified win routine save ho gaya — agli baar 0 Brain tokens me chalega (safe steps only)."
                else "Sir, isme unsafe ya too-short steps hain; sirf read/open/remember steps 0-token routine me sakte hain."
            }
        if (ExecutionLogic.eveningRx.matches(p)) return ExecutionLogic.evening(s, now)
        if (ExecutionLogic.reportRx.matches(p)) return ExecutionLogic.report(s)
        return null
    }
}
