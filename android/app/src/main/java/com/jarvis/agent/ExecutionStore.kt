package com.jarvis.agent

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandActionReceipt
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import com.jarvis.agent.service.MarcusReplyStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

data class ExecutionEvent(
    val title: String,
    val detail: String,
    val at: Long,
    val tone: CommandState? = null
)

data class WorkbenchEntry(
    val id: String,
    val prompt: String,
    val mode: AutonomyMode,
    val source: String,
    val createdAt: Long,
    val events: List<ExecutionEvent>,
    val outcome: CommandOutcome? = null
)

/** Bounded chat/receipts, persisted to an app-private file so history survives restarts. */
object ExecutionStore {
    private const val MAX_SESSION_ENTRIES = 100
    private const val HISTORY_FILE = "chat_history.json"
    private val sequence = AtomicLong()
    private val _entries = MutableStateFlow<List<WorkbenchEntry>>(emptyList())
    val entries: StateFlow<List<WorkbenchEntry>> = _entries
    @Volatile private var filesDir: File? = null
    @Volatile private var initialized = false
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "chat-history-io").apply { isDaemon = true }
    }

    /** Loads persisted history once. Safe to call from Activity and Services. */
    fun init(context: Context) {
        synchronized(this) {
            if (initialized) return
            initialized = true
            filesDir = context.applicationContext.filesDir
            runCatching { loadLocked() }
        }
    }

    private fun loadLocked() {
        val file = File(filesDir ?: return, HISTORY_FILE)
        if (!file.exists()) return
        val text = file.readText()
        if (text.isBlank()) return
        val rows = parseHistory(text)
        if (rows.isNotEmpty()) {
            _entries.value = rows.take(MAX_SESSION_ENTRIES)
            val maxSeq = rows.mapNotNull { it.id.removePrefix("session-").toIntOrNull() }.maxOrNull() ?: 0
            sequence.set(maxSeq.toLong())
        }
    }

    private fun persist() {
        val dir = filesDir ?: return
        val snapshot = _entries.value
        io.execute {
            runCatching { File(dir, HISTORY_FILE).writeText(serializeHistory(snapshot)) }
        }
    }

    private fun serializeHistory(rows: List<WorkbenchEntry>): String {
        val array = JSONArray()
        for (row in rows) {
            val events = JSONArray()
            for (e in row.events) {
                events.put(
                    JSONObject()
                        .put("title", e.title).put("detail", e.detail).put("at", e.at)
                        .put("tone", e.tone?.name ?: "")
                )
            }
            val obj = JSONObject()
                .put("id", row.id).put("prompt", row.prompt).put("mode", row.mode.name)
                .put("source", row.source).put("createdAt", row.createdAt).put("events", events)
            row.outcome?.let { o ->
                val receipts = JSONArray()
                for (r in o.actionReceipts) {
                    receipts.put(
                        JSONObject()
                            .put("label", r.label).put("type", r.type).put("status", r.status)
                            .put("detail", r.detail).put("source", r.source).put("reviewDetail", r.reviewDetail)
                    )
                }
                obj.put(
                    "outcome", JSONObject()
                        .put("message", o.message).put("state", o.state.name)
                        .put("name", o.profile.name).put("callSign", o.profile.callSign)
                        .put("title", o.profile.title).put("language", o.profile.language)
                        .put("commandId", o.commandId).put("actionReceipts", receipts)
                        .put("verification", o.verification).put("modelError", o.modelError)
                )
            }
            array.put(obj)
        }
        return array.toString()
    }

    private fun parseHistory(text: String): List<WorkbenchEntry> {
        val array = JSONArray(text)
        val rows = mutableListOf<WorkbenchEntry>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            if (id.isBlank()) continue
            val eventsArray = obj.optJSONArray("events") ?: JSONArray()
            val events = mutableListOf<ExecutionEvent>()
            for (j in 0 until eventsArray.length()) {
                val ev = eventsArray.optJSONObject(j) ?: continue
                val toneName = ev.optString("tone")
                events += ExecutionEvent(
                    title = ev.optString("title"),
                    detail = ev.optString("detail"),
                    at = ev.optLong("at", 0L),
                    tone = runCatching {
                        if (toneName.isBlank()) null else CommandState.valueOf(toneName)
                    }.getOrNull()
                )
            }
            val outcome = obj.optJSONObject("outcome")?.let { o ->
                val receiptsArray = o.optJSONArray("actionReceipts") ?: JSONArray()
                val receipts = mutableListOf<CommandActionReceipt>()
                for (k in 0 until receiptsArray.length()) {
                    val r = receiptsArray.optJSONObject(k) ?: continue
                    receipts += CommandActionReceipt(
                        label = r.optString("label"),
                        type = r.optString("type"),
                        status = r.optString("status"),
                        detail = r.optString("detail"),
                        source = r.optString("source"),
                        reviewDetail = r.optString("reviewDetail")
                    )
                }
                CommandOutcome(
                    message = o.optString("message"),
                    state = runCatching { CommandState.valueOf(o.optString("state", "ERROR")) }
                        .getOrDefault(CommandState.ERROR),
                    profile = OperatorProfile.sanitized(
                        OperatorProfile(
                            name = o.optString("name", "Operator"),
                            callSign = o.optString("callSign"),
                            title = o.optString("title", "Personal assistant"),
                            language = o.optString("language", "en-IN")
                        )
                    ),
                    commandId = o.optString("commandId"),
                    actionReceipts = receipts,
                    verification = o.optString("verification"),
                    modelError = o.optString("modelError")
                )
            }
            rows += WorkbenchEntry(
                id = id,
                prompt = obj.optString("prompt"),
                mode = runCatching { AutonomyMode.valueOf(obj.optString("mode", "AUTO")) }
                    .getOrDefault(AutonomyMode.AUTO),
                source = obj.optString("source", "Text"),
                createdAt = obj.optLong("createdAt", 0L),
                events = events,
                outcome = outcome
            )
        }
        return rows
    }

    fun begin(prompt: String, mode: AutonomyMode, source: String): String {
        val id = "session-${sequence.incrementAndGet()}"
        val now = System.currentTimeMillis()
        val entry = WorkbenchEntry(
            id = id,
            prompt = prompt,
            mode = mode,
            source = source,
            createdAt = now,
            events = listOf(ExecutionEvent("Request captured", "$source · ${mode.label} mode · session only", now))
        )
        synchronized(this) { _entries.update { (listOf(entry) + it).take(MAX_SESSION_ENTRIES) } }
        persist()
        return id
    }

    /** Starts a fresh conversation (chat “New chat” action) and clears persisted history. */
    fun clear() {
        synchronized(this) { _entries.update { emptyList() } }
        persist()
    }

    /** Background ka chhota apne-aap update — sirf Marcus ka bubble, user bubble nahi. */
    fun note(message: String, source: String = "Background") {
        val now = System.currentTimeMillis()
        val id = "session-${sequence.incrementAndGet()}"
        val entry = WorkbenchEntry(
            id = id,
            prompt = "",
            mode = AutonomyMode.AUTO,
            source = source,
            createdAt = now,
            events = listOf(ExecutionEvent(source, message, now, CommandState.BRAIN_ANSWER)),
            outcome = CommandOutcome(
                message = message,
                state = CommandState.BRAIN_ANSWER,
                profile = OperatorProfile()
            )
        )
        synchronized(this) { _entries.update { (listOf(entry) + it).take(MAX_SESSION_ENTRIES) } }
        persist()
    }

    /** Drops [id] and every newer entry (edit-a-prompt flow). List is newest-first. */
    fun truncateFrom(id: String) {
        synchronized(this) {
            _entries.update { rows ->
                val index = rows.indexOfFirst { it.id == id }
                if (index < 0) rows else rows.drop(index + 1)
            }
        }
        persist()
    }

    fun event(id: String, title: String, detail: String, tone: CommandState? = null) {
        append(id, ExecutionEvent(title, detail, System.currentTimeMillis(), tone))
    }

    fun complete(id: String, outcome: CommandOutcome) {
        val event = ExecutionEvent(outcome.statusLabel, outcome.message, System.currentTimeMillis(), outcome.state)
        synchronized(this) {
            _entries.update { rows ->
                rows.map { row ->
                    if (row.id == id) row.copy(events = row.events + event, outcome = outcome) else row
                }
            }
        }
        persist()
    }

    fun replaceOutcome(id: String, outcome: CommandOutcome, eventTitle: String) {
        val event = ExecutionEvent(eventTitle, outcome.message, System.currentTimeMillis(), outcome.state)
        synchronized(this) {
            _entries.update { rows ->
                rows.map { row ->
                    if (row.id == id) row.copy(events = row.events + event, outcome = outcome) else row
                }
            }
        }
        persist()
    }

    /**
     * Phone se aayi execution confirmation ko usi chat reply me badal deta hai,
     * taaki "Bss abhi krta hu sir…" ka jawab "Done boss" me badal jaye.
     */
    fun resolveCommandAck(commandId: String, completed: Boolean, actions: JSONArray): String? {
        val target = synchronized(this) {
            _entries.value.firstOrNull {
                it.outcome?.commandId == commandId && it.outcome.state == CommandState.QUEUED
            }
        } ?: return null
        val prior = target.outcome ?: return null
        val receipts = (0 until actions.length()).mapNotNull { index ->
            val action = actions.optJSONObject(index) ?: return@mapNotNull null
            CommandActionReceipt(
                label = MarcusReplyStyle.friendlyActionLabel(action),
                type = action.optString("type", ""),
                status = action.optString("status", if (completed) "done" else "failed"),
                detail = "",
                source = "android"
            )
        }
        val message = if (completed) MarcusReplyStyle.doneMessage(actions) else MarcusReplyStyle.failMessage(actions)
        val updated = prior.copy(
            message = message,
            state = if (completed) CommandState.COMPLETED else CommandState.FAILED,
            actionReceipts = receipts.ifEmpty { prior.actionReceipts }
        )
        replaceOutcome(target.id, updated, if (completed) "Ho gaya" else "Nahi chal paya")
        return message
    }

    private fun append(id: String, event: ExecutionEvent) {
        synchronized(this) {
            _entries.update { rows -> rows.map { row -> if (row.id == id) row.copy(events = row.events + event) else row } }
        }
        persist()
    }
}

