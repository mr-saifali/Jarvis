package com.jarvis.agent.browser

import android.content.Context

/**
 * Chat/voice commands for Marcus's browser multi-task engine. Deterministic and
 * local (0 Brain tokens); always returns null when the line is not a browser
 * command so the normal Harness/Brain path stays untouched.
 */
object BrowserCommands {
    private val tasksListRx = Regex(
        """^(?:browser\s+)?(?:tasks|task\s+list|task\s+status|multi[\s-]?tasks?|background\s+browser\s+tasks?)(?:\s+(?:list|status|dekho|kaise))?$""",
        RegexOption.IGNORE_CASE
    )
    private val taskResultsRx = Regex(
        """^(?:browser\s+)?(?:task|tasks)\s+(?:results?|brief)\s+(.+)$""", RegexOption.IGNORE_CASE
    )
    private val taskPauseRx = Regex(
        """^(?:browser\s+)?(?:task|tasks)\s+(?:pause|rok\s+do|ruko)\s*(.*)$""", RegexOption.IGNORE_CASE
    )
    private val taskResumeRx = Regex(
        """^(?:browser\s+resume|browser\s+task\s+resume(?:\s+(.+))?|browser\s+wapas|browser\s+aage\s+badho)$""",
        RegexOption.IGNORE_CASE
    )
    private val taskCancelRx = Regex(
        """^(?:browser\s+)?(?:task|tasks)\s+(?:cancel|hatao|band)\s+(.+)$""", RegexOption.IGNORE_CASE
    )
    private val taskNewRx = Regex(
        """^(?:browser\s+)?(?:multi[\s-]?task|task)\s+(?:new|add|start|shuru|karo|banao|:)?\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val researchRx = Regex(
        """^(?:browser\s+)?research\s+(.+)$|^(?:research|compare|compare\s+karo)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val briefRx = Regex(
        """^(?:browser\s+)?(?:last\s+)?(?:brief|research\s+brief)(?:\s+dekho)?$""", RegexOption.IGNORE_CASE
    )
    private val visualRx = Regex(
        """^(?:browser\s+)?(?:visual|screenshot\s+check|layout\s+check|page\s+dekho\s+kaise)$""",
        RegexOption.IGNORE_CASE
    )
    private val sessionsRx = Regex(
        """^(?:browser\s+)?(?:sessions?|saved\s+sessions?|checkpoints?)(?:\s+(?:list|dekho))?$""",
        RegexOption.IGNORE_CASE
    )
    private val handoffRx = Regex(
        """^(?:browser\s+)?handoff(?:\s+(status|scan|show|dikhao|resume))?$""", RegexOption.IGNORE_CASE
    )

    suspend fun handle(c: Context, prompt: String): String? {
        val p = prompt.trim()
        if (Regex("""^(?:browser\s+)?(?:multi[\s-]?step(?:\s+task)?|workflow)\s+status(?:\s+(.+))?$""", RegexOption.IGNORE_CASE).matches(p)) {
            return BrowserWorkflowRunner.status(c, BrowserWorkflowLogic.statusRx.matchEntire(p)?.groupValues?.get(1).orEmpty())
        }
        Regex("""^(?:browser\s+)?(?:multi[\s-]?step|workflow)\s+(?:pause|rok\s+do)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE).matchEntire(p)?.let {
            return BrowserWorkflowRunner.pause(c, it.groupValues[1].orEmpty())
        }
        Regex("""^(?:browser\s+)?(?:multi[\s-]?step|workflow)\s+(?:resume|aage\s+badho)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE).matchEntire(p)?.let {
            return BrowserWorkflowRunner.resume(c, it.groupValues[1].orEmpty())
        }
        Regex("""^(?:browser\s+)?(?:multi[\s-]?step|workflow)\s+(?:results?|brief)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE).matchEntire(p)?.let {
            return BrowserWorkflowLogic.summary(BrowserWorkflowRunner.find(c, it.groupValues[1].orEmpty())
                ?: return "Koi workflow nahi mila.")
        }
        BrowserWorkflowLogic.startRx.matchEntire(p)?.let { m ->
            val line = m.groupValues[1].trim()
            val spec = BrowserTaskLogic.parseSpec(line) ?: return "Workflow ka goal ya https URL do."
            val wf = BrowserWorkflowRunner.start(c, spec.goal, BrowserWorkflowLogic.fromGoal(spec.goal, spec.urls))
            return "Multi-step browser workflow ${wf.id} shuru (${wf.steps.size} steps, har step ke baad verify): ${spec.goal.take(90)}. " +
                "'workflow status' se dekho."
        }
        if (tasksListRx.matches(p)) return BrowserTaskRunner.status(c)
        taskResultsRx.matchEntire(p)?.let { return BrowserTaskRunner.results(c, it.groupValues[1]) }
        taskPauseRx.matchEntire(p)?.let { m ->
            val id = m.groupValues[1].trim().ifBlank {
                BrowserTaskRunner.tasks(c).firstOrNull { BrowserTaskLogic.isActive(it) }?.id.orEmpty()
            }
            return if (id.isBlank()) "Koi active browser task nahi hai." else BrowserTaskRunner.pause(c, id)
        }
        taskResumeRx.matchEntire(p)?.let { m ->
            val id = m.groupValues[1].trim().ifBlank {
                BrowserTaskRunner.tasks(c).firstOrNull { it.status in setOf("paused", "waiting_user") }?.id
                    ?: BrowserSessionStore.pendingHandoff(c)?.tabId?.removePrefix("task-").orEmpty()
            }
            return BrowserTaskRunner.resume(c, id.ifBlank { "resume" })
        }
        taskCancelRx.matchEntire(p)?.let { return BrowserTaskRunner.cancel(c, it.groupValues[1]) }
        taskNewRx.matchEntire(p)?.let { m ->
            val spec = BrowserTaskLogic.parseSpec(m.groupValues[1]) ?: return "Task me goal ya https URL do."
            val t = BrowserTaskRunner.enqueue(c, spec)
            return "Background browser task ${t.id} shuru [${t.kind}] · tab ${t.tabId}: ${t.label}. " +
                "'browser tasks' se dekho; CAPTCHA/login aaye to khud screen pe aa kar bataunga."
        }
        researchRx.matchEntire(p)?.let { m ->
            val line = m.groupValues[1].ifBlank { m.groupValues[2] }.trim()
            val spec = BrowserTaskLogic.parseSpec(line, "research") ?: return "Research ka goal ya https URL do."
            if (spec.urls.isEmpty()) return "Research ke liye https URL do, jaise: research best laptop @https://example.com"
            return BrowserTaskRunner.researchNow(c, spec.goal, spec.urls)
        }
        if (briefRx.matches(p)) {
            val latest = BrowserSessionStore.sessions(c).firstOrNull { it.lastBrief.isNotBlank() }
            return latest?.lastBrief ?: "Abhi tak koi research brief save nahi hua."
        }
        if (visualRx.matches(p)) return BrowserDomController.visualReport(c)
        if (sessionsRx.matches(p)) return BrowserSessionStore.summary(c)
        handoffRx.matchEntire(p)?.let { m ->
            return when (m.groupValues[1].lowercase()) {
                "show", "dikhao" -> BrowserDomController.show(c)
                "resume" -> BrowserTaskRunner.resume(c, BrowserSessionStore.pendingHandoff(c)?.tabId?.removePrefix("task-").orEmpty())
                else -> {
                    val pending = BrowserSessionStore.pendingHandoff(c)
                    val scan = BrowserDomController.handoffScan(c, pending?.tabId.orEmpty())
                    (pending?.let { "Pending handoff: ${it.label} [${it.id}] · ${it.note}\n" } ?: "") + scan
                }
            }
        }
        return null
    }
}
