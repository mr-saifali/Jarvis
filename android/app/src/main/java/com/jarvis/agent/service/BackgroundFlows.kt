package com.jarvis.agent.service

import android.content.Context
import com.jarvis.agent.agentic.AgentRuns
import com.jarvis.agent.browser.BrowserDomController
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.OperatorProfileStore

/**
 * #10 Background flow autopilot — "background flow <goal>" ek baar bolo,
 * Marcus hidden browser tabs me multi-step kaam chalaata hai, DOM se verify
 * karta hai, aur bhej/confirm/pay jaise steps par Allow notification deta hai.
 */
object BackgroundFlows {
    private const val PREFS = "marcus_background_flows"
    private const val KEY_PENDING = "pending_goal"
    private const val KEY_LAST = "last_status"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun queue(c: Context, goal: String): String {
        val clean = goal.trim().take(1000)
        if (clean.isBlank()) return "Sir, kaam batao to main background me chalaun."
        prefs(c).edit().putString(KEY_PENDING, clean).apply()
        AutopilotLog.record(c, "flow", "Queue hua: ${clean.take(120)}", false)
        return "${MarcusReplyStyle.next("start")} '$clean' background flow me le liya. Screen aazad rakho; Allow chahiye to notification aa jayegi."
    }

    fun pending(c: Context): String? = prefs(c).getString(KEY_PENDING, null)?.takeIf { it.isNotBlank() }

    fun clearPending(c: Context) {
        prefs(c).edit().remove(KEY_PENDING).apply()
    }

    fun lastStatus(c: Context): String =
        prefs(c).getString(KEY_LAST, null)?.takeIf { it.isNotBlank() }
            ?: "Sir, abhi koi background flow nahi chal raha. 'background flow <kaam>' bolo."

    /** Runs one queued flow (or advances an active goal) with hidden browser + DOM check. */
    suspend fun run(c: Context, api: MarcusApiClient, goal: String? = null): String {
        BrowserDomController.bind(c)
        val before = runCatching { BackgroundWatchlist.sha256(BrowserDomController.pageText(c, 2000)) }
            .getOrDefault("")
        val language = OperatorProfileStore(c).profile.language
        val outcome = runCatching {
            val existing = if (goal.isNullOrBlank()) AgentRuns.activeId(c) else null
            AgentRuns.drive(c, api, goal.orEmpty(), language, existingId = existing)
        }.getOrDefault("Sir, background flow abhi nahi chal paya. Thodi der baad dobara try karunga.")
        val after = runCatching { BackgroundWatchlist.sha256(BrowserDomController.pageText(c, 2000)) }
            .getOrDefault("")
        val verified = before.isNotBlank() && after.isNotBlank() && before != after
        val note = "Flow ${goal?.take(80) ?: "checkpoint"}: ${outcome.take(160)} · page ${if (verified) "badla" else "same"}"
        prefs(c).edit().putString(KEY_LAST, outcome.take(240)).apply()
        AutopilotLog.record(c, "flow", note, false)
        return "${MarcusReplyStyle.next("done")} Background flow: ${outcome.take(240)}"
    }
}
