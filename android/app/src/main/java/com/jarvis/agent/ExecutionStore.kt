package com.jarvis.agent

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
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

/** Bounded session-only chat/receipts. This is not a persistent queue or remote execution log. */
object ExecutionStore {
    private const val MAX_SESSION_ENTRIES = 100
    private val sequence = AtomicLong()
    private val _entries = MutableStateFlow<List<WorkbenchEntry>>(emptyList())
    val entries: StateFlow<List<WorkbenchEntry>> = _entries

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
        return id
    }

    /** Starts a fresh conversation (chat “New chat” action). Session-only, like the entries themselves. */
    fun clear() {
        synchronized(this) { _entries.update { emptyList() } }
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
    }

    private fun append(id: String, event: ExecutionEvent) {
        synchronized(this) {
            _entries.update { rows -> rows.map { row -> if (row.id == id) row.copy(events = row.events + event) else row } }
        }
    }
}

/**
 * Plain-English status pill for a finished response.
 * The technical [CommandOutcome.statusLabel] is intentionally not shown to the
 * user any more; this mapping keeps the honest meaning (for example queued is
 * never presented as done) in everyday words.
 */
internal fun friendlyStatusLabel(state: CommandState): String = when (state) {
    CommandState.LOCAL_ANSWER -> "Answered on this phone"
    CommandState.LOCAL_EXECUTED -> "Done — ran on this phone"
    CommandState.LOCAL_FAILED -> "Needs attention"
    CommandState.BRAIN_ANSWER -> "Answered"
    CommandState.QUEUED -> "Queued — not done yet"
    CommandState.APPROVAL -> "Waiting for your approval"
    CommandState.CANCELLED -> "Cancelled"
    CommandState.COMPLETED -> "Done"
    CommandState.FAILED -> "Failed"
    CommandState.SANDBOX_SUCCEEDED -> "Sandbox finished"
    CommandState.SANDBOX_FAILED -> "Sandbox failed"
    CommandState.ERROR -> "Not confirmed"
}

@Composable
fun outcomeColor(state: CommandState): Color = when (state) {
    CommandState.LOCAL_ANSWER, CommandState.BRAIN_ANSWER -> MarcusColors.current.accent
    CommandState.LOCAL_EXECUTED, CommandState.COMPLETED, CommandState.SANDBOX_SUCCEEDED -> MarcusColors.current.success
    CommandState.QUEUED, CommandState.APPROVAL -> MarcusColors.current.warning
    CommandState.CANCELLED -> MarcusColors.current.secondaryText
    CommandState.LOCAL_FAILED, CommandState.FAILED, CommandState.SANDBOX_FAILED, CommandState.ERROR -> MarcusColors.current.error
}
