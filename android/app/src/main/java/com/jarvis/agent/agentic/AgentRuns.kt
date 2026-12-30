package com.jarvis.agent.agentic

import android.content.Context
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusLogStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phone driver for persistent long-horizon Harness runs (Marcus Genius).
 * The Brain checkpoints the transcript/state; this driver advances one step at
 * a time, executes any requested phone tools (with Allow prompts), and posts
 * their results back. A paused/expired run can be resumed later from chat.
 */
object AgentRuns {
    private const val PREFS = "marcus_agent_runs"
    private const val MAX_DRIVE_STEPS = 30

    fun activeId(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("active", null)

    fun saveActive(context: Context, id: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("active", id).apply()
    }

    suspend fun drive(
        context: Context,
        api: MarcusApiClient,
        prompt: String,
        language: String,
        existingId: String? = null
    ): String {
        val app = context.applicationContext
        val runner = PhoneToolRunner(app)
        AgentApprovals.stopRequested = false
        var runId = existingId

        if (runId.isNullOrBlank()) {
            val created = api.agentRunRequest(
                "POST", "/api/agent/runs",
                JSONObject()
                    .put("title", prompt.take(120))
                    .put("goal", prompt.take(4000))
                    .put("language", language)
            )
            if (!created.optBoolean("ok", false)) {
                return created.optString("error", "Persistent goal start nahi ho paaya.")
            }
            runId = created.optJSONObject("run")?.optString("id").orEmpty()
            if (runId.isBlank()) return "Brain ne run ID nahi diya; goal start nahi hua."
        }
        saveActive(app, runId)

        var toolResults = JSONArray()
        var followUp = ""
        repeat(MAX_DRIVE_STEPS) { step ->
            if (AgentApprovals.stopRequested) {
                AgentApprovals.clearProgress(app)
                return "Theek hai, goal $runId yahin pause kiya. Baad me 'goal resume karo' se chalega."
            }
            val body = JSONObject().put("language", language)
            if (toolResults.length() > 0) body.put("toolResults", toolResults)
            if (followUp.isNotBlank()) body.put("goal", followUp)
            val r = api.agentRunRequest("POST", "/api/agent/runs/$runId/step", body)
            if (!r.optBoolean("ok", false)) {
                AgentApprovals.clearProgress(app)
                return r.optString("error", "Goal step fail ho gaya.")
            }
            val out = r.optJSONObject("result") ?: JSONObject()
            val runStatus = r.optString("runStatus", out.optString("status", ""))
            AgentApprovals.progress(app, "Marcus goal chalata hai", "Step ${step + 1}: ${out.optString("status", runStatus)}")
            when (out.optString("status")) {
                "done" -> {
                    AgentApprovals.clearProgress(app)
                    saveActive(app, null)
                    MarcusLogStore.append("Agent run $runId done in ${step + 1} steps")
                    return out.optString("reply").ifBlank { "Goal complete ho gaya." }
                }
                "ask" -> {
                    AgentApprovals.clearProgress(app)
                    return out.optString("question").ifBlank { "Kya karun?" } +
                        " (goal $runId paused; jawab ke saath 'goal resume karo' bolo)"
                }
                "phone" -> {
                    val calls = out.optJSONArray("calls") ?: JSONArray()
                    val results = JSONArray()
                    for (i in 0 until calls.length()) {
                        val c = calls.optJSONObject(i) ?: continue
                        val name = c.optString("name")
                        val args = c.optJSONObject("args") ?: JSONObject()
                        AgentApprovals.progress(app, "Marcus goal chalata hai", name.replace('_', ' '))
                        val value = if (AgentApprovals.stopRequested) "User stopped the agent."
                        else runner.run(name, args)
                        MarcusLogStore.append("Agent run $runId tool $name → ${value.take(100)}")
                        results.put(JSONObject().put("id", c.optString("id")).put("name", name).put("output", value))
                    }
                    toolResults = results
                    followUp = ""
                }
                "continue" -> { toolResults = JSONArray(); followUp = "" }
                else -> {
                    AgentApprovals.clearProgress(app)
                    return when (runStatus) {
                        "paused", "expired", "waiting_phone" ->
                            "Goal $runId abhi $runStatus hai${out.optString("reason").takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""}. Baad me 'goal resume karo' se aage badh sakte hain."
                        else -> out.optString("error").ifBlank { "Goal $runId ruk gaya (${out.optString("reason", runStatus)})." }
                    }
                }
            }
        }
        AgentApprovals.clearProgress(app)
        return "Goal $runId ke liye is baar ke steps khatam. Baad me 'goal resume karo' se checkpoint se aage chalega."
    }

    suspend fun status(context: Context, api: MarcusApiClient): String {
        val r = api.agentRunRequest("GET", "/api/agent/runs")
        if (!r.optBoolean("ok", false)) return r.optString("error", "Goal status nahi mila.")
        val runs = r.optJSONArray("runs") ?: JSONArray()
        if (runs.length() == 0) return "Abhi koi persistent goal nahi hai."
        val lines = (0 until minOf(runs.length(), 6)).mapNotNull { i ->
            val run = runs.optJSONObject(i) ?: return@mapNotNull null
            "- ${run.optString("title").take(70)} [${run.optString("status")}, ${run.optInt("steps")} steps]"
        }
        return "Persistent goals:\n${lines.joinToString("\n")}"
    }

    suspend fun pause(context: Context, api: MarcusApiClient): String {
        val id = activeId(context) ?: return "Abhi koi active goal nahi hai."
        val r = api.agentRunRequest("POST", "/api/agent/runs/$id/pause", JSONObject())
        saveActive(context, null)
        return if (r.optBoolean("ok", false)) "Goal $id pause kar diya."
        else r.optString("error", "Goal pause nahi ho paaya.")
    }
}
