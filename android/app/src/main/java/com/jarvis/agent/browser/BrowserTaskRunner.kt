package com.jarvis.agent.browser

import android.content.Context
import com.jarvis.agent.agentic.AgentApprovals
import com.jarvis.agent.agentic.OnDeviceVault
import com.jarvis.agent.data.MarcusLogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Saif's browser multi-task engine: several independent background browser
 * tasks at once, each in its own dedicated hidden WebView tab with its own DOM
 * index, checkpoint, handoff state and result — screen stays free, cookies are
 * shared with the visible Jarvis Browser, ordinary orchestration uses 0 Brain
 * tokens. Advanced reasoning can be layered on explicitly via the Harness.
 */
object BrowserTaskLogic {
    data class TaskSpec(
        val kind: String,
        val label: String,
        val goal: String,
        val urls: List<String>
    )

    data class Task(
        val id: String,
        val kind: String,
        val label: String,
        val goal: String,
        val urls: List<String>,
        val tabId: String,
        val status: String,
        val result: String,
        val createdAt: Long,
        val updatedAt: Long
    )

    const val MAX_CONCURRENT = 3
    private const val MAX_TASKS = 12
    private val activeStatuses = setOf("queued", "running", "waiting_user")
    private val urlRx = Regex("""https://[^\s|@,;)]+""", RegexOption.IGNORE_CASE)
    private val kinds = setOf("research", "monitor", "collect", "navigate", "session")

    fun isActive(t: Task): Boolean = t.status in activeStatuses

    fun isActiveCount(tasks: List<Task>): Int = tasks.count { isActive(it) }

    fun normalizeKind(raw: String): String {
        val k = raw.trim().lowercase()
        return if (k in kinds) k else "research"
    }

    fun inferKind(goal: String): String {
        val l = goal.lowercase()
        return when {
            Regex("""\b(monitor|watch|track|price alert|change|updates?)\b|dekhte? raho|track karo""").containsMatchIn(l) -> "monitor"
            Regex("""\b(open|kholo|khol do|load)\b""").containsMatchIn(l) && urlRx.containsMatchIn(goal) -> "navigate"
            Regex("""\b(links|headings|tables|extract|collect|scrape|list all)\b|sab links|nikal""").containsMatchIn(l) -> "collect"
            else -> "research"
        }
    }

    /** Parse "@url", "| url", or bare https URLs out of a task line. */
    fun extractUrls(text: String): List<String> = urlRx.findAll(text)
        .map { it.value.trimEnd('.', ',', ')', ']') }
        .toList()
        .distinct()
        .take(4)

    fun parseSpec(input: String, explicitKind: String = ""): TaskSpec? {
        val clean = input.trim()
        if (clean.length < 3) return null
        val urls = extractUrls(clean)
        val goal = clean.replace(Regex("""[@|]\s*https?://\S+"""), "")
            .replace(urlRx, "").replace(Regex("""\s{2,}"""), " ").trim(' ', '|', ',', '-')
            .ifBlank { urls.firstOrNull() ?: clean }
        val kind = if (explicitKind.isNotBlank()) normalizeKind(explicitKind) else inferKind("$goal ${urls.joinToString(" ")}")
        val label = goal.take(70).ifBlank { urls.firstOrNull() ?: "browser task" }
        return TaskSpec(kind, label, goal.take(400), urls)
    }

    /** Which queued tasks may start right now without exceeding concurrency. */
    fun launchable(tasks: List<Task>, now: Long = System.currentTimeMillis()): List<Task> {
        val running = tasks.count { it.status == "running" }
        var slots = (MAX_CONCURRENT - running).coerceAtLeast(0)
        return tasks.filter { it.status == "queued" }.take(slots).map { it.copy(updatedAt = now) }
    }

    fun transition(
        tasks: List<Task>,
        id: String,
        status: String,
        now: Long = System.currentTimeMillis(),
        result: String? = null
    ): Pair<List<Task>, String> {
        val target = tasks.firstOrNull { it.id.equals(id, true) || it.label.contains(id, true) }
            ?: return tasks to "Browser task '$id' nahi mila. 'browser tasks' se list dekho."
        if (status !in setOf("queued", "running", "paused", "waiting_user", "done", "failed", "cancelled")) {
            return tasks to "Unknown status '$status'."
        }
        val next = tasks.map {
            if (it.id != target.id) it
            else it.copy(status = status, result = result ?: it.result, updatedAt = now)
        }
        return next to "Task ${target.id} (${target.label.take(50)}) → $status."
    }

    private val dateFmt = SimpleDateFormat("d MMM h:mm a", Locale.ENGLISH)

