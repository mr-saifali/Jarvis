package com.jarvis.agent.agentic

import android.content.Context
import android.os.Build
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.service.MarcusAccessibilityService
import com.jarvis.agent.service.MarcusNotificationService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phone side of the Marcus Harness. Sends the goal to the Brain's agent loop,
 * runs any phone tools it asks for, posts the results back, and repeats until
 * the Brain gives a final answer or asks the user a question.
 *
 * Keeps the conversation for 15 minutes so follow-ups ("aur sasta dikhao",
 * "usko bhi bhej do") continue the same task.
 */
object HarnessAgent {
    private const val PREFS = "marcus_harness"
    private const val KEEP_MS = 15 * 60_000L
    private const val MAX_ROUNDS = 30

    data class Result(val text: String, val ok: Boolean, val notConfigured: Boolean = false)

    private var transcript = JSONArray()
    private var state = JSONObject()
    private var askId: String? = null
    private var lastActive = 0L
    private val lock = Mutex()

    fun enabled(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", true)
    fun setEnabled(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()

    fun reset() { transcript = JSONArray(); state = JSONObject(); askId = null }

    private fun phoneInfo(c: Context) = JSONObject()
        .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
        .put("android", Build.VERSION.RELEASE)
        .put("accessibility", MarcusAccessibilityService.instance != null)
        .put("notification_access", MarcusNotificationService.isReady())
        .put("gmail", GmailSkill.isConfigured(c))
        .put("location", LocationSkill.hasPermission(c))
        .put("screen_recall", ScreenRecall.enabled(c))
        .put("kharcha_tracker", ExpenseTracker.enabled(c))
        .put("browser_open", com.jarvis.agent.browser.BrowserDomController.hasPage())
        .put("browser_tabs", com.jarvis.agent.browser.BrowserDomController.tabCount())
        .put("browser_tasks_active", com.jarvis.agent.browser.BrowserTaskLogic.isActiveCount(
            com.jarvis.agent.browser.BrowserTaskRunner.tasks(c)))
        .put("browser_handoff_pending", com.jarvis.agent.browser.BrowserSessionStore.pendingHandoff(c)?.label.orEmpty())

    suspend fun run(context: Context, prompt: String, language: String): Result = lock.withLock { runLocked(context, prompt, language) }

    private suspend fun runLocked(context: Context, prompt: String, language: String): Result {
        val app = context.applicationContext
        val api = MarcusApiClient(MarcusConfig(app))
        val runner = PhoneToolRunner(app)
        if (System.currentTimeMillis() - lastActive > KEEP_MS || Regex("""^(new chat|naya task|reset|bhool jao)\b""", RegexOption.IGNORE_CASE).containsMatchIn(prompt)) reset()
        lastActive = System.currentTimeMillis()
        AgentApprovals.stopRequested = false

        var body = JSONObject()
            .put("transcript", transcript)
            .put("state", state)
            .put("phone", phoneInfo(app))
            .put("language", language)
        val pendingAsk = askId
        if (pendingAsk != null) {
            body.put("toolResults", JSONArray().put(JSONObject().put("id", pendingAsk).put("name", "ask_user").put("output", "User answered: $prompt")))
            askId = null
        } else {
            body.put("goal", prompt)
        }

        try {
            repeat(MAX_ROUNDS) {
                if (AgentApprovals.stopRequested) { AgentApprovals.clearProgress(app); return Result("Theek hai, rok diya.", true) }
                val r = api.agentRun(body)
                if (!r.optBoolean("ok", false)) {
                    AgentApprovals.clearProgress(app)
                    return Result(r.optString("error", "Brain agent error"), false, r.optString("code") == "HARNESS_NOT_CONFIGURED")
                }
                transcript = r.optJSONArray("transcript") ?: JSONArray()
                state = r.optJSONObject("state") ?: JSONObject()
                when (r.optString("status")) {
                    "done" -> {
                        AgentApprovals.clearProgress(app)
                        MarcusLogStore.append("Harness done via ${r.optString("model")}")
                        return Result(r.optString("reply").ifBlank { "Ho gaya." }, true)
                    }
                    "ask" -> {
                        AgentApprovals.clearProgress(app)
                        askId = r.optString("askId").ifBlank { null }
                        return Result(r.optString("question"), true)
                    }
                    "phone" -> {
                        val calls = r.optJSONArray("calls") ?: JSONArray()
                        val results = JSONArray()
                        r.optString("say").takeIf { it.isNotBlank() }?.let { AgentApprovals.progress(app, "Marcus kaam kar raha hai", it.take(140)) }
                        for (i in 0 until calls.length()) {
                            val c = calls.getJSONObject(i)
                            val name = c.optString("name")
                            AgentApprovals.progress(app, "Marcus kaam kar raha hai", toolLabel(name, c.optJSONObject("args") ?: JSONObject()))
                            val out = if (AgentApprovals.stopRequested) "User stopped the agent." else runner.run(name, c.optJSONObject("args") ?: JSONObject())
                            MarcusLogStore.append("Harness tool $name → ${out.take(120)}")
                            results.put(JSONObject().put("id", c.optString("id")).put("name", name).put("output", out))
                        }
                        body = JSONObject().put("transcript", transcript).put("state", state).put("toolResults", results)
                            .put("phone", phoneInfo(app)).put("language", language)
                    }
                    "continue" -> {
                        AgentApprovals.progress(app, "Marcus kaam kar raha hai", "Soch raha hoon…")
                        body = JSONObject().put("transcript", transcript).put("state", state).put("phone", phoneInfo(app)).put("language", language)
                    }
                    else -> { AgentApprovals.clearProgress(app); return Result(r.optString("error", "Agent error"), false) }
                }
            }
            AgentApprovals.clearProgress(app)
            return Result("Task lamba ho gaya, yahin roka. Aage kya karun?", false)
        } catch (e: Exception) {
            AgentApprovals.clearProgress(app)
            throw e
        }
    }

    private fun toolLabel(name: String, a: JSONObject) = when (name) {
        "read_screen" -> "Screen padh raha hoon"
        "tap" -> "Tap: ${a.optString("label")}"
        "type_text" -> "Likh raha hoon"
        "open_app" -> "${a.optString("app")} khol raha hoon"
        "open_url" -> "Link khol raha hoon"
        "send_whatsapp", "send_sms" -> "${a.optString("who")} ko message"
        "call_contact" -> "${a.optString("who")} ko call"
        "gmail_read" -> "Mail check kar raha hoon"
        "gmail_send" -> "Mail bhej raha hoon"
        "get_location" -> "Location dekh raha hoon"
        "browser_navigate" -> "Background browser me page khol raha hoon"
        "browser_read_dom", "browser_page_text", "browser_extract", "browser_find" -> "Page padh raha hoon"
        "browser_click", "browser_check", "browser_hover", "browser_select", "browser_press" -> "Page pe ${name.removePrefix("browser_")} kar raha hoon"
        "browser_fill" -> "Page me likh raha hoon"
        "browser_scroll" -> "Page scroll kar raha hoon"
        "browser_wait" -> "Page ka intezaar kar raha hoon"
        "browser_tabs" -> "Background tabs sambhal raha hoon"
        "browser_show" -> "Browser screen pe la raha hoon"
        "browser_hide" -> "Browser wapas background me le ja raha hoon"
        "browser_inspect" -> "Inspect snapshot padh raha hoon"
        "browser_tasks" -> "Background browser tasks sambhal raha hoon"
        "browser_checkpoint" -> "Browser session checkpoint save kar raha hoon"
        "browser_research" -> "Multi-site research brief bana raha hoon"
        "browser_visual" -> "Page ka visual/layout check kar raha hoon"
        "browser_handoff" -> "Browser handoff sambhal raha hoon"
        "browser_workflow" -> "Multi-step browser workflow chala raha hoon"
        "browser_windows" -> "On-screen browser screens sambhal raha hoon"
        "github_status" -> "GitHub dev readiness check kar raha hoon"
        "github_push" -> "GitHub pe Allow ke baad push kar raha hoon"
        "github_pr" -> "GitHub PR khol raha hoon"
        "github_merge" -> "CI check ke baad GitHub PR merge kar raha hoon"
        "deck_list" -> "Cloud screen elements dekh raha hoon"
        "deck_add" -> "Cloud screen element jod raha hoon"
        "deck_refresh" -> "Cloud screen elements refresh kar raha hoon"
        "code_search" -> "Code me search kar raha hoon"
        "dev_sandbox" -> "Sandbox me command chala raha hoon"
        else -> name.replace('_', ' ')
    }
}
