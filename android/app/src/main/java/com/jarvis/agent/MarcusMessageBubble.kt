package com.jarvis.agent

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.service.CommandActionReceipt
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Conversation turn (v3 clean chat):
 * - user message: soft grey bubble on the right
 * - Marcus reply: plain text with a small avatar (no heavy card), a
 *   plain-English status pill, a compact action-receipt list, and quiet
 *   icon actions (copy / listen / stop voice) on the latest reply.
 */
@Composable
fun MarcusMessageBubble(
    entry: WorkbenchEntry,
    isLatest: Boolean,
    isActive: Boolean,
    busy: Boolean,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit,
    onRetry: (String) -> Unit
) {
    val palette = MarcusColors.current
    val density = LocalDensity.current
    val liftPx = with(density) { 16.dp.toPx() }
    val userEntrance = rememberEntranceAlpha("user-${entry.id}")
    Column(modifier = Modifier.fillMaxWidth()) {
        // User turn
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    this.alpha = userEntrance
                    translationY = (1f - userEntrance) * liftPx
                    scaleX = 0.97f + 0.03f * userEntrance
                    scaleY = 0.97f + 0.03f * userEntrance
                },
            horizontalAlignment = Alignment.End
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = palette.surfaceVariant,
                modifier = Modifier.widthIn(max = 320.dp)
            ) {
                Text(
                    entry.prompt,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    color = palette.text,
                    fontSize = 15.sp,
                    lineHeight = 22.sp
                )
            }
            Text(
                "${entry.source} · ${chatTime(entry.createdAt)}",
                modifier = Modifier.padding(top = 5.dp, end = 4.dp),
                color = palette.mutedText,
                fontSize = 11.sp
            )
        }

        // Marcus turn
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            MarcusMonogram(size = 30)
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Marcus",
                        color = palette.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        chatTime(entry.events.lastOrNull()?.at ?: entry.createdAt),
                        color = palette.mutedText,
                        fontSize = 11.sp
                    )
                }
                AssistantBody(
                    entry = entry,
                    isLatest = isLatest,
                    isActive = isActive,
                    busy = busy,
                    onApprove = onApprove,
                    onCancel = onCancel,
                    onReplay = onReplay,
                    onStopVoice = onStopVoice,
                    onRetry = onRetry
                )
            }
        }
    }
}

/**
 * One-shot entrance alpha for a message turn: fades/slides in when the turn
 * first composes (and again when a pending turn resolves into an outcome).
 */
@Composable
private fun rememberEntranceAlpha(key: Any?): Float {
    var shown by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) { shown = true }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "message-entrance"
    )
    return alpha
}

@Composable
private fun AssistantBody(
    entry: WorkbenchEntry,
    isLatest: Boolean,
    isActive: Boolean,
    busy: Boolean,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit,
    onRetry: (String) -> Unit
) {
    val outcome = entry.outcome
    val density = LocalDensity.current
    val liftPx = with(density) { 16.dp.toPx() }
    val entrance = rememberEntranceAlpha("${entry.id}:${outcome?.state?.name ?: "pending"}")
    val animatedModifier = Modifier.graphicsLayer {
        this.alpha = entrance
        translationY = (1f - entrance) * liftPx
        scaleX = 0.97f + 0.03f * entrance
        scaleY = 0.97f + 0.03f * entrance
    }
    if (outcome == null) {
        PendingContent(entry, isActive, animatedModifier)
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
            onStopVoice = onStopVoice,
            onRetry = onRetry,
            modifier = animatedModifier
        )
    }
}

@Composable
private fun PendingContent(entry: WorkbenchEntry, isActive: Boolean, modifier: Modifier = Modifier) {
    val palette = MarcusColors.current
    Row(
        modifier = modifier.padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isActive) {
            TypingDots()
            Text(
                entry.events.lastOrNull()?.detail ?: "Marcus is working…",
                color = palette.secondaryText,
                fontSize = 14.sp,
                lineHeight = 20.sp
            )
        } else {
            Text(
                "No result has been recorded for this request yet.",
                color = palette.warning,
                fontSize = 14.sp,
                lineHeight = 20.sp
            )
        }
    }
}

