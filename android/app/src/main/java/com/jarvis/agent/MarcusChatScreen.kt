package com.jarvis.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.service.CommandOutcome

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
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    // ExecutionStore is newest-first; reverse its monotonic insertion order for chat.
    val messages = remember(entries) { entries.reversed() }
    val listState = rememberLazyListState()
    val latest = messages.lastOrNull()

    LaunchedEffect(latest?.id, latest?.events?.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(modifier = modifier.background(MarcusColors.current.background)) {
        ChatHeader(
            pairingPaused,
            onOpenSettings,
            sandboxMode,
            sandboxReady,
            sandboxStatusLabel,
            onSandboxModeChange,
            busy
        )
        HorizontalDivider(color = MarcusColors.current.outline)

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                EmptyChat(
                    onSuggestion = onSubmit,
                    sandboxMode = sandboxMode,
                    sandboxReady = sandboxReady
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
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
        }

        if (sandboxMode) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 72.dp)
                    .verticalScroll(rememberScrollState())
                    .background(MarcusColors.current.surfaceVariant)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    "TERMINAL · $sandboxStatusLabel",
                    color = MarcusColors.current.accent,
                    fontFamily = MarcusFonts.Mono,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    if (sandboxReady) {
                        "One-shot Linux commands with temporary guest files. Public internet is requested and deny rules are configured; live provider enforcement is not verified. Files do not persist between runs."
                    } else {
                        "Setup required / not connected. Configure the Brain provider and refresh this status before submitting a command. No persistent terminal, session, or files are provided."
                    },
                    color = MarcusColors.current.secondaryText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
        }
        if (notice.isNotBlank()) {
            Text(
                notice,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 64.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                color = MarcusColors.current.warning,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
        }
        HorizontalDivider(color = MarcusColors.current.outline)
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
private fun ChatHeader(
    pairingPaused: Boolean,
    onOpenSettings: () -> Unit,
    sandboxMode: Boolean,
    sandboxReady: Boolean,
    sandboxStatusLabel: String,
    onSandboxModeChange: (Boolean) -> Unit,
    busy: Boolean
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        val compact = maxWidth < 430.dp
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MarcusMonogram(size = 38)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Marcus",
                            color = MarcusColors.current.text,
                            fontFamily = MarcusFonts.Sans,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 20.sp
                        )
                        Text(
                            when {
                                sandboxMode -> sandboxStatusLabel
                                pairingPaused -> "Setup needed"
                                else -> "AI agent · Brain configured"
                            },
                            color = when {
                                sandboxMode && !sandboxReady -> MarcusColors.current.warning
                                sandboxMode -> MarcusColors.current.accent
                                pairingPaused -> MarcusColors.current.warning
                                else -> MarcusColors.current.secondaryText
                            },
                            fontSize = 11.sp
                        )
                    }
                }
                if (!compact) {
                    ChatHeaderActions(
                        sandboxMode = sandboxMode,
                        onSandboxModeChange = onSandboxModeChange,
                        onOpenSettings = onOpenSettings,
                        busy = busy,
                        expand = false
                    )
                }
            }
            if (compact) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChatHeaderActions(
                        sandboxMode = sandboxMode,
                        onSandboxModeChange = onSandboxModeChange,
                        onOpenSettings = onOpenSettings,
                        busy = busy,
                        expand = true
                    )
                }
            }
        }
    }
}