/**
 * Plain-English status pill for a finished response.
 * The technical [CommandOutcome.statusLabel] is intentionally not shown to the
 * user any more; this mapping keeps the honest meaning (for example queued is
 * never presented as done) in everyday words.
 */
internal fun friendlyStatusLabel(state: CommandState): String = when (state) {
    CommandState.LOCAL_ANSWER -> "Jawab mil gaya"
    CommandState.LOCAL_EXECUTED -> "Ho gaya"
    CommandState.LOCAL_FAILED -> "Thoda issue aaya"
    CommandState.BRAIN_ANSWER -> "Jawab mil gaya"
    CommandState.QUEUED -> "Bhej diya · abhi kar raha hu"
    CommandState.APPROVAL -> "Approve ka intezaar"
    CommandState.CANCELLED -> "Cancel kar diya"
    CommandState.COMPLETED -> "Ho gaya"
    CommandState.FAILED -> "Nahi chal paya"
    CommandState.SANDBOX_SUCCEEDED -> "Ho gaya"
    CommandState.SANDBOX_FAILED -> "Nahi chal paya"
    CommandState.ERROR -> "Thoda issue aaya"
}

@Composable
fun outcomeColor(state: CommandState): Color = when (state) {
    CommandState.LOCAL_ANSWER, CommandState.BRAIN_ANSWER -> MarcusColors.current.accent
    CommandState.LOCAL_EXECUTED, CommandState.COMPLETED, CommandState.SANDBOX_SUCCEEDED -> MarcusColors.current.success
    CommandState.QUEUED, CommandState.APPROVAL -> MarcusColors.current.warning
    CommandState.CANCELLED -> MarcusColors.current.secondaryText
    CommandState.LOCAL_FAILED, CommandState.FAILED, CommandState.SANDBOX_FAILED, CommandState.ERROR -> MarcusColors.current.error
}
