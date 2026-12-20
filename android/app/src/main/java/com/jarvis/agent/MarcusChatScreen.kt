package com.jarvis.agent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.service.CommandOutcome
import kotlinx.coroutines.launch

/**
 * Chat-first home screen (v3 clean redesign).
 *
 * One clear hierarchy: slim top bar (avatar + status, Terminal / New chat /
 * Settings icon actions), messages, then a floating rounded composer with
 * mic and send icon buttons. No text-only buttons, no giant warning blocks —
 * sandbox state is a single slim strip and notices are dismissible banners.
 */
@Composable
fun MarcusChatScreen(
    entries: List<WorkbenchEntry>,
    commandText: String,
    onCommandTextChange: (String) -> Unit,
    sandboxMode: Boolean,
    sandboxReady: Boolean,
    sandboxStatusLabel: String,
    onSandboxModeChange: (Boolean) -> Unit,
    busy: Boolean,
    activeEntryId: String?,
    pairingPaused: Boolean,
    notice: String,
    onSubmit: (String) -> Unit,
    onVoice: () -> Unit,
    onOpenSettings: () -> Unit,
    onNewChat: () -> Unit,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = MarcusColors.current
    // ExecutionStore is newest-first; reverse its insertion order for chat.
    val messages = remember(entries) { entries.reversed() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val latest = messages.lastOrNull()
    val showScrollButton by remember(listState) {
        derivedStateOf { listState.canScrollForward }
    }

    LaunchedEffect(latest?.id, latest?.events?.size, messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(modifier = modifier.background(palette.background)) {
        ChatTopBar(
            pairingPaused = pairingPaused,
            sandboxMode = sandboxMode,
            sandboxReady = sandboxReady,
            busy = busy,
            onSandboxModeChange = onSandboxModeChange,
            onNewChat = onNewChat,
            onOpenSettings = onOpenSettings
        )

        if (sandboxMode) {
            SandboxStrip(
                ready = sandboxReady,
                statusLabel = sandboxStatusLabel,
                busy = busy,
                onExit = { onSandboxModeChange(false) }
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                EmptyChat(
                    sandboxMode = sandboxMode,
                    sandboxReady = sandboxReady,
                    busy = busy,
                    onSuggestion = onSubmit,
                    onOpenSettings = onOpenSettings
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(26.dp)
                ) {
                    items(items = messages, key = { it.id }) { entry ->
                        MarcusMessageBubble(
                            entry = entry,
                            isLatest = entry.id == latest?.id,
                            isActive = entry.id == activeEntryId,
                            busy = busy,
                            onApprove = onApprove,
                            onCancel = onCancel,
                            onReplay = onReplay,
                            onStopVoice = onStopVoice
                        )
                    }
                }
            }

            if (showScrollButton && messages.isNotEmpty()) {
                Box(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 16.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = palette.surface,
                        shadowElevation = 4.dp,
                        border = BorderStroke(1.dp, palette.outline)
                    ) {
                        IconButton(
                            onClick = {
                                scope.launch { listState.animateScrollToItem(messages.lastIndex) }
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowDown,
                                contentDescription = "Scroll to latest message",
                                tint = palette.text,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }

        if (notice.isNotBlank()) {
            NoticeBanner(
                text = notice,
                onDismiss = onDismissNotice,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        ChatComposer(
            value = commandText,
            onValueChange = onCommandTextChange,
            busy = busy,
            onSubmit = onSubmit,
            onVoice = onVoice,
            sandboxMode = sandboxMode,
            sandboxReady = sandboxReady
        )
    }
}

@Composable
private fun ChatTopBar(
    pairingPaused: Boolean,
    sandboxMode: Boolean,
    sandboxReady: Boolean,
    busy: Boolean,
    onSandboxModeChange: (Boolean) -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val palette = MarcusColors.current
    val statusText = when {
        sandboxMode && sandboxReady -> "Terminal · configured"
        sandboxMode -> "Terminal · not connected"
        pairingPaused -> "Setup needed"
        else -> "Ready"
    }
    val statusColor = when {
        sandboxMode && sandboxReady -> palette.success
        sandboxMode -> palette.warning
        pairingPaused -> palette.warning
        else -> palette.success
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MarcusMonogram(size = 34)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 8.dp)
                .tactileClickable(onClick = onOpenSettings),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                "Marcus",
                color = palette.text,
                fontSize = 17.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusDot(statusColor)
                Text(statusText, color = palette.secondaryText, fontSize = 12.sp, maxLines = 1)
            }
        }
        MarcusIconButton(
            icon = Icons.Filled.Terminal,
            contentDescription = if (sandboxMode) "Back to chat" else "Terminal mode",
            onClick = { onSandboxModeChange(!sandboxMode) },
            enabled = !busy,
            selected = sandboxMode
        )
        MarcusIconButton(
            icon = Icons.Filled.Add,
            contentDescription = "New chat",
            onClick = onNewChat,
            enabled = !busy
        )
        MarcusIconButton(
            icon = Icons.Filled.Settings,
            contentDescription = "Settings",
            onClick = onOpenSettings,
            enabled = !busy
        )
    }
    HorizontalDivider(color = palette.outline)
}

@Composable
private fun SandboxStrip(
    ready: Boolean,
    statusLabel: String,
    busy: Boolean,
    onExit: () -> Unit
) {
    val palette = MarcusColors.current
    Surface(color = palette.surfaceVariant) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Terminal,
                contentDescription = null,
                tint = palette.text,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(statusLabel, color = palette.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(
                    if (ready) {
                        "Fresh sandbox for every run · files do not persist between runs"
                    } else {
                        "Set up the sandbox provider on the Brain to run commands here"
                    },
                    color = palette.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 2
                )
            }
            IconButton(onClick = onExit, enabled = !busy, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Exit terminal mode",
                    tint = palette.secondaryText,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

@Composable
private fun NoticeBanner(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val palette = MarcusColors.current
    Surface(shape = RoundedCornerShape(14.dp), color = palette.surfaceVariant, modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = palette.warning,
                modifier = Modifier.size(18.dp).padding(top = 1.dp)
            )
            Text(
                text,
                modifier = Modifier.weight(1f),
                color = palette.text,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Dismiss",
                    tint = palette.secondaryText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

private data class Suggestion(val icon: ImageVector, val title: String, val subtitle: String, val prompt: String)

@Composable
private fun EmptyChat(
    sandboxMode: Boolean,
    sandboxReady: Boolean,
    busy: Boolean,
    onSuggestion: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val palette = MarcusColors.current
    val suggestions: List<Suggestion> = when {
        sandboxMode && !sandboxReady -> emptyList()
        sandboxMode -> listOf(
            Suggestion(Icons.Filled.Terminal, "pwd && ls -la", "List files in the sandbox", "pwd && ls -la"),
            Suggestion(Icons.Filled.Terminal, "find /tmp -maxdepth 2 -type f", "Find temporary files", "find /tmp -maxdepth 2 -type f"),
            Suggestion(Icons.Filled.Terminal, "curl -I https://example.com", "Check the example site", "curl -I https://example.com")
        )
        else -> listOf(
            Suggestion(Icons.Filled.AutoAwesome, "What can you do?", "See what Marcus can do for you", "What can you do?"),
            Suggestion(Icons.Filled.WbSunny, "Daily briefing", "Today's report from this phone", "Give me today's briefing"),
            Suggestion(Icons.Filled.Notifications, "Summarize my notifications", "Unread alerts from this phone", "Summarize my unread notifications"),
            Suggestion(Icons.Filled.Schedule, "Remind me every day at 8:00 AM", "Drink water", "Every day at 08:00 notify me to drink water")
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        MarcusMonogram(size = 56)
        Text(
            when {
                sandboxMode && !sandboxReady -> "Terminal is not connected"
                sandboxMode -> "Run a sandbox command"
                else -> "How can I help?"
            },
            modifier = Modifier.padding(top = 18.dp),
            color = palette.text,
            fontSize = 25.sp,
            lineHeight = 31.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            when {
                sandboxMode && !sandboxReady -> "Configure the sandbox provider on the Brain, then reopen Terminal. Commands cannot run yet."
                sandboxMode -> "Every run uses a fresh sandbox. Review and confirm each command before it runs."
                else -> "Ask a question, plan your day, or tell Marcus what to do on this phone."
            },
            modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
            color = palette.secondaryText,
            fontSize = 14.sp,
            lineHeight = 21.sp
        )

        if (sandboxMode && !sandboxReady) {
            SuggestionCard(
                icon = Icons.Filled.Settings,
                title = "Open Settings",
                subtitle = "Connections and pairing for this phone",
                enabled = !busy,
                onClick = onOpenSettings
            )
        } else {
            suggestions.forEach { suggestion ->
                SuggestionCard(
                    icon = suggestion.icon,
                    title = suggestion.title,
                    subtitle = suggestion.subtitle,
                    enabled = !busy,
                    onClick = { onSuggestion(suggestion.prompt) }
                )
            }
        }
    }
}

@Composable
private fun SuggestionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val palette = MarcusColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.outline),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clip(RoundedCornerShape(16.dp))
            .tactileClickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = palette.text, modifier = Modifier.size(20.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(title, color = palette.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                Text(subtitle, color = palette.secondaryText, fontSize = 12.sp, maxLines = 1)
            }
            Icon(
                imageVector = Icons.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = palette.mutedText,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    onSubmit: (String) -> Unit,
    onVoice: () -> Unit,
    sandboxMode: Boolean,
    sandboxReady: Boolean
) {
    val palette = MarcusColors.current
    val terminalBlocked = sandboxMode && !sandboxReady
    val canSend = !busy && value.isNotBlank() && !terminalBlocked

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = palette.surface,
            shadowElevation = 3.dp,
            border = BorderStroke(1.dp, palette.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                TextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    enabled = !busy && !terminalBlocked,
                    placeholder = {
                        Text(
                            when {
                                terminalBlocked -> "Terminal is not connected"
                                sandboxMode -> "Linux command… (for example: pwd && ls -la)"
                                else -> "Message Marcus…"
                            },
                            color = palette.mutedText,
                            fontSize = 15.sp
                        )
                    },
                    textStyle = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, color = palette.text),
                    maxLines = 5,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        cursorColor = palette.text,
                        focusedTextColor = palette.text,
                        unfocusedTextColor = palette.text,
                        disabledTextColor = palette.mutedText
                    ),
                    keyboardOptions = KeyboardOptions(
                        capitalization = if (sandboxMode) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = { if (canSend) onSubmit(value) }
                    )
                )

                when {
                    busy -> Box(
                        modifier = Modifier.size(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = palette.text
                        )
                    }
                    value.isBlank() && !sandboxMode -> MarcusIconButton(
                        icon = Icons.Filled.Mic,
                        contentDescription = "Voice input",
                        onClick = onVoice,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    else -> IconButton(
                        onClick = { onSubmit(value) },
                        enabled = canSend,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (canSend) palette.accent else palette.surfaceVariant)
                            .padding(bottom = 0.dp)
                    ) {
                        Icon(
                            imageVector = if (sandboxMode) Icons.Filled.Terminal else Icons.AutoMirrored.Filled.Send,
                            contentDescription = if (sandboxMode) "Run command" else "Send message",
                            tint = if (canSend) palette.onAccent else palette.mutedText,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
        Text(
            "Marcus can make mistakes. Review every action before approving it.",
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
            color = palette.mutedText,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
