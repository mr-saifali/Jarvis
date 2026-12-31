package com.jarvis.agent.browser

import android.content.Context
import com.jarvis.agent.agentic.AgentApprovals
import com.jarvis.agent.agentic.OnDeviceVault
import com.jarvis.agent.data.MarcusLogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Multi-step browser workflows: ordered steps executed in one dedicated tab,
 * with verification after every action, checkpointing, CAPTCHA/login handoff,
 * and an honest final brief. Deterministic local execution = 0 Brain tokens;
 * the LLM can supply step lists via the `browser_workflow` harness tool.
 */
object BrowserWorkflowLogic {
    data class Step(val action: String, val value: String = "", val label: String = "")
    data class Workflow(
        val id: String,
        val goal: String,
        val tabId: String,
        val steps: List<Step>,
        val index: Int = 0,
        val status: String = "queued",
        val log: List<String> = emptyList(),
        val brief: String = "",
        val createdAt: Long = 0L,
        val updatedAt: Long = 0L
    )

    val VALID_ACTIONS = setOf("open", "wait", "read", "find", "click", "fill", "extract", "verify", "done")

    val startRx = Regex("""^(?:browser\s+)?(?:multi[\s-]?step(?:\s+task)?|workflow|steps)(?:\s+(?:start|banao|chalu\s+karo|karo|:))?\s+(.+)$""", RegexOption.IGNORE_CASE)
    val statusRx = Regex("""^(?:browser\s+)?(?:multi[\s-]?step|workflow)\s+(?:status|dekho)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
    val pauseRx = Regex("""^(?:browser\s+)?(?:multi[\s-]?step|workflow)\s+(?:pause|rok\s+do)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
    val resumeRx = Regex("""^(?:browser\s+)?(?:multi[\s-]?step|workflow)\s+(?:resume|aage\s+badho)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
    val resultsRx = Regex("""^(?:browser\s+)?(?:multi[\s-]?step|workflow)\s+(?:results?|brief)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)

    fun normalizeAction(raw: String): String = raw.trim().lowercase().let { if (it in VALID_ACTIONS) it else "read" }

    /** Build a deterministic research workflow from a goal + HTTPS URLs. */
    fun fromGoal(goal: String, urls: List<String>): List<Step> {
        val clean = goal.trim().ifBlank { "Browser workflow" }
        val steps = mutableListOf<Step>()
        urls.take(4).forEach { url ->
            steps.add(Step("open", url, "Open $url"))
            steps.add(Step("wait", "3000", "Wait for page"))
            steps.add(Step("read", "6000", "Read page"))
            steps.add(Step("verify", "", "Verify page loaded"))
        }
        if (steps.isEmpty()) steps.add(Step("read", "6000", "Read current page"))
        steps.add(Step("done", clean, "Brief"))
        return steps
    }

    fun next(wf: Workflow, output: String, now: Long): Workflow {
        val nextIndex = wf.index + 1
        val line = "[${wf.steps[wf.index].action}] ${output.take(180)}"
        val log = (wf.log + line).take(40)
        return wf.copy(index = nextIndex, log = log, updatedAt = now,
            status = if (nextIndex >= wf.steps.size) "done" else "running")
    }

    fun summary(wf: Workflow): String =
        "Workflow ${wf.id} [${wf.status}] ${wf.goal.take(80)} · ${minOf(wf.index, wf.steps.size)}/${wf.steps.size} steps" +
            (wf.log.lastOrNull()?.let { "\nLast: $it" } ?: "") +
            if (wf.brief.isNotBlank()) "\n${wf.brief.take(800)}" else ""
}

object BrowserWorkflowRunner {
    private const val PREFS = "marcus_browser_workflows"
    private const val KEY = "workflows"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lock = Mutex()
    private val jobs = java.util.concurrent.ConcurrentHashMap<String, Job>()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(c: Context): List<BrowserWorkflowLogic.Workflow> {
        val raw = OnDeviceVault.getString(c, KEY) ?: prefs(c).getString(KEY, "") ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<BrowserWorkflowLogic.Workflow>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val steps = mutableListOf<BrowserWorkflowLogic.Step>()
            val sa = o.optJSONArray("steps") ?: JSONArray()
            for (j in 0 until sa.length()) {
                val s = sa.optJSONObject(j) ?: continue
                steps.add(BrowserWorkflowLogic.Step(s.optString("action"), s.optString("value"), s.optString("label")))
            }
            val log = mutableListOf<String>()
            val la = o.optJSONArray("log") ?: JSONArray()
            for (j in 0 until la.length()) log.add(la.optString(j))
            out.add(BrowserWorkflowLogic.Workflow(
                id = o.optString("id"), goal = o.optString("goal"), tabId = o.optString("tabId"),
                steps = steps, index = o.optInt("index"), status = o.optString("status").ifBlank { "paused" },
                log = log, brief = o.optString("brief"), createdAt = o.optLong("createdAt"), updatedAt = o.optLong("updatedAt")
            ))
        }
        return out
    }

