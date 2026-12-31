package com.jarvis.agent.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.jarvis.agent.ExecutionStore
import com.jarvis.agent.agentic.AgentRuns
import com.jarvis.agent.agentic.FocusMode
import com.jarvis.agent.agentic.FounderDesk
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfileStore
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Background Autopilot — phone aazad ho to bhi Marcus apne aap kaam karta hai:
 * 1) notifications → "todo:/followup:/bug:" auto-save (notifications)
 * 2) due/overdue follow-up yaad (due)
 * 3) subah 9 baje plan, shaam 7 baje review, raat 8:30 activity report (digest)
 * 4) HTTPS watchlist: badlaav / price / competitor (watchlist)
 * 5) active persistent goal checkpoint se aage (goal)
 * 6) read-later links ka local text (readlater)
 * 7) "background flow <goal>" hidden browser multi-step + DOM verify + Allow (flow)
 *
 * Har module ka alag on/off, dry-run mode aur "Aaj background me kya hua" log.
 * Koi bahar ka message/call khud nahi hota; sensitive steps par Allow chahiye.
 */
object BackgroundAutopilot {
    private const val PREFS = "marcus_background_autopilot"
    private const val ALERT_CHANNEL = "jarvis_alerts"
    private const val DUE_INTERVAL_MS = 60_000L
    private const val GOAL_INTERVAL_MS = 3 * 60_000L
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(c: Context): Boolean = MarcusConfig(c).backgroundAutopilot

    fun setEnabled(c: Context, value: Boolean) {
        MarcusConfig(c).backgroundAutopilot = value
    }

    private fun moduleOn(c: Context, name: String): Boolean =
        AutopilotLog.moduleEnabled(c, name)

    private fun isQuiet(): Boolean {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour < 7 || hour >= 22
    }

