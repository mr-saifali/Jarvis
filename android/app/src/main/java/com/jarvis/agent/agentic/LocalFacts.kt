package com.jarvis.agent.agentic

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tier 1: deterministic time/day/date answers on the phone itself.
 * 0 network requests, 0 Brain tokens — no API call is made at all.
 * Live weather stays on the Brain's free Open-Meteo deterministic path.
 */
object LocalFacts {
    private val timeRx = Regex("""^(?:(?:abhi|kya|kitne|kitni|current|now|exact)\s+)?(?:baje|time|samay)\s*(?:kya hai|hua|batao|bataiye|dikhao)?$|^(?:kitne\s+baje|kya\s+time|current\s+time|what\s+time\s+is\s+it|abhi\s+kitne\s+baje)\b""", RegexOption.IGNORE_CASE)
    private val tail = """(?:\s+(?:hai|batao|bataiye|dikhao|hoga|kya))?[?!.]*$"""
    private val dayRx = Regex("""^(?:(?:aaj|today)\s+(?:kaun\s+sa\s+din|kya\s+din|kya\s+tareekh|kitni\s+tareekh|date|day|ka\s+date|ka\s+din)|what\s+day\s+is\s+it)${tail}""", RegexOption.IGNORE_CASE)
    private val tomorrowRx = Regex("""^(?:kal\s+(?:kaun\s+sa\s+din|kya\s+din|kya\s+hoga)|tomorrow'?s\s+day)${tail}""", RegexOption.IGNORE_CASE)

    private fun fmt(pattern: String, at: Long) =
        SimpleDateFormat(pattern, Locale.ENGLISH).apply { timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata") }.format(Date(at))

    fun answer(prompt: String, now: Long = System.currentTimeMillis()): String? {
        val p = prompt.trim().lowercase().replace(Regex("""[?!.]+$"""), "")
        if (p.isEmpty() || p.length > 120) return null
        return when {
            timeRx.matches(p) ->
                "Sir, abhi IST ${fmt("h:mm a", now)} hai (${fmt("d MMMM yyyy", now)}, ${fmt("EEEE", now)})."
            dayRx.matches(p) ->
                "Sir, aaj ${fmt("EEEE", now)} hai — ${fmt("d MMMM yyyy", now)} (IST)."
            tomorrowRx.matches(p) ->
                "Sir, kal ${fmt("EEEE", now + 86_400_000L)} hai (${fmt("d MMMM yyyy", now + 86_400_000L)})."
            else -> null
        }
    }
}
