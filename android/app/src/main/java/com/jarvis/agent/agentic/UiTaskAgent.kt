package com.jarvis.agent.agentic

import android.content.Context
import android.net.Uri
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.service.DeviceActionExecutor
import com.jarvis.agent.service.MarcusAccessibilityService
import com.jarvis.agent.service.MarcusVoiceEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Screen + web task agent. Loop: read screen → brain picks one step → run it.
 * Sensitive steps (send / pay / submit / delete …) wait for the user's Allow
 * on a heads-up notification. Passwords, OTPs and PINs are never typed.
 */
object UiTaskAgent {
    private const val MAX_STEPS = 25
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    var running: Boolean = false
        private set

    fun start(context: Context, goal: String, mode: String, startUrl: String? = null, language: String = "en-IN") {
        val app = context.applicationContext
        if (running) {
            AgentApprovals.result(app, "Marcus agent busy", "Ek task already chal raha hai. Use 'Stop agent' se roko, phir naya do.")
            return
        }
        running = true
        AgentApprovals.stopRequested = false
        scope.launch {
            val outcome = runCatching { loop(app, goal, mode, startUrl) }
                .getOrElse { "Agent ruk gaya: ${it.message?.take(160) ?: "unknown error"}" }
            running = false
            AgentApprovals.clearProgress(app)
            AgentApprovals.result(app, "Marcus agent", outcome)
            MarcusLogStore.append("UI agent finished: $outcome")
            withContext(Dispatchers.Main) {
                runCatching { MarcusVoiceEngine.speak(app, outcome, language) }
            }
        }
    }

    private suspend fun loop(context: Context, goal: String, mode: String, startUrl: String?): String {
        val api = MarcusApiClient(MarcusConfig(context))
        val executor = DeviceActionExecutor(context)
        val history = mutableListOf<String>()
        val title = if (mode == "web") "Marcus web agent" else "Marcus screen agent"
        AgentApprovals.progress(context, title, "Starting: ${goal.take(80)}")

        if (!startUrl.isNullOrBlank()) {
            withContext(Dispatchers.Main) { executor.openUrl(startUrl) }
            history.add("open_url $startUrl")
            delay(2500)
        }

        repeat(MAX_STEPS) { stepNo ->
            if (AgentApprovals.stopRequested) return "Aapne agent rok diya."
            val service = MarcusAccessibilityService.instance
                ?: return "Accessibility service off hai. Settings → Connections → Device access me Accessibility on karo."
            val snapshot = withContext(Dispatchers.Main) { service.screenSnapshot() }
            val app = MarcusAccessibilityService.lastForegroundPackage
            val response = api.uiAgentStep(goal, mode, snapshot, history, app)
            val step = response.optJSONObject("step") ?: return "Brain ne next step nahi diya."
            val action = step.optString("action", "done")
            val index = step.optInt("index", -1)
            val text = step.optString("text", "")
            val say = step.optString("say", "").ifBlank { action }
            val target = step.optString("target", "").ifBlank { withContext(Dispatchers.Main) { service.snapshotLine(index) } }
            val sensitive = step.optBoolean("sensitive", false)
            AgentApprovals.progress(context, title, "Step ${stepNo + 1}: $say")

            when (action) {
                "done" -> return text.ifBlank { "Kaam ho gaya." }
                "ask_user" -> return "Mujhe aapse poochna hai: ${text.ifBlank { "aage kya karun?" }}"
            }

            if (action == "type" && withContext(Dispatchers.Main) { service.isPasswordAt(index) }) {
                return "Password/PIN field aa gaya — ye main nahi bharta. Aap khud bhar do, phir dobara bolna."
            }
            if (sensitive) {
                val what = when (action) {
                    "type" -> "Type \"${text.take(120)}\""
                    else -> "Tap \"${target.take(80)}\""
                }
                val ok = AgentApprovals.ask(context, "Allow Marcus to continue?", "$what\nGoal: ${goal.take(160)}")
                if (!ok) return "Theek hai, \"${target.take(60)}\" se pehle ruk gaya. Kuch nahi bheja/kharida."
            }

            val done = withContext(Dispatchers.Main) {
                when (action) {
                    "tap" -> service.tapIndex(index)
                    "type" -> service.typeAtIndex(index, text)
                    "scroll" -> service.scrollIndex(index, step.optString("direction", "down") != "up")
                    "back" -> service.goBack()
                    "home" -> service.goHome()
                    "open_app" -> executor.openApp(text)
                    "open_url" -> Uri.parse(text).scheme == "https" && executor.openUrl(text)
                    "wait" -> true
                    else -> false
                }
            }
            history.add("$action ${if (index >= 0) "[$index] " else ""}${target.take(60)} ${if (action == "type") "\"${text.take(60)}\"" else ""} → ${if (done) "ok" else "FAILED"}".trim())
            delay(if (action == "open_app" || action == "open_url") 2500 else if (action == "wait") 2000 else 1200)
        }
        return "25 steps ho gaye, yahin rok diya. Screen check kar lo."
    }
}