    private fun save(c: Context, rows: List<BrowserWorkflowLogic.Workflow>) {
        val arr = JSONArray()
        rows.take(8).forEach { wf ->
            val sa = JSONArray(); wf.steps.forEach { sa.put(JSONObject().put("action", it.action).put("value", it.value).put("label", it.label)) }
            val la = JSONArray(); wf.log.forEach { la.put(it) }
            arr.put(JSONObject().put("id", wf.id).put("goal", wf.goal).put("tabId", wf.tabId)
                .put("steps", sa).put("index", wf.index).put("status", wf.status)
                .put("log", la).put("brief", wf.brief.take(6000)).put("createdAt", wf.createdAt).put("updatedAt", wf.updatedAt))
        }
        val text = arr.toString()
        if (!OnDeviceVault.putString(c, KEY, text)) prefs(c).edit().putString(KEY, text).apply()
        else prefs(c).edit().remove(KEY).apply()
    }

    private suspend fun update(c: Context, id: String, transform: (BrowserWorkflowLogic.Workflow) -> BrowserWorkflowLogic.Workflow): BrowserWorkflowLogic.Workflow? =
        lock.withLock {
            val cur = all(c).firstOrNull { it.id == id } ?: return@withLock null
            val next = transform(cur).copy(updatedAt = System.currentTimeMillis())
            save(c, listOf(next) + all(c).filter { it.id != id })
            next
        }

    fun find(c: Context, target: String): BrowserWorkflowLogic.Workflow? {
        val q = target.trim()
        val rows = all(c)
        return rows.firstOrNull { it.id.equals(q, true) }
            ?: rows.firstOrNull { it.goal.contains(q, true) }
            ?: rows.firstOrNull { q.isBlank() }
    }

    fun start(c: Context, goal: String, steps: List<BrowserWorkflowLogic.Step>): BrowserWorkflowLogic.Workflow {
        val app = c.applicationContext
        val now = System.currentTimeMillis()
        val id = "wf_" + UUID.randomUUID().toString().take(8)
        val wf = BrowserWorkflowLogic.Workflow(id, goal.take(300), "wf-$id", steps.take(24), 0, "queued", emptyList(), "", now, now)
        synchronized(this) { save(app, listOf(wf) + all(app)) }
        BrowserSessionStore.create(app, goal.take(80), goal, steps.firstOrNull { it.action == "open" }?.value.orEmpty(), wf.tabId, now)
        MarcusLogStore.append("Browser workflow queued [$id]: ${goal.take(100)} (${steps.size} steps)")
        launch(app, wf)
        return wf
    }

    private fun launch(c: Context, wf: BrowserWorkflowLogic.Workflow) {
        val app = c.applicationContext
        if (jobs[wf.id]?.isActive == true) return
        jobs[wf.id] = scope.launch { execute(app, wf) }
    }

    fun pause(c: Context, target: String): String {
        val wf = find(c, target) ?: return "Koi browser workflow nahi mila."
        jobs[wf.id]?.cancel(); jobs.remove(wf.id)
        updateBlocking(c, wf.id, "paused")
        BrowserSessionStore.update(c, wf.tabId, status = "paused", checkpoint = "Paused at step ${wf.index + 1}/${wf.steps.size}: ${wf.goal.take(140)}")
        return "Workflow ${wf.id} pause (${wf.index}/${wf.steps.size} steps)."
    }

    suspend fun resume(c: Context, target: String): String {
        val app = c.applicationContext
        val wf = find(app, target) ?: return "Koi browser workflow nahi mila."
        BrowserDomController.hide(app, wf.tabId)
        val next = update(app, wf.id) { it.copy(status = "queued") } ?: return "Workflow resume nahi ho paya."
        launch(app, next)
        return "Workflow ${wf.id} wapas shuru (step ${next.index + 1}/${next.steps.size})."
    }

    fun cancel(c: Context, target: String): String {
        val wf = find(c, target) ?: return "Koi browser workflow nahi mila."
        jobs[wf.id]?.cancel(); jobs.remove(wf.id)
        updateBlocking(c, wf.id, "cancelled")
        BrowserSessionStore.update(c, wf.tabId, status = "cancelled")
        return "Workflow ${wf.id} cancel kar diya."
    }

    fun status(c: Context, target: String = ""): String {
        val rows = all(c)
        if (target.isNotBlank()) return find(c, target)?.let { BrowserWorkflowLogic.summary(it) } ?: "Workflow '$target' nahi mila."
        if (rows.isEmpty()) return "Koi multi-step browser workflow nahi hai. Bolo: 'workflow <goal> @https://...'"
        return rows.take(6).joinToString("\n") { BrowserWorkflowLogic.summary(it) }
    }

    private fun updateBlocking(c: Context, id: String, status: String) {
        synchronized(this) {
            val cur = all(c).firstOrNull { it.id == id } ?: return@synchronized
            save(c, listOf(cur.copy(status = status, updatedAt = System.currentTimeMillis())) + all(c).filter { it.id != id })
        }
    }