    private fun notify(c: Context, title: String, body: String) {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                nm.createNotificationChannel(
                    NotificationChannel(ALERT_CHANNEL, "Marcus alerts", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
        }
        val notification = NotificationCompat.Builder(c, ALERT_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title.take(80))
            .setContentText(body.take(200))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(600)))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(body.hashCode() + 3000, notification) }
    }

    /** Quiet chat line + optional Android notification, without a fake user bubble. */
    private fun report(c: Context, module: String, message: String, title: String = "Marcus", alert: Boolean = true) {
        if (AutopilotLog.isDryRun(c)) {
            AutopilotLog.record(c, module, "(dry-run) $message", dryRun = true)
            return
        }
        ExecutionStore.init(c.applicationContext)
        ExecutionStore.note(message, "Marcus · background")
        AutopilotLog.record(c, module, message, dryRun = false)
        MarcusLogStore.append("Autopilot [$module]: $message".take(200))
        if (alert) notify(c, title, message)
    }

    /** Notification posted → agar usme explicit capture syntax ho to board me daal do. */
    fun autoCaptureNotification(c: Context, appLabel: String, title: String, text: String, key: String): String? {
        if (!enabled(c) || !moduleOn(c, "notifications") || !MarcusConfig(c).notificationIntelligence) return null
        if (isQuiet() || FocusMode.isActive(c)) return null
        val p = prefs(c)
        if (p.getBoolean("seen:$key", false)) return null
        val combined = listOf(title, text).firstOrNull { FounderDesk.looksLikeCapture(it) } ?: return null
        if (AutopilotLog.isDryRun(c)) {
            AutopilotLog.record(c, "notifications", "(dry-run) save hota: ${combined.take(120)}", dryRun = true)
            return null
        }
        val saved = FounderDesk.capture(c, combined.trim()) ?: return null
        p.edit().putBoolean("seen:$key", true).apply()
        report(c, "notifications", "Sir, $appLabel se mila kaam yaad rakh liya: ${combined.take(120)}", "Marcus · board me save", alert = false)
        return saved
    }

    /** Heartbeat ke saath chalta hai; har sub-task apne aap throttle hota hai. */
    suspend fun tick(c: Context, config: MarcusConfig, api: MarcusApiClient) {
        if (!enabled(c) || isQuiet()) return
        ExecutionStore.init(c.applicationContext)
        val now = System.currentTimeMillis()
        val p = prefs(c)
        val cal = Calendar.getInstance()
        val dry = AutopilotLog.isDryRun(c)

        // 1) Due / overdue follow-up nudges (har 1 min me ek baar, per item dedupe)
        if (moduleOn(c, "due") && now - p.getLong("last_due", 0L) >= DUE_INTERVAL_MS) {
            p.edit().putLong("last_due", now).apply()
            if (!FocusMode.isActive(c)) {
                val items = FounderDesk.openItems(c)
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val due = item.optLong("dueAt", -1L)
                    if (due <= 0L || due > now) continue
                    val tag = "nudged:${item.optString("id")}:$due"
                    if (p.getBoolean(tag, false)) continue
                    val body = item.optString("text").take(140)
                    if (dry) {
                        AutopilotLog.record(c, "due", "(dry-run) yaad dilana tha: $body", dryRun = true)
                        continue
                    }
                    report(c, "due", "Sir, '$body' ka time ho gaya hai. Kar lenge?", "Marcus · yaad dilana")
                    p.edit().putBoolean(tag, true).apply()
                }
            }
        }

        // 2) Subah 9 baje plan, shaam 7 baje review, raat 8:30 kaam ka hisaab (ek baar per din)
        if (moduleOn(c, "digest") && now - p.getLong("last_digest", 0L) >= 55 * 60_000L) {
            val today = dayFmt.format(Date(now))
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            val slot = when (hour) {
                in 9..10 -> "morning"
                in 19..20 -> "wrap"
                in 20..21 -> "report"
                else -> ""
            }
            if (slot.isNotBlank() && p.getString("digest:$today", "") != slot) {
                val text = when (slot) {
                    "wrap" -> FounderDesk.wrap(c)
                    "report" -> AutopilotLog.summary(c)
                    else -> FounderDesk.board(c)
                }
                if (!dry) p.edit().putString("digest:$today", slot).putLong("last_digest", now).apply()
                report(c, "digest", text, "Marcus · aaj ka hisaab", alert = false)
            }
        }

        // 3) HTTPS watchlist (badlaav / price / competitor)
        if (moduleOn(c, "watchlist")) {
            if (dry) AutopilotLog.record(c, "watchlist", "(dry-run) watchlist check", dryRun = true)
            else BackgroundWatchlist.check(c).forEach { report(c, "watchlist", it, "Marcus · watchlist") }
        }

        // 4) Read-later local text save
        if (moduleOn(c, "readlater")) {
            if (dry) AutopilotLog.record(c, "readlater", "(dry-run) read-later fetch", dryRun = true)
            else ReadLaterQueue.fetchPending(c).forEach { report(c, "readlater", it, "Marcus · read later", alert = false) }
        }

        // 5) Queued background flow ("background flow <kaam>")
        if (moduleOn(c, "flow")) {
            val queued = BackgroundFlows.pending(c)
            if (!queued.isNullOrBlank() && !config.pairingPaused) {
                if (dry) {
                    AutopilotLog.record(c, "flow", "(dry-run) flow: ${queued.take(120)}", dryRun = true)
                } else {
                    BackgroundFlows.clearPending(c)
                    report(c, "flow", BackgroundFlows.run(c, api, queued), "Marcus · background flow", alert = false)
                }
            }
        }

        // 6) Active persistent goal checkpoint se aage
        val goalId = AgentRuns.activeId(c)
        if (moduleOn(c, "goal") && !goalId.isNullOrBlank() &&
            now - p.getLong("last_goal", 0L) >= GOAL_INTERVAL_MS &&
            !config.pairingPaused && !FocusMode.isActive(c)) {
            p.edit().putLong("last_goal", now).apply()
            if (dry) {
                AutopilotLog.record(c, "goal", "(dry-run) goal checkpoint", dryRun = true)
            } else {
                val outcome = runCatching {
                    AgentRuns.drive(c, api, "", OperatorProfileStore(c).profile.language, existingId = goalId)
                }.getOrNull()
                if (!outcome.isNullOrBlank()) {
                    report(c, "goal", "Sir, background me goal aage badha: ${outcome.take(240)}", "Marcus · goal", alert = false)
                }
            }
        }
    }
}