@Composable
private fun TypingDots() {
    val palette = MarcusColors.current
    val transition = rememberInfiniteTransition(label = "typing")
    val alpha1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 480, delayMillis = 0),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot1"
    )
    val alpha2 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 480, delayMillis = 160),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot2"
    )
    val alpha3 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 480, delayMillis = 320),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dot3"
    )
    val bob1 by transition.animateFloat(
        initialValue = 0f,
        targetValue = -5f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 480, delayMillis = 0), repeatMode = RepeatMode.Reverse),
        label = "bob1"
    )
    val bob2 by transition.animateFloat(
        initialValue = 0f,
        targetValue = -5f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 480, delayMillis = 160), repeatMode = RepeatMode.Reverse),
        label = "bob2"
    )
    val bob3 by transition.animateFloat(
        initialValue = 0f,
        targetValue = -5f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 480, delayMillis = 320), repeatMode = RepeatMode.Reverse),
        label = "bob3"
    )
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(alpha1 to bob1, alpha2 to bob2, alpha3 to bob3).forEach { (alpha, bob) ->
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .graphicsLayer { translationY = bob }
                    .clip(CircleShape)
                    .background(palette.secondaryText.copy(alpha = alpha))
            )
        }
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
    onStopVoice: () -> Unit,
    onRetry: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = MarcusColors.current
    val latestEvent = entry.events.lastOrNull()
    Column(
        modifier = modifier.padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StatusPill(outcome.state)

        if (latestEvent != null && latestEvent.title != outcome.statusLabel &&
            (isActive || latestEvent.tone == CommandState.ERROR)
        ) {
            Text(
                latestEvent.detail,
                color = if (latestEvent.tone == CommandState.ERROR) palette.error else palette.warning,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        }

        SelectionContainer {
            Text(
                rememberAssistantReveal(outcome.message, isLatest, palette.surfaceVariant),
                color = palette.text,
                fontSize = 15.sp,
                lineHeight = 23.sp
            )
        }

        if (outcome.modelError.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.error.copy(alpha = 0.08f)
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        "Model was unavailable",
                        color = palette.error,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        outcome.modelError,
                        color = palette.secondaryText,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }

        if (outcome.verification.isNotBlank()) {
            Text(
                outcome.verification,
                color = palette.secondaryText,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        ReceiptContent(outcome)
        ApprovalContent(entry, outcome, busy, onApprove, onCancel)

        if (isLatest && outcome.state != CommandState.SANDBOX_SUCCEEDED && outcome.state != CommandState.SANDBOX_FAILED) {
            ReplyActions(outcome, entry.prompt, onReplay, onStopVoice, onRetry)
        }
    }
}

@Composable
private fun StatusPill(state: CommandState) {
    val palette = MarcusColors.current
    val (container, content) = when (state) {
        CommandState.LOCAL_ANSWER, CommandState.BRAIN_ANSWER ->
            palette.surfaceVariant to palette.secondaryText
        CommandState.LOCAL_EXECUTED, CommandState.COMPLETED, CommandState.SANDBOX_SUCCEEDED ->
            palette.success.copy(alpha = 0.14f) to palette.success
        CommandState.QUEUED, CommandState.APPROVAL ->
            palette.warning.copy(alpha = 0.14f) to palette.warning
        CommandState.CANCELLED -> palette.surfaceVariant to palette.mutedText
        CommandState.LOCAL_FAILED, CommandState.FAILED, CommandState.SANDBOX_FAILED, CommandState.ERROR ->
            palette.error.copy(alpha = 0.12f) to palette.error
    }
    val waiting = state == CommandState.QUEUED || state == CommandState.APPROVAL
    val pulseTransition = rememberInfiniteTransition(label = "status-pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 650), repeatMode = RepeatMode.Reverse),
        label = "status-pulse-dot"
    )
    Surface(shape = RoundedCornerShape(999.dp), color = container) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusDot(content.copy(alpha = if (waiting) pulseAlpha else 1f))
            Text(friendlyStatusLabel(state), color = content, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ReplyActions(
    outcome: CommandOutcome,
    prompt: String,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit,
    onRetry: (String) -> Unit
) {
    val showRetry = outcome.state == CommandState.ERROR ||
        outcome.state == CommandState.FAILED ||
        outcome.state == CommandState.LOCAL_FAILED ||
        outcome.state == CommandState.SANDBOX_FAILED
    val palette = MarcusColors.current
    val clipboard = LocalClipboardManager.current
    var copied by remember(outcome.message) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_600)
            copied = false
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (showRetry) {
            BubbleActionButton(
                icon = Icons.Filled.Refresh,
                description = "Retry request"
            ) { onRetry(prompt) }
        }
        BubbleActionButton(
            icon = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
            description = if (copied) "Copied" else "Copy response"
        ) {
            clipboard.setText(AnnotatedString(outcome.message))
            copied = true
        }
        BubbleActionButton(
            icon = Icons.Filled.VolumeUp,
            description = "Listen to response"
        ) { onReplay(outcome) }
        BubbleActionButton(
            icon = Icons.Filled.Stop,
            description = "Stop voice"
        ) { onStopVoice() }
        if (copied) {
            Text("Copied", color = palette.secondaryText, fontSize = 12.sp)
        }
    }
}

@Composable
private fun BubbleActionButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    val palette = MarcusColors.current
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = palette.secondaryText,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun ReceiptContent(outcome: CommandOutcome) {
    if (outcome.actionReceipts.isEmpty()) return
    val palette = MarcusColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, palette.outline, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Actions", color = palette.secondaryText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        outcome.actionReceipts.forEachIndexed { index, receipt ->
            if (index > 0) HorizontalDivider(color = palette.outline)
            ReceiptRow(receipt = receipt, index = index)
        }
    }
}