    private suspend fun execute(app: Context, initial: BrowserWorkflowLogic.Workflow) {
        var wf = update(app, initial.id) { it.copy(status = "running") } ?: return
        BrowserDomController.bind(app)
        AgentApprovals.progress(app, "Marcus multi-step browser", "${wf.goal.take(70)} · ${wf.steps.size} steps")
        val pages = mutableListOf<BrowserResearch.Page>()
        while (wf.index < wf.steps.size) {
            if (AgentApprovals.stopRequested) {
                update(app, wf.id) { it.copy(status = "paused") }
                AgentApprovals.clearProgress(app)
                return
            }
            val step = wf.steps[wf.index]
            val out = runStep(app, wf, step, pages)
            val hit = BrowserHandoff.detect(out)
            if (hit != null) {
                BrowserDomController.show(app, wf.tabId)
                update(app, wf.id) { it.copy(status = "waiting_user", log = (it.log + "[handoff] ${hit.evidence}").take(40)) }
                BrowserSessionStore.update(app, wf.tabId, status = "waiting_user",
                    checkpoint = "Step ${wf.index + 1}/${wf.steps.size}: ${wf.goal.take(160)}", note = hit.render())
                AgentApprovals.result(app, "Multi-step workflow ruk gaya", hit.render() + " Bolo 'workflow resume'.")
                return
            }
            wf = update(app, wf.id) { BrowserWorkflowLogic.next(it, out, System.currentTimeMillis()) } ?: return
            AgentApprovals.progress(app, "Marcus multi-step browser", "${wf.goal.take(50)} · step ${wf.index}/${wf.steps.size}")
            BrowserSessionStore.update(app, wf.tabId,
                checkpoint = "Step ${wf.index}/${wf.steps.size} done for: ${wf.goal.take(140)}",
                lastUrl = BrowserDomController.currentUrl(wf.tabId))
        }
        val brief = if (pages.isNotEmpty()) BrowserResearch.brief(wf.goal, pages).draft
        else wf.log.takeLast(4).joinToString("\n")
        update(app, wf.id) { it.copy(status = "done", brief = brief) }
        BrowserSessionStore.update(app, wf.tabId, status = "done", brief = brief)
        AgentApprovals.result(app, "Multi-step workflow done · ${wf.goal.take(40)}", brief.take(300))
        MarcusLogStore.append("Browser workflow done [${wf.id}]: ${brief.take(120)}")
        AgentApprovals.clearProgress(app)
    }

    private suspend fun runStep(
        app: Context,
        wf: BrowserWorkflowLogic.Workflow,
        step: BrowserWorkflowLogic.Step,
        pages: MutableList<BrowserResearch.Page>
    ): String {
        val v = step.value
        return when (step.action) {
            "open" -> {
                val url = BrowserBrowserUrl.fix(v)
                BrowserDomController.openTaskTab(app, wf.tabId, url)
            }
            "wait" -> BrowserDomController.waitFor(app, v.toIntOrNull()?.coerceIn(200, 15_000) ?: 3000, "", wf.tabId)
            "click" -> {
                val out = BrowserDomController.click(app, -1, "", v.ifBlank { step.label }, step.label.ifBlank { v }, wf.tabId)
                out + " | " + BrowserDomController.pageText(app, 1500, wf.tabId).take(300)
            }
            "fill" -> BrowserDomController.fill(app, -1, "", v, wf.tabId)
            "find" -> BrowserDomController.find(app, v, wf.tabId)
            "extract" -> BrowserDomController.extract(app, v.ifBlank { "links" }, wf.tabId).take(1200)
            "verify" -> {
                val txt = BrowserDomController.pageText(app, 4000, wf.tabId)
                if (txt.contains("Refused") || txt.contains("ready nahi")) "Verify failed: $txt"
                else {
                    val url = BrowserDomController.currentUrl(wf.tabId)
                    val title = txt.lines().firstOrNull { it.startsWith("Title: ") }?.removePrefix("Title: ").orEmpty()
                    pages.add(BrowserResearch.Page(url, title, txt.substringAfter("Text:\n", txt)))
                    "Verified ${url.take(90)} (${txt.length} chars)"
                }
            }
            "done" -> "Workflow complete: ${v.ifBlank { wf.goal }.take(120)}"
            else -> {
                val txt = BrowserDomController.pageText(app, v.toIntOrNull()?.coerceIn(500, 16_000) ?: 6000, wf.tabId)
                val url = BrowserDomController.currentUrl(wf.tabId)
                val title = txt.lines().firstOrNull { it.startsWith("Title: ") }?.removePrefix("Title: ").orEmpty()
                pages.add(BrowserResearch.Page(url, title, txt.substringAfter("Text:\n", txt)))
                txt.take(400)
            }
        }
    }
}

private object BrowserBrowserUrl {
    fun fix(raw: String): String {
        val t = raw.trim()
        return when {
            t.startsWith("https://") -> t
            t.startsWith("http://") -> t.replaceFirst("http://", "https://")
            else -> "https://$t"
        }
    }
}
