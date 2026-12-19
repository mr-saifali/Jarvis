package com.jarvis.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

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

/** Session-only receipts. It never represents a persistent queue or a remote execution log. */
object ExecutionStore {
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
        synchronized(this) { _entries.update { (listOf(entry) + it).take(12) } }
        return id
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

@Composable
fun ExecutionWorkbench(
    entries: List<WorkbenchEntry>,
    modifier: Modifier = Modifier,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            LedgerSectionLabel("Execution workbench", "Receipts from this app session—not a remote history")
            HudBadge("${entries.size} local", HudColors.Ash)
        }
        if (entries.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HudColors.Recessed, RoundedCornerShape(14.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text("No requests in this session", color = HudColors.Ivory, fontWeight = FontWeight.Medium)
                Text("Submit a command to see its actual receipt. Thinking, tools, files and terminal output appear only when the system returns them.", color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        entries.forEachIndexed { index, entry ->
            WorkbenchRow(
                entry = entry,
                expanded = index == 0,
                onApprove = onApprove,
                onCancel = onCancel,
                onReplay = onReplay,
                onStopVoice = onStopVoice
            )
        }
    }
}

@Composable
private fun WorkbenchRow(
    entry: WorkbenchEntry,
    expanded: Boolean,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit
) {
    val outcome = entry.outcome
    val accent = outcome?.let { outcomeColor(it.state) } ?: HudColors.Champagne
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(HudColors.Graphite, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Box(modifier = Modifier.size(7.dp).padding(top = 5.dp).background(accent, CircleShape))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(entry.prompt, color = HudColors.Ivory, fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
                Text("${entry.mode.label} · ${entry.source} · ${formatTime(entry.createdAt)}", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Muted)
            }
            if (outcome != null) HudBadge(outcome.state.name.replace('_', ' '), accent)
        }
        if (!expanded) return@Column

        HorizontalDivider(color = HudColors.Hairline)
        entry.events.forEachIndexed { index, event ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(modifier = Modifier.size(6.dp).background(event.tone?.let { outcomeColor(it) } ?: HudColors.Muted, CircleShape))
                    if (index != entry.events.lastIndex) Box(modifier = Modifier.size(width = 1.dp, height = 24.dp).background(HudColors.Hairline))
                }
                Column(modifier = Modifier.weight(1f).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(event.title, fontFamily = MarcusFonts.Mono, fontSize = 10.sp, color = event.tone?.let { outcomeColor(it) } ?: HudColors.SoftBrass, modifier = Modifier.weight(1f))
                        Text(formatTime(event.at), fontFamily = MarcusFonts.Mono, fontSize = 8.sp, color = HudColors.Muted)
                    }
                    Text(event.detail, color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
        }

        if (outcome != null) {
            HorizontalDivider(color = HudColors.Hairline)
            Text("ARTIFACTS & ACTION RECEIPTS", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, letterSpacing = 0.8.sp, color = HudColors.Champagne)
            if (outcome.commandId.isNotBlank()) {
                Text("Command ID  ${outcome.commandId}", fontFamily = MarcusFonts.Mono, fontSize = 10.sp, color = HudColors.Ash)
            }
            if (outcome.verification.isNotBlank()) {
                Text(outcome.verification, fontFamily = MarcusFonts.Mono, fontSize = 10.sp, color = HudColors.SoftBrass)
            }
            if (outcome.actionReceipts.isEmpty()) {
                Text("No tool, file, or terminal artifact was returned for this request.", color = HudColors.Muted, fontSize = 11.sp, lineHeight = 16.sp)
            } else {
                outcome.actionReceipts.forEach { action ->
                    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(action.label, color = HudColors.Ivory, fontSize = 12.sp)
                        if (action.detail.isNotBlank()) {
                            Text(action.detail, color = HudColors.Ash, fontSize = 11.sp, lineHeight = 16.sp)
                        }
                        Text(
                            action.receiptStatusLabel,
                            fontFamily = MarcusFonts.Mono,
                            fontSize = 9.sp,
                            lineHeight = 14.sp,
                            color = when (action.status.lowercase()) {
                                "failed", "error", "blocked" -> HudColors.Oxide
                                "done", "completed" -> HudColors.Champagne
                                "cancelled", "skipped" -> HudColors.Ash
                                else -> HudColors.Amber
                            }
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HudButton("Replay voice", { onReplay(outcome) }, modifier = Modifier.weight(1f))
                HudButton("Stop voice", onStopVoice, modifier = Modifier.weight(1f))
            }
            if (outcome.state == CommandState.APPROVAL && outcome.commandId.isNotBlank()) {
                Text("Approval executes the reviewed command. A queued result still is not proof of completion.", color = HudColors.Amber, fontSize = 11.sp, lineHeight = 16.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudButton("Review & approve", { onApprove(entry) }, modifier = Modifier.weight(1f), primary = true)
                    HudButton("Cancel", { onCancel(entry) }, modifier = Modifier.weight(1f))
                }
            } else if (outcome.state == CommandState.QUEUED && outcome.commandId.isNotBlank()) {
                Text("Queued is not completed. Cancellation is available only while the Brain still reports this command as queued.", color = HudColors.Ash, fontSize = 11.sp, lineHeight = 16.sp)
                HudButton("Review cancellation", { onCancel(entry) }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
fun outcomeColor(state: CommandState) = when (state) {
    CommandState.LOCAL_ANSWER, CommandState.BRAIN_ANSWER -> HudColors.Champagne
    CommandState.LOCAL_EXECUTED, CommandState.COMPLETED -> HudColors.Sage
    CommandState.QUEUED, CommandState.APPROVAL -> HudColors.Amber
    CommandState.CANCELLED -> HudColors.Ash
    CommandState.LOCAL_FAILED, CommandState.FAILED, CommandState.ERROR -> HudColors.Oxide
}

private fun formatTime(at: Long): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(at))
