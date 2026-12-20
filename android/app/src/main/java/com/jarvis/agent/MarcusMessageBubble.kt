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
                        .background(MarcusColors.current.accent)
                        .padding(horizontal = 15.dp, vertical = 11.dp),
                    color = MarcusColors.current.onAccent,
                    fontSize = 15.sp,
                    lineHeight = 22.sp
                )
                Text(
                    "${entry.source} · ${chatTime(entry.createdAt)}",
                    modifier = Modifier.padding(top = 4.dp, end = 3.dp),
                    color = MarcusColors.current.mutedText,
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
                    color = MarcusColors.current.secondaryText,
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
                    color = MarcusColors.current.mutedText,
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
            .background(MarcusColors.current.surface)
            .border(1.dp, MarcusColors.current.outline, shape)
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
                color = MarcusColors.current.accent
            )
        }
        Text(
            if (isActive) (entry.events.lastOrNull()?.detail ?: "Marcus is working…")
            else "No result has been recorded for this request yet.",
            color = if (isActive) MarcusColors.current.secondaryText else MarcusColors.current.warning,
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
                color = if (latestEvent.tone == CommandState.ERROR) MarcusColors.current.error else MarcusColors.current.warning,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
        }
        Text(outcome.message, color = MarcusColors.current.text, fontSize = 14.sp, lineHeight = 21.sp)
        if (outcome.modelError.isNotBlank()) {
            HorizontalDivider(color = MarcusColors.current.outline)
            Text(
                "MODEL DIAGNOSTIC · Sanitized Brain error",
                color = MarcusColors.current.warning,
                fontFamily = MarcusFonts.Mono,
                fontSize = 9.sp,
                lineHeight = 14.sp
            )
            Text(
                outcome.modelError,
                color = MarcusColors.current.warning,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
        }
        if (outcome.verification.isNotBlank()) {
            Text(
                outcome.verification,
                color = MarcusColors.current.accentSoft,
                fontFamily = MarcusFonts.Mono,
                fontSize = 9.sp,
                lineHeight = 14.sp
            )
        }
        ReceiptContent(outcome)
        ApprovalContent(entry, outcome, busy, onApprove, onCancel)
        if (isLatest && outcome.state != CommandState.SANDBOX_SUCCEEDED && outcome.state != CommandState.SANDBOX_FAILED) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = { onReplay(outcome) }) {
                    Text("Replay", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
                }
                TextButton(onClick = onStopVoice) {
                    Text("Stop voice", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun ReceiptContent(outcome: CommandOutcome) {
    if (outcome.actionReceipts.isEmpty()) return
    HorizontalDivider(color = MarcusColors.current.outline)
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        outcome.actionReceipts.forEach { receipt ->
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(receipt.label, color = MarcusColors.current.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                if (receipt.detail.isNotBlank()) {
                    Text(receipt.detail, color = MarcusColors.current.secondaryText, fontSize = 11.sp, lineHeight = 16.sp)
                }
                Text(
                    receipt.receiptStatusLabel,
                    color = when (receipt.status.lowercase()) {
                        "failed", "error", "blocked" -> MarcusColors.current.error
                        "done", "completed" -> MarcusColors.current.success
                        "cancelled", "skipped" -> MarcusColors.current.secondaryText
                        else -> MarcusColors.current.warning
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
            HorizontalDivider(color = MarcusColors.current.outline)
            Text(
                if (outcome.approvalReviewReady) {
                    "Review this request and every reported action. Approval releases the command; execution is not confirmed until a receipt returns."
                } else {
                    "Approval is disabled because action review details are missing. No command has been approved."
                },
                color = MarcusColors.current.warning,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HudButton(
                    "Approve",
                    { onApprove(entry) },
                    modifier = Modifier.weight(1f),
                    primary = true,
                    enabled = !busy && outcome.approvalReviewReady
                )
                HudButton("Cancel", { onCancel(entry) }, modifier = Modifier.weight(1f), enabled = !busy)
            }
        }
        CommandState.QUEUED -> {
            Text(
                "Queued is not completed. Cancellation works only while the Brain still reports this command as queued.",
                color = MarcusColors.current.secondaryText,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
            HudButton("Cancel command", { onCancel(entry) }, enabled = !busy)
        }
        else -> Unit
    }
}

private fun chatTime(at: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
