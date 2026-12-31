package com.jarvis.agent.agentic

import android.content.Context
import android.os.Build

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.jarvis.agent.service.MarcusReplyStyle

/**
 * Solo founder / developer quick-capture and daily board — deterministic,
 * works offline with zero API keys.
 *
 * Say "todo: ...", "followup: Ravi ko quote bhejna kal shaam 6", "bug: ...",
 * "idea: ...", "decision: ...", "invoice: ...", "lead: ...", "meeting: ...",
 * "note: ..." — captured in one line with optional due time and reminder.
 * "founder board", "aaj ka plan", "shaam ka review" and "done: ..." close the loop.
 */
object FounderDesk {
    private const val PREFS = "marcus_founder_desk"
    private const val KEY_ITEMS = "items"
    private const val MAX_ITEMS = 300
    private val fmt = SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH)
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)

    private val types = mapOf(
        "todo" to "todo", "task" to "todo", "kaam" to "todo",
        "followup" to "followup", "follow-up" to "followup", "follow up" to "followup",
        "idea" to "idea", "bug" to "bug", "bug log" to "bug", "issue" to "bug",
        "decision" to "decision", "lead" to "lead", "client" to "lead",
        "invoice" to "invoice", "bill" to "invoice", "meeting" to "meeting", "call" to "meeting",
        "note" to "note", "yaad dilana" to "todo", "yaad rakh" to "note"
    )
    private val prefixRx = Regex(
        "^(" + types.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } +
            """)\s*[:\-]\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val captureRx = Regex(
        """^(?:note|todo|task|to-?do|kaam|followup|follow-up|follow up|idea|bug|bug log|issue|decision|lead|client|invoice|bill|payment|meeting|call|yaad dilana|yaad rakh)\s*[:\-]\s*.+""",
        RegexOption.IGNORE_CASE
    )
    private val doneRx = Regex(
        """^(?:done|mark done|complete|poora hua|ho gaya|founder done)\s*[:\-]?\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val boardRx = Regex(
        """^(?:founder board|founder status|mera board|aaj ka plan|aaj kya karna hai|top 3|priority list|kya pending hai)$""",
        RegexOption.IGNORE_CASE
    )
    private val wrapRx = Regex(
        """^(?:shaam ka review|founder wrap|daily wrap|standup|din ka hisaab|aaj ka review)$""",
        RegexOption.IGNORE_CASE
    )

    fun looksLikeCapture(prompt: String) = captureRx.containsMatchIn(prompt.trim())
    fun looksLikeBoard(prompt: String) = boardRx.matches(prompt.trim())
    fun looksLikeWrap(prompt: String) = wrapRx.matches(prompt.trim())
    fun looksLikeDone(prompt: String) = doneRx.matches(prompt.trim())

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun read(c: Context): JSONArray = runCatching { JSONArray(prefs(c).getString(KEY_ITEMS, "[]")) }
        .getOrDefault(JSONArray())
    private fun write(c: Context, items: JSONArray) {
        prefs(c).edit().putString(KEY_ITEMS, items.toString()).apply()
    }

    private fun dueMillis(text: String, now: Calendar): Long? {
        val p = text.lowercase()
        val rel = Regex("""\bin\s+(\d+)\s*(?:min(?:ute)?s?|ghante?|hours?|hrs?)\b|(\d+)\s*(?:min(?:ute)?s?|minat|ghante?|ghanta|hours?|hrs?)\s*(?:baad|me|mein|later)?\b""").find(p)
        if (rel != null) {
            val n = (rel.groupValues[1].ifBlank { rel.groupValues[2] }).toIntOrNull() ?: return null
            if (n <= 0 || n > 720) return null
            val isMin = rel.value.contains("min")
            return now.timeInMillis + n * (if (isMin) 60_000L else 3_600_000L)
        }
        var days = 0
        var matched = false
        when {
            Regex("""\bnext\s+week\b""").containsMatchIn(p) -> { days = 7; matched = true }
            Regex("""\bparso\b""").containsMatchIn(p) -> { days = 2; matched = true }
            Regex("""\bkal\b|\btomorrow\b""").containsMatchIn(p) -> { days = 1; matched = true }
            Regex("""\b\d+\s*(?:din|day)s?\s*(?:baad|me|mein|later)\b""").containsMatchIn(p) -> {
                days = Regex("""\b(\d+)\s*(?:din|day)s?""").find(p)?.groupValues?.get(1)?.toIntOrNull()?.coerceAtMost(30) ?: 0
                matched = true
            }
            Regex("""\baaj\b|\btoday\b""").containsMatchIn(p) -> matched = true
        }
        val t = Regex("""\b(subah|savere|dopahar|dophar|shaam|sham|raat|morning|afternoon|evening|night)?\s*(\d{1,2})(?:[:.](\d{2}))?\s*(?:baje|bje|o'?clock|am|pm)\b""").find(p)
        if (t == null && !matched) return null
        val cal = now.clone() as Calendar
        cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        cal.add(Calendar.DAY_OF_YEAR, days)
        if (t != null) {
            var h = t.groupValues[2].toIntOrNull() ?: return null
            val m = t.groupValues[3].toIntOrNull() ?: 0
            if (h > 23 || m > 59) return null
            val pm = Regex("""\b(pm|shaam|sham|raat|evening|night|dopahar|dophar|afternoon)\b""").containsMatchIn(t.value)
            val am = Regex("""\b(am|subah|savere|morning)\b""").containsMatchIn(t.value)
            if (pm && h in 1..11) h += 12
            if (Regex("""raat|night""").containsMatchIn(t.value) && h == 12) h = 0
            if (am && h == 12) h = 0
            cal.set(Calendar.HOUR_OF_DAY, h)
            cal.set(Calendar.MINUTE, m)
            if (days == 0 && cal.timeInMillis <= now.timeInMillis) cal.add(Calendar.DAY_OF_YEAR, 1)
        } else {
            cal.set(Calendar.HOUR_OF_DAY, 18); cal.set(Calendar.MINUTE, 0)
            if (cal.timeInMillis <= now.timeInMillis) cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun bugContext(c: Context): String =
        "[${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}]"

    /** Returns a receipt when the prompt is a quick capture, otherwise null. */
    fun capture(c: Context, prompt: String): String? {
        val m = prefixRx.matchEntire(prompt.trim()) ?: return null
        val type = types[m.groupValues[1].lowercase()] ?: "note"
        var body = m.groupValues[2].trim().take(1000)
        if (type == "bug" && body.length < 900) body = "$body ${bugContext(c)}"
        val now = Calendar.getInstance()
        val due = dueMillis(body, now)
        val person = Regex("""\b(?:([A-Za-z][A-Za-z .'-]{1,28})\s+ko\b|\bto\s+([A-Za-z][A-Za-z .'-]{1,28}))""")
            .find(body)?.let { (it.groupValues[1] + it.groupValues[2]).trim() }.orEmpty()
        val item = JSONObject()
            .put("id", "cap_" + UUID.randomUUID().toString().take(8))
            .put("type", type)
            .put("text", body)
            .put("status", "open")
            .put("createdAt", now.timeInMillis)
            .put("dueAt", due ?: JSONObject.NULL)
            .put("person", person)
        val items = read(c)
        items.put(item)
        while (items.length() > MAX_ITEMS) items.remove(0)
        write(c, items)

        if (due != null && due > now.timeInMillis && due - now.timeInMillis <= 7 * 86_400_000L) {
            runCatching {
                val req = OneTimeWorkRequestBuilder<HarnessReminderWorker>()
                    .setInitialDelay(due - now.timeInMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .setInputData(workDataOf("text" to "$type: $body"))
                    .build()
                WorkManager.getInstance(c.applicationContext).enqueue(req)
            }
        }
        val dueText = due?.let { " · ${fmt.format(Date(it))} tak" } ?: ""
        return "${MarcusReplyStyle.next("done")} Yaad rakh liya sir: ${body.take(140)}$dueText."
    }

    fun done(c: Context, prompt: String): String? {
        val m = doneRx.matchEntire(prompt.trim()) ?: return null
        val q = m.groupValues[1].trim().lowercase()
        val items = read(c)
        for (i in items.length() - 1 downTo 0) {
            val it = items.optJSONObject(i) ?: continue
            if (it.optString("status") == "done") continue
            val id = it.optString("id")
            val text = it.optString("text").lowercase()
            if (id.equals(q, true) || text.contains(q)) {
                it.put("status", "done").put("completedAt", System.currentTimeMillis())
                write(c, items)
                return "${MarcusReplyStyle.next("done")} ${it.optString("text").take(160)} kaam ho gaya."
            }
        }
        return "Sir, \"${q.take(80)}\" jaisa koi kaam open nahi mila. 'founder board' dekho."
    }

    private fun buckets(c: Context): Triple<MutableList<JSONObject>, MutableList<JSONObject>, MutableList<JSONObject>> {
        val now = System.currentTimeMillis()
        val today = dayFmt.format(Date(now))
        val overdue = mutableListOf<JSONObject>()
        val todayDue = mutableListOf<JSONObject>()
        val backlog = mutableListOf<JSONObject>()
        val items = read(c)
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            if (it.optString("status", "open") == "done") continue
            val due = it.optLong("dueAt", -1L)
            if (due > 0 && due < now) overdue.add(it)
            else if (due > 0 && dayFmt.format(Date(due)) == today) todayDue.add(it)
            else backlog.add(it)
        }
        return Triple(overdue, todayDue, backlog)
    }

    /** On-device today schedule load used by Marcus when friends ask "aaj aaoge?". */
    fun todayLoad(c: Context): Int {
        val (overdue, todayDue, _) = buckets(c)
        val focusBonus = runCatching { if (FocusMode.isActive(c)) 2 else 0 }.getOrDefault(0)
        return overdue.size + todayDue.size + focusBonus
    }

    /** Open items for the background autopilot (due nudges). */
    fun openItems(c: Context): JSONArray {
        val items = read(c)
        val out = JSONArray()
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            if (it.optString("status", "open") != "done") out.put(it)
        }
        return out
    }

    fun board(c: Context): String {
        val (overdue, todayDue, backlog) = buckets(c)
        val open = overdue.size + todayDue.size + backlog.size
        val lines = mutableListOf("Sir, abhi $open kaam khule hain:")
        fun add(title: String, list: List<JSONObject>, limit: Int = 5) {
            if (list.isEmpty()) return
            lines.add("$title:")
            list.take(limit).forEach { lines.add("• ${it.optString("text").take(130)}") }
        }
        add("Time nikal gaya", overdue)
        add("Aaj karne wale", todayDue)
        add("Baaki", backlog)
        val top = (overdue + todayDue + backlog).take(3)
        if (top.isNotEmpty()) lines.add("Pehle ye 3 kar dete hain: " + top.joinToString(" | ") { it.optString("text").take(70) })
        if (open == 0) lines.add("Sab clear hai sir. Naya kaam bolo, main yaad rakh lunga.")
        return lines.joinToString("\n")
    }

    fun wrap(c: Context): String {
        val (overdue, todayDue, backlog) = buckets(c)
        val today = dayFmt.format(Date(System.currentTimeMillis()))
        val items = read(c)
        var doneToday = 0
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            if (it.optString("status") == "done" && dayFmt.format(Date(it.optLong("completedAt", 0L))) == today) doneToday++
        }
        val focus = FocusMode.status(c)
        val lines = listOf(
            "Sir, aaj ka chhota hisaab:",
            "• Aaj ho gaya: $doneToday kaam",
            "• Abhi baaki: ${overdue.size + todayDue.size + backlog.size} (time nikal gaya ${overdue.size}, aaj ka ${todayDue.size})",
            "• $focus",
            (overdue + todayDue).firstOrNull()?.let { "• Kal sabse pehle: ${it.optString("text").take(140)}" }
                ?: "• Kal sabse pehle: backlog se ek kaam choose kar lenge."
        )
        return lines.joinToString("\n")
    }
}