/** One reported action row; rows fade/slide in with a small stagger. */
@Composable
private fun ReceiptRow(receipt: CommandActionReceipt, index: Int) {
    val density = LocalDensity.current
    val liftPx = with(density) { 10.dp.toPx() }
    var shown by remember(index, receipt.label, receipt.status) { mutableStateOf(false) }
    LaunchedEffect(index, receipt.label, receipt.status) {
        delay(index * 90L)
        shown = true
    }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(durationMillis = 260),
        label = "receipt-entrance-$index"
    )
    Row(
        modifier = Modifier.graphicsLayer {
            this.alpha = alpha
            translationY = (1f - alpha) * liftPx
        },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        val palette = MarcusColors.current
        val (icon, tint) = receiptIcon(receipt.status)
        Icon(
            imageVector = icon,
            contentDescription = receipt.receiptStatusLabel,
            tint = tint,
            modifier = Modifier.size(19.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(receipt.label, color = palette.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (receipt.detail.isNotBlank()) {
                Text(receipt.detail, color = palette.secondaryText, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        Text(
            receipt.receiptStatusLabel,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun receiptIcon(status: String): Pair<ImageVector, Color> {
    val palette = MarcusColors.current
    return when (status.lowercase()) {
        "failed", "error", "blocked" -> Icons.Filled.Error to palette.error
        "done", "completed" -> Icons.Filled.CheckCircle to palette.success
        "cancelled", "skipped" -> Icons.Filled.Info to palette.mutedText
        else -> Icons.Filled.Warning to palette.warning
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
    val palette = MarcusColors.current
    when (outcome.state) {
        CommandState.APPROVAL -> {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (outcome.approvalReviewReady) {
                        "Review this request and every reported action. Approving releases the command; it is not done until a receipt confirms it."
                    } else {
                        "Approval is disabled because action review details are missing. Nothing has been approved."
                    },
                    color = palette.secondaryText,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MarcusPrimaryButton(
                        text = "Approve",
                        onClick = { onApprove(entry) },
                        modifier = Modifier.weight(1f),
                        enabled = !busy && outcome.approvalReviewReady
                    )
                    MarcusSecondaryButton(
                        text = "Cancel",
                        onClick = { onCancel(entry) },
                        modifier = Modifier.weight(1f),
                        enabled = !busy
                    )
                }
            }
        }
        CommandState.QUEUED -> {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Queued is not completed. You can cancel only while the Brain still reports this command as queued.",
                    color = palette.secondaryText,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
                MarcusSecondaryButton(
                    text = "Cancel command",
                    onClick = { onCancel(entry) },
                    enabled = !busy
                )
            }
        }
        else -> Unit
    }
}


/**
 * Lightweight markdown for Marcus replies: bold, italic, inline code,
 * fenced code blocks, headings and simple bullets. Unclosed markers stay
 * literal — reply text is styled, never invented or dropped.
 */
internal fun buildAssistantMarkdown(raw: String, codeBackground: Color): AnnotatedString {
    val builder = AnnotatedString.Builder()
    val codeBlockStyle = SpanStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 13.sp,
        background = codeBackground
    )
    var inFence = false
    var firstLine = true
    fun newLine() {
        if (!firstLine) builder.append("\n")
        firstLine = false
    }
    for (rawLine in raw.lines()) {
        val line = rawLine.trimEnd()
        if (line.trimStart().startsWith("```")) {
            inFence = !inFence
            continue
        }
        newLine()
        if (inFence) {
            builder.pushStyle(codeBlockStyle)
            builder.append(line)
            builder.pop()
            continue
        }
        val trimmedStart = line.trimStart()
        when {
            trimmedStart.startsWith("## ") -> {
                builder.pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp))
                builder.appendInlineMarkdown(trimmedStart.drop(3), codeBackground)
                builder.pop()
            }
            trimmedStart.startsWith("# ") -> {
                builder.pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp))
                builder.appendInlineMarkdown(trimmedStart.drop(2), codeBackground)
                builder.pop()
            }
            trimmedStart.startsWith("- ") || trimmedStart.startsWith("• ") -> {
                builder.append("•  ")
                builder.appendInlineMarkdown(trimmedStart.drop(2), codeBackground)
            }
            else -> builder.appendInlineMarkdown(line, codeBackground)
        }
    }
    return builder.toAnnotatedString()
}

private fun AnnotatedString.Builder.appendInlineMarkdown(text: String, codeBackground: Color) {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append("**")
                    i += 2
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append("`")
                    i++
                }
            }
            text[i] == '*' -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append("*")
                    i++
                }
            }
            else -> {
                var j = i + 1
                while (j < text.length && text[j] != '*' && text[j] != '`') j++
                append(text.substring(i, j))
                i = j
            }
        }
    }
}


/**
 * Streaming-style reveal for the newest reply: text grows in short ticks
 * (markdown re-parsed per tick, so partial markers resolve naturally).
 * Older turns and very long messages render in full immediately.
 */
@Composable
private fun rememberAssistantReveal(message: String, animate: Boolean, codeBackground: Color): AnnotatedString {
    if (!animate || message.length > 4000) {
        return buildAssistantMarkdown(message, codeBackground)
    }
    var shown by remember(message) { mutableIntStateOf(0) }
    LaunchedEffect(message) {
        shown = 0
        val step = (message.length / 55).coerceIn(4, 48)
        while (shown < message.length) {
            shown = (shown + step).coerceAtMost(message.length)
            delay(12)
        }
    }
    return buildAssistantMarkdown(message.take(shown), codeBackground)
}

private fun chatTime(at: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
