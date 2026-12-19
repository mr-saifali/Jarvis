package com.jarvis.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MarcusMessageBubble(
    entry: WorkbenchEntry,
    isLatest: Boolean,
    isActive: Boolean,
    busy: Boolean,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.align(Alignment.TopEnd).widthIn(max = maxWidth * 0.86f),
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    entry.prompt,
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp))
                        .background(HudColors.Champagne)
                        .padding(horizontal = 15.dp, vertical = 11.dp),
                    color = HudColors.Carbon,
                    fontSize = 15.sp,
                    lineHeight = 22.sp
                )
                Text(
                    "${entry.source} · ${chatTime(entry.createdAt)}",
                    modifier = Modifier.padding(top = 4.dp, end = 3.dp),
                    color = HudColors.Muted,
                    fontFamily = MarcusFonts.Mono,
                    fontSize = 9.sp
                )
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Column(
                modifier = Modifier.align(Alignment.TopStart).widthIn(max = maxWidth * 0.92f),
                horizontalAlignment = Alignment.Start
            ) {
                Text(
                    "Marcus",
                    modifier = Modifier.padding(bottom = 4.dp, start = 3.dp),
                    color = HudColors.Ash,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
                AgentBubble(
                    entry = entry,
                    isLatest = isLatest,
                    isActive = isActive,
                    busy = busy,
                    onApprove = onApprove,
                    onCancel = onCancel,
                    onReplay = onReplay,
                    onStopVoice = onStopVoice
                )
                Text(
                    chatTime(entry.events.lastOrNull()?.at ?: entry.createdAt),
                    modifier = Modifier.padding(top = 4.dp, start = 3.dp),
                    color = HudColors.Muted,
                    fontFamily = MarcusFonts.Mono,
                    fontSize = 9.sp
                )
            }
        }
    }
}

@Composable
private fun AgentBubble(
    entry: WorkbenchEntry,
    isLatest: Boolean,
    isActive: Boolean,
    busy: Boolean,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit
) {
    val outcome = entry.outcome
    val shape = RoundedCornerShape(18.dp, 18.dp, 18.dp, 4.dp)
    Column(
        modifier = Modifier
            .clip(shape)
            .background(HudColors.Graphite)
            .border(1.dp, HudColors.Hairline, shape)
            .padding(horizontal = 15.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        if (outcome == null) {
            PendingContent(entry, isActive)
        } else {
            OutcomeContent(
                entry = entry,
                outcome = outcome,
                isLatest = isLatest,
                isActive = isActive,
                busy = busy,
                onApprove = onApprove,
                onCancel = onCancel,
                onReplay = onReplay,
                onStopVoice = onStopVoice
            )
        }
    }
}

@Composable
private fun PendingContent(entry: WorkbenchEntry, isActive: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.Top) {
        if (isActive) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp).padding(top = 2.dp),
                strokeWidth = 2.dp,
                color = HudColors.Champagne
            )
        }
        Text(
            if (isActive) (entry.events.lastOrNull()?.detail ?: "Marcus is working…")
            else "No result has been recorded for this request yet.",
            color = if (isActive) HudColors.Ash else HudColors.Amber,
            fontSize = 13.sp,
            lineHeight = 19.sp
        )
    }
}

@Composable
private fun OutcomeContent(
    entry: WorkbenchEntry,
    outcome: CommandOutcome,
    isLatest: Boolean,
    isActive: Boolean,
    busy: Boolean,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit
) {
    val latestEvent = entry.events.lastOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(
            outcome.statusLabel,
            color = outcomeColor(outcome.state),
            fontFamily = MarcusFonts.Mono,
            fontSize = 9.sp,
            letterSpacing = 0.5.sp,
            lineHeight = 14.sp
        )
        if (latestEvent != null && latestEvent.title != outcome.statusLabel &&
            (isActive || latestEvent.tone == CommandState.ERROR)
        ) {
            Text(
                latestEvent.detail,
                color = if (latestEvent.tone == CommandState.ERROR) HudColors.Oxide else HudColors.Amber,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
        }
        Text(outcome.message, color = HudColors.Ivory, fontSize = 14.sp, lineHeight = 21.sp)
        if (outcome.verification.isNotBlank()) {
            Text(
                outcome.verification,
                color = HudColors.SoftBrass,
                fontFamily = MarcusFonts.Mono,
                fontSize = 9.sp,
                lineHeight = 14.sp
            )
        }
        ReceiptContent(outcome)
        ApprovalContent(entry, outcome, busy, onApprove, onCancel)
        if (isLatest) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = { onReplay(outcome) }) {
                    Text("Replay", color = HudColors.Ash, fontSize = 11.sp)
                }
                TextButton(onClick = onStopVoice) {
                    Text("Stop voice", color = HudColors.Ash, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun ReceiptContent(outcome: CommandOutcome) {
    if (outcome.actionReceipts.isEmpty()) return
    HorizontalDivider(color = HudColors.Hairline)
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        outcome.actionReceipts.forEach { receipt ->
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(receipt.label, color = HudColors.Ivory, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                if (receipt.detail.isNotBlank()) {
                    Text(receipt.detail, color = HudColors.Ash, fontSize = 11.sp, lineHeight = 16.sp)
                }
                Text(
                    receipt.receiptStatusLabel,
                    color = when (receipt.status.lowercase()) {
                        "failed", "error", "blocked" -> HudColors.Oxide
                        "done", "completed" -> HudColors.Sage
                        "cancelled", "skipped" -> HudColors.Ash
                        else -> HudColors.Amber
                    },
                    fontFamily = MarcusFonts.Mono,
                    fontSize = 8.sp,
                    lineHeight = 12.sp
                )
            }
        }
    }
}

@Composable
private fun ApprovalContent(
    entry: WorkbenchEntry,
    outcome: CommandOutcome,
    busy: Boolean,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit
) {
    if (outcome.commandId.isBlank()) return
    when (outcome.state) {
        CommandState.APPROVAL -> {
            HorizontalDivider(color = HudColors.Hairline)
            Text(
                "Review this request and its reported actions. Approval releases the command; execution is not confirmed until a receipt returns.",
                color = HudColors.Amber,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HudButton("Approve", { onApprove(entry) }, modifier = Modifier.weight(1f), primary = true, enabled = !busy)
                HudButton("Cancel", { onCancel(entry) }, modifier = Modifier.weight(1f), enabled = !busy)
            }
        }
        CommandState.QUEUED -> {
            Text(
                "Queued is not completed. Cancellation works only while the Brain still reports this command as queued.",
                color = HudColors.Ash,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
            HudButton("Cancel command", { onCancel(entry) }, enabled = !busy)
        }
        else -> Unit
    }
}

private fun chatTime(at: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