    fun summary(tasks: List<Task>): String {
        if (tasks.isEmpty()) return "Koi background browser task nahi hai. Bolo: 'browser task <goal> @https://...'"
        val running = tasks.count { it.status == "running" }
        val active = tasks.count { isActive(it) }
        return "Browser tasks (${tasks.size}; $active active, max $MAX_CONCURRENT parallel, $running running now):\n" +
            tasks.take(10).joinToString("\n") { t ->
                val whenText = runCatching { dateFmt.format(Date(t.updatedAt)) }.getOrDefault("")
                "- ${t.id} [${t.status}] (${t.kind}/${t.tabId}) ${t.label.take(64)}" +
                    if (whenText.isBlank()) "" else " · $whenText"
            }
    }
}

object BrowserTaskRunner {
    private const val PREFS = "marcus_browser_tasks"
    private const val KEY = "tasks"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val semaphore = Semaphore(BrowserTaskLogic.MAX_CONCURRENT)
    private val lock = Mutex()
    private val jobs = ConcurrentHashMap<String, Job>()
    private var started = false

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun tasks(c: Context): List<BrowserTaskLogic.Task> {
        val raw = OnDeviceVault.getString(c, KEY) ?: prefs(c).getString(KEY, "") ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<BrowserTaskLogic.Task>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val urls = mutableListOf<String>()
            val ua = o.optJSONArray("urls") ?: JSONArray()
            for (j in 0 until ua.length()) urls.add(ua.optString(j))
            out.add(
                BrowserTaskLogic.Task(
                    id = o.optString("id"),
                    kind = o.optString("kind").ifBlank { "research" },
                    label = o.optString("label"),
                    goal = o.optString("goal"),
                    urls = urls,
                    tabId = o.optString("tabId"),
                    status = o.optString("status").ifBlank { "paused" },
                    result = o.optString("result"),
                    createdAt = o.optLong("createdAt"),
                    updatedAt = o.optLong("updatedAt")
                )
            )
        }
        return out
    }

    private fun save(c: Context, rows: List<BrowserTaskLogic.Task>) {
        val arr = JSONArray()
        rows.take(12).forEach { t ->
            val ua = JSONArray(); t.urls.forEach { ua.put(it) }
            arr.put(
                JSONObject()
                    .put("id", t.id).put("kind", t.kind).put("label", t.label).put("goal", t.goal)
                    .put("urls", ua).put("tabId", t.tabId).put("status", t.status)
                    .put("result", t.result.take(6000)).put("createdAt", t.createdAt).put("updatedAt", t.updatedAt)
            )
        }
        val text = arr.toString()
        if (!OnDeviceVault.putString(c, KEY, text)) prefs(c).edit().putString(KEY, text).apply()
        else prefs(c).edit().remove(KEY).apply()
    }

    private suspend fun update(
        c: Context,
        id: String,
        status: String? = null,
        result: String? = null
    ): BrowserTaskLogic.Task? = lock.withLock {
        val all = tasks(c)
        val target = all.firstOrNull { it.id == id } ?: return@withLock null
        val next = target.copy(
            status = status ?: target.status,
            result = result ?: target.result,
            updatedAt = System.currentTimeMillis()
        )
        save(c, all.map { if (it.id == id) next else it })
        next
    }

    fun enqueue(c: Context, spec: BrowserTaskLogic.TaskSpec): BrowserTaskLogic.Task {
        val app = c.applicationContext
        val now = System.currentTimeMillis()
        val id = "bt_" + UUID.randomUUID().toString().take(8)
        val tabId = "task-$id"
        val task = BrowserTaskLogic.Task(
            id, spec.kind, spec.label, spec.goal, spec.urls, tabId,
            "queued", "", now, now
        )
        synchronized(this) {
            save(app, listOf(task) + tasks(app))
        }
        BrowserSessionStore.create(app, spec.label, spec.goal, spec.urls.firstOrNull().orEmpty(), tabId, now)
        MarcusLogStore.append("Browser multi-task queued [$id/${spec.kind}]: ${spec.label.take(100)}")
        launch(app, task)
        return task
    }

    /** Idempotent: re-schedules queued/paused-after-restart tasks when Marcus starts. */
    fun start(c: Context) {
        val app = c.applicationContext
        if (started) return
        started = true
        val all = tasks(app)
        for (t in all) {
            when (t.status) {
                "running", "queued" -> launch(app, t.copy(status = "queued"))
                "waiting_user" -> Unit // waiting for Saif to finish the visible handoff
            }
        }
    }

    private fun launch(c: Context, task: BrowserTaskLogic.Task) {
        val app = c.applicationContext
        updateBlocking(app, task.id, "queued")
        val existing = jobs[task.id]
        if (existing?.isActive == true) return
        jobs[task.id] = scope.launch {
            semaphore.acquire()
            try {
                runTask(app, task)
            } catch (e: Exception) {
                update(app, task.id, "failed", "Task error: ${e.message?.take(160)}")
                MarcusLogStore.append("Browser task ${task.id} failed: ${e.message?.take(120)}")
            } finally {
                semaphore.release()
                jobs.remove(task.id)
                pump(app)
            }
        }
    }

    private fun updateBlocking(c: Context, id: String, status: String) {
        synchronized(this) {
            val all = tasks(c)
            save(c, all.map { if (it.id == id) it.copy(status = status, updatedAt = System.currentTimeMillis()) else it })
        }
    }

    private fun pump(c: Context) {
        val app = c.applicationContext
        val queued = BrowserTaskLogic.launchable(tasks(app))
        queued.forEach { launch(app, it) }
    }

    fun pause(c: Context, id: String): String {
        val t = tasks(c).firstOrNull { it.id.equals(id, true) || it.label.contains(id, true) }
            ?: return "Browser task '$id' nahi mila."
        jobs[t.id]?.cancel()
        jobs.remove(t.id)
        updateBlocking(c, t.id, "paused")
        BrowserSessionStore.update(c, t.tabId, status = "paused", note = "Saif ne task pause kiya.")
        return "Task ${t.id} pause kar diya (${t.label.take(60)}). 'browser task resume ${t.id}' se chalega."
    }

    /** Resumes a paused task, or returns from a visible handoff to the background. */
    suspend fun resume(c: Context, id: String): String {
        val app = c.applicationContext
        val t = tasks(app).firstOrNull { it.id.equals(id, true) || it.label.contains(id, true) }
            ?: BrowserTaskLogic.Task(
                "bt_" + UUID.randomUUID().toString().take(8), "session", "Resumed session", id,
                emptyList(), "bg-1", "paused", "", System.currentTimeMillis(), System.currentTimeMillis()
            )
        BrowserDomController.hide(app)
        BrowserDomController.activateTab(t.tabId)
        update(app, t.id, "queued")
        BrowserSessionStore.update(app, t.tabId, status = "running", note = "Saif ne visible browser finish karke wapas background me bheja.")
        launch(app, t.copy(status = "queued"))
        return "Task ${t.id} wapas background me resume hua (tab ${t.tabId}). Page verify karke aage badhunga."
    }

    fun cancel(c: Context, id: String): String {
        val t = tasks(c).firstOrNull { it.id.equals(id, true) || it.label.contains(id, true) }
            ?: return "Browser task '$id' nahi mila."
        jobs[t.id]?.cancel()
        jobs.remove(t.id)
        updateBlocking(c, t.id, "cancelled")
        BrowserSessionStore.update(c, t.tabId, status = "cancelled", note = "Saif ne cancel kiya.")
        return "Task ${t.id} cancel kar diya."
    }

    fun results(c: Context, id: String): String {
        val t = tasks(c).firstOrNull { it.id.equals(id, true) || it.label.contains(id, true) }
            ?: return "Browser task '$id' nahi mila."
        val brief = BrowserSessionStore.find(c, t.tabId)?.lastBrief.orEmpty()
        return "Task ${t.id} [${t.status}] ${t.label}\n" +
            (t.result.take(4000).ifBlank { "Abhi koi result nahi hai." }) +
            if (brief.isNotBlank()) "\n\nBrief:\n${brief.take(4000)}" else ""
    }

    fun status(c: Context): String = BrowserTaskLogic.summary(tasks(c))

    /** Immediate deterministic multi-site brief on the current call (0 Brain tokens). */
    suspend fun researchNow(c: Context, goal: String, urls: List<String>): String {
        val app = c.applicationContext
        if (urls.isEmpty()) return "Padhne ke liye kam se kam ek https URL do."
        val cleanGoal = goal.trim().ifBlank { "Research" }
        val tabId = "task-research"
        val s = BrowserSessionStore.create(app, cleanGoal.take(70), cleanGoal, urls.first(), tabId)
        BrowserDomController.bind(app)
        return runCatching {
            val pages = mutableListOf<BrowserResearch.Page>()
            for (url in urls.take(4)) {
                BrowserDomController.openTaskTab(app, tabId, url)
                BrowserDomController.waitFor(app, 3500, "", tabId)
                val text = BrowserDomController.pageText(app, 6000, tabId)
                val dom = BrowserDomController.readDom(app, "", tabId)
                val hit = BrowserHandoff.detect("$dom\n$text")
                if (hit != null) {
                    BrowserDomController.show(app, tabId)
                    BrowserSessionStore.update(app, s.id, status = "waiting_user", lastUrl = url, note = hit.render())
                    return@runCatching hit.render() + " Bolo 'browser resume' jab finish kar lo."
                }
                val title = text.lines().firstOrNull { it.startsWith("Title: ") }?.removePrefix("Title: ").orEmpty()
                pages.add(BrowserResearch.Page(url, title, text.substringAfter("Text:\n", text)))
            }
            val b = BrowserResearch.brief(cleanGoal, pages)
            BrowserSessionStore.update(app, s.id, status = "done", brief = b.draft, lastUrl = urls.take(4).last())
            b.draft
        }.getOrElse { "Research fail: ${it.message?.take(160)}" }
    }

    private suspend fun handoffPause(app: Context, task: BrowserTaskLogic.Task, hit: BrowserHandoff.Hit): Boolean {
        BrowserDomController.show(app, task.tabId)
        val url = BrowserDomController.currentUrl(task.tabId)
        update(app, task.id, "waiting_user", hit.render())
        BrowserSessionStore.update(
            app, task.tabId, status = "waiting_user", lastUrl = url,
            checkpoint = "Paused at $url: ${task.goal.take(200)}",
            note = hit.render()
        )
        AgentApprovals.result(app, "Browser handoff · ${task.label.take(40)}", hit.render() + " Bolo 'browser resume' jab finish kar lo.")
        MarcusLogStore.append("Browser handoff [${task.id}]: ${hit.kind} at ${url.take(100)}")
        return true
    }

    private suspend fun runTask(app: Context, initial: BrowserTaskLogic.Task) {
        val task = update(app, initial.id, "running") ?: return
        BrowserDomController.bind(app)
        AgentApprovals.progress(app, "Browser multi-task", "${task.label.take(70)} · ${task.kind}")
        val urls = task.urls.ifEmpty {
            listOf("https://www.google.com/search?q=${android.net.Uri.encode(task.goal)}")
        }
        val pages = mutableListOf<BrowserResearch.Page>()
        val chunks = mutableListOf<String>()
        val collected = mutableListOf<String>()
        for (url in urls.take(4)) {
            val opened = BrowserDomController.openTaskTab(app, task.tabId, url)
            BrowserDomController.waitFor(app, 3500, "", task.tabId)
            val text = BrowserDomController.pageText(app, 6000, task.tabId)
            val dom = BrowserDomController.readDom(app, "", task.tabId)
            val hit = BrowserHandoff.detect("$dom\n$text")
            if (hit != null) {
                handoffPause(app, task, hit)
                return
            }
            val title = text.lines().firstOrNull { it.startsWith("Title: ") }?.removePrefix("Title: ").orEmpty()
            val body = text.substringAfter("Text:\n", text)
            val headings = if (task.kind == "research" || task.kind == "collect")
                BrowserDomController.extract(app, "headings", task.tabId).lines().map { it.trim() }.filter { it.isNotBlank() }.take(20)
            else emptyList()
            if (task.kind == "collect") {
                val links = BrowserDomController.extract(app, "links", task.tabId).take(1200)
                val tables = BrowserDomController.extract(app, "tables", task.tabId).take(600)
                collected.add("[$url]\nLinks:\n$links\nTables:\n$tables")
            }
            pages.add(BrowserResearch.Page(url, title, body, headings))
            chunks.add("[$url] ${body.take(600)}")
            BrowserSessionStore.update(app, task.tabId, lastUrl = url, checkpoint = "Read $url for: ${task.goal.take(160)}")
        }
        val result = when (task.kind) {
            "research" -> {
                val b = BrowserResearch.brief(task.goal, pages)
                BrowserSessionStore.update(app, task.tabId, status = "done", brief = b.draft,
                    checkpoint = "Research complete: ${task.goal.take(160)}")
                b.draft
            }
            "collect" -> collected.joinToString("\n\n").take(4000).ifBlank { "Koi links/tables nahi mile." }
            "monitor" -> "Baseline snapshot recorded for ${urls.firstOrNull()}: " + chunks.joinToString(" ").take(800) +
                " Ask 'browser task resume ${task.id}' later to compare a fresh snapshot."
            else -> chunks.joinToString("\n\n").take(3000).ifBlank { "Page opened: ${urls.firstOrNull()}" }
        }
        update(app, task.id, "done", result)
        BrowserSessionStore.update(app, task.tabId, status = "done", brief = result.take(6000))
        AgentApprovals.result(app, "Browser task done · ${task.label.take(40)}", result.take(300))
        MarcusLogStore.append("Browser task done [${task.id}]: ${result.take(120)}")
        pump(app)
    }
}