@Composable
private fun RowScope.ChatHeaderActions(
    sandboxMode: Boolean,
    onSandboxModeChange: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    busy: Boolean,
    expand: Boolean
) {
    TextButton(
        onClick = { onSandboxModeChange(!sandboxMode) },
        enabled = !busy,
        modifier = if (expand) Modifier.weight(1f) else Modifier,
        contentPadding = PaddingValues(horizontal = 4.dp)
    ) {
        Text(
            if (sandboxMode) "Chat" else "Terminal",
            color = MarcusColors.current.accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
    TextButton(
        onClick = onOpenSettings,
        enabled = !busy,
        modifier = if (expand) Modifier.weight(1f) else Modifier,
        contentPadding = PaddingValues(horizontal = 4.dp)
    ) {
        Text("Settings", color = MarcusColors.current.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun EmptyChat(
    onSuggestion: (String) -> Unit,
    sandboxMode: Boolean,
    sandboxReady: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        MarcusMonogram(size = 52)
        Text(
            when {
                sandboxMode && !sandboxReady -> "Terminal · Setup required"
                sandboxMode -> "One-shot external Linux"
                else -> "How can I help?"
            },
            modifier = Modifier.padding(top = 16.dp),
            color = MarcusColors.current.text,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            when {
                sandboxMode && !sandboxReady -> {
                    "Not connected. Configure the Brain sandbox provider and reopen Terminal to refresh setup. Commands cannot be submitted in this state."
                }
                sandboxMode -> {
                    "Review and confirm each command. Each run requests a fresh external VM; guest files do not persist. This is not an interactive session or a live internet/enforcement verification."
                }
                else -> "Ask a question, make a plan, or tell Marcus what to do."
            },
            modifier = Modifier.padding(top = 6.dp, bottom = 18.dp),
            color = MarcusColors.current.secondaryText,
            fontSize = 13.sp,
            lineHeight = 19.sp
        )
        val suggestions = if (sandboxMode && !sandboxReady) {
            emptyList<String>()
        } else if (sandboxMode) {
            listOf("pwd && ls -la", "find /tmp -maxdepth 2 -type f", "curl -I https://example.com")
        } else {
            listOf(
                "What can you do?",
                "Aaj ki briefing",
                "Every day at 08:00 notify me to drink water"
            )
        }
        suggestions.forEach { suggestion ->
            OutlinedButton(
                onClick = { onSuggestion(suggestion) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MarcusColors.current.accent)
            ) {
                Text(suggestion, fontSize = 12.sp)
            }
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
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        val compact = maxWidth < 380.dp
        if (compact) {
            Column {
                ChatComposerInput(
                    value = value,
                    onValueChange = onValueChange,
                    busy = busy,
                    onSubmit = onSubmit,
                    sandboxMode = sandboxMode,
                    sandboxReady = sandboxReady,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    ChatComposerActions(
                        value = value,
                        busy = busy,
                        onSubmit = onSubmit,
                        onVoice = onVoice,
                        sandboxMode = sandboxMode,
                        sandboxReady = sandboxReady,
                        compact = true
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                ChatComposerInput(
                    value = value,
                    onValueChange = onValueChange,
                    busy = busy,
                    onSubmit = onSubmit,
                    sandboxMode = sandboxMode,
                    sandboxReady = sandboxReady,
                    modifier = Modifier.weight(1f)
                )
                ChatComposerActions(
                    value = value,
                    busy = busy,
                    onSubmit = onSubmit,
                    onVoice = onVoice,
                    sandboxMode = sandboxMode,
                    sandboxReady = sandboxReady,
                    compact = false
                )
            }
        }
    }
}

@Composable
private fun ChatComposerInput(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    onSubmit: (String) -> Unit,
    sandboxMode: Boolean,
    sandboxReady: Boolean,
    modifier: Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = !busy && (!sandboxMode || sandboxReady),
        placeholder = {
            Text(
                when {
                    sandboxMode && !sandboxReady -> "Terminal setup required / not connected"
                    sandboxMode -> "Linux command… (for example: pwd && ls -la)"
                    else -> "Message Marcus…"
                },
                color = MarcusColors.current.secondaryText
            )
        },
        maxLines = 4,
        shape = RoundedCornerShape(20.dp),
        colors = MarcusFieldColors(),
        keyboardOptions = KeyboardOptions(
            capitalization = if (sandboxMode) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
            imeAction = ImeAction.Send
        ),
        keyboardActions = KeyboardActions(
            onSend = {
                if (!busy && value.isNotBlank() && (!sandboxMode || sandboxReady)) onSubmit(value)
            }
        )
    )
}

@Composable
private fun RowScope.ChatComposerActions(
    value: String,
    busy: Boolean,
    onSubmit: (String) -> Unit,
    onVoice: () -> Unit,
    sandboxMode: Boolean,
    sandboxReady: Boolean,
    compact: Boolean
) {
    if (compact) Spacer(modifier = Modifier.weight(1f))
    if (!sandboxMode) {
        OutlinedButton(
            onClick = onVoice,
            enabled = !busy,
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            contentPadding = PaddingValues(0.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MarcusColors.current.accent)
        ) {
            Text("Mic", fontFamily = MarcusFonts.Sans, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    Button(
        onClick = { onSubmit(value) },
        enabled = !busy && value.isNotBlank() && (!sandboxMode || sandboxReady),
        modifier = Modifier.height(48.dp),
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MarcusColors.current.accent,
            contentColor = MarcusColors.current.onAccent,
            disabledContainerColor = MarcusColors.current.surfaceVariant,
            disabledContentColor = MarcusColors.current.mutedText
        )
    ) {
        Text(
            when {
                sandboxMode && !sandboxReady -> "Setup required"
                sandboxMode -> "Run"
                else -> "Send"
            },
            fontWeight = FontWeight.SemiBold
        )
    }
}
