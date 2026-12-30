package com.jarvis.agent.agentic

import android.content.Context
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import com.jarvis.agent.service.DeviceActionExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Deep-work / focus session for a solo founder: one command turns DND + busy
 * auto-reply on, starts a timer, and restores quietly when the session ends.
 * Honest receipts say clearly if Android refused to change DND.
 */
object FocusMode {
    private const val PREFS = "marcus_focus_mode"
    private val startRx = Regex(
        """^(?:focus mode|deep work|focus shuru karo|focus on|start focus)(?:\s+(?:for\s+)?(\d+)\s*(?:min(?:ute)?s?|minat)?)?$""",
        RegexOption.IGNORE_CASE
    )
    private val stopRx = Regex("""^(?:focus band karo|focus off|stop focus|end focus|focus khatam)$""", RegexOption.IGNORE_CASE)
    private val statusRx = Regex("""^(?:focus status|focus kaise chal raha hai)$""", RegexOption.IGNORE_CASE)
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH)

    fun startMinutes(prompt: String): Int? {
        val m = startRx.matchEntire(prompt.trim()) ?: return null
        return m.groupValues[1].toIntOrNull() ?: 45
    }
    fun looksLikeStop(prompt: String) = stopRx.matches(prompt.trim())
    fun looksLikeStatus(prompt: String) = statusRx.matches(prompt.trim())

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun today() = dayFmt.format(Date(System.currentTimeMillis()))

    fun isActive(c: Context): Boolean {
        val p = prefs(c)
        if (!p.getBoolean("on", false)) return false
        if (p.getLong("until", 0L) <= System.currentTimeMillis()) {
            end(c)
            return false
        }
        return true
    }

    private suspend fun setDnd(app: Context, on: Boolean): Boolean {
        val res = runCatching {
            DeviceActionExecutor(app).executeActions(
                JSONArray().put(JSONObject().put("action", if (on) "dnd_on" else "dnd_off").put("approved", true)),
                speakResult = false, silent = true
            ).second
        }.getOrNull() ?: return false
        return res.optJSONObject(0)?.optString("status") == "done"
    }

    suspend fun start(c: Context, minutesInput: Int): String {
        val app = c.applicationContext
        if (isActive(app)) return status(app)
        val minutes = minutesInput.coerceIn(5, 180)
        val dnd = setDnd(app, true)
        AutoReplyMode.start(app, "busy", minutes)
        val until = System.currentTimeMillis() + minutes * 60_000L
        val p = prefs(app)
        val sessions = if (p.getString("day", "") == today()) p.getInt("sessions", 0) else 0
        p.edit().putBoolean("on", true).putLong("until", until)
            .putInt("minutes", minutes).putString("day", today()).putInt("sessions", sessions + 1).apply()
        runCatching {
            WorkManager.getInstance(app).enqueue(
                OneTimeWorkRequestBuilder<FocusEndWorker>()
                    .setInitialDelay(minutes.toLong(), TimeUnit.MINUTES)
                    .build()
            )
        }
        return "Focus mode $minutes min shuru: " +
            (if (dnd) "DND on" else "DND change nahi ho paaya (Android restriction)") +
            " + auto-reply busy. Timer par DND off aur auto-reply band kar dunga. 'focus status' se check kar sakte ho."
    }

    fun end(c: Context): String {
        val app = c.applicationContext
        val p = prefs(app)
        val wasActive = p.getBoolean("on", false)
        p.edit().putBoolean("on", false).putLong("until", 0L).apply()
        val missed = AutoReplyMode.stop(app)
        val dndOff = runBlocking(Dispatchers.IO) { runCatching { setDnd(app, false) }.getOrDefault(false) }
        val missedText = if (missed.isNotEmpty()) " · miss hue: ${missed.take(5).joinToString(", ")}" else ""
        return if (!wasActive) "Koi focus session active nahi tha."
        else "Focus session khatam: " +
            (if (dndOff) "DND off" else "DND off nahi ho paaya — phone Settings me check karo") +
            " + auto-reply band$missedText."
    }

    fun status(c: Context): String {
        val p = prefs(c)
        if (!isActive(c)) return "Abhi koi focus session nahi chal raha. 'focus mode 45' se shuru karo."
        val left = ((p.getLong("until", 0L) - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0)
        val todaySessions = if (p.getString("day", "") == today()) p.getInt("sessions", 0) else 0
        return "Focus active: $left min baaki · aaj $todaySessions session${if (todaySessions == 1) "" else "s"} · DND + auto-reply busy. 'focus band karo' se abhi khatam."
    }
}

class FocusEndWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        FocusMode.end(applicationContext)
        return Result.success()
    }
}
