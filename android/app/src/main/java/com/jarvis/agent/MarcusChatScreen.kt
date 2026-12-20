package com.jarvis.agent

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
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
 * Ultra-clean chat home: the ONLY chrome is a smooth settings gear in the
 * top-right corner. Everything else — terminal mode, new chat, pairing,
 * island controls — lives behind that gear in Settings, so the first screen
 * reads like a normal agentic chatbot: messages, then a floating composer.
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
    notice: String,
    onSubmit: (String) -> Unit,
    onVoice: () -> Unit,
    onOpenSettings: () -> Unit,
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
    // Auto-scroll only while the user is anchored to the bottom. If they have
    // scrolled up to re-read history, new tokens must not yank them down.
    var stickToBottom by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.canScrollForward }.collect { canGoForward ->
            stickToBottom = !canGoForward
        }
    }

    LaunchedEffect(latest?.id, latest?.events?.size, messages.size) {
        if (messages.isNotEmpty() && stickToBottom) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(modifier = modifier.background(palette.background)) {
        MinimalTopBar(onOpenSettings = onOpenSettings)

        AnimatedVisibility(
            visible = sandboxMode,
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
        ) {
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
                        Box(modifier = Modifier.animateItem()) {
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

            androidx.compose.animation.AnimatedVisibility(
                visible = showScrollButton && messages.isNotEmpty(),
                enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.6f),
                exit = fadeOut(tween(130)) + scaleOut(tween(130), targetScale = 0.6f),
                modifier = Modifier.align(Alignment.BottomEnd)
            ) {
                Box(
                    modifier = Modifier.padding(end = 16.dp, bottom = 16.dp)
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

        AnimatedVisibility(
            visible = notice.isNotBlank(),
            enter = fadeIn(tween(200)) + expandVertically(tween(200)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(160))
        ) {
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
private fun MinimalTopBar(onOpenSettings: () -> Unit) {
    val palette = MarcusColors.current
    var gearTurns by remember { mutableStateOf(0) }
    val gearRotation by animateFloatAsState(
        targetValue = gearTurns * 180f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "gear-rotation"
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Intentionally empty: the home screen carries no other chrome.
        Spacer(Modifier.weight(1f))
        IconButton(
            onClick = {
                gearTurns++
                onOpenSettings()
            },
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = "Settings",
                tint = palette.text,
                modifier = Modifier
                    .size(24.dp)
                    .rotate(gearRotation)
            )
        }
    }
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

@Composable
private fun EmptyChat(
    sandboxMode: Boolean,
    sandboxReady: Boolean,
    onOpenSettings: () -> Unit
) {
    val palette = MarcusColors.current
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            MarcusMonogram(size = 48)
            Text(
                when {
                    sandboxMode && !sandboxReady -> "Terminal is not connected"
                    sandboxMode -> "Run a sandbox command"
                    else -> "How can I help?"
                },
                modifier = Modifier.padding(top = 20.dp),
                color = palette.text,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            if (sandboxMode && !sandboxReady) {
                Text(
                    "Configure the sandbox provider on the Brain, then turn Terminal mode on from Settings.",
                    modifier = Modifier.padding(top = 8.dp),
                    color = palette.secondaryText,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))
                MarcusSecondaryButton(text = "Open Settings", onClick = onOpenSettings)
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
            modifier = Modifier.fillMaxWidth().animateContentSize(tween(220))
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

                val sendContainer by animateColorAsState(
                    targetValue = if (canSend) palette.accent else palette.surfaceVariant,
                    animationSpec = tween(200),
                    label = "send-container"
                )
                AnimatedContent(
                    targetState = when {
                        busy -> "busy"
                        value.isBlank() && !sandboxMode -> "mic"
                        else -> "send"
                    },
                    transitionSpec = {
                        (fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.65f)) togetherWith
                            (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.65f))
                    },
                    label = "composer-action",
                    modifier = Modifier.padding(bottom = 2.dp)
                ) { action ->
                    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        when (action) {
                            "busy" -> CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.dp,
                                color = palette.text
                            )
                            "mic" -> MarcusIconButton(
                                icon = Icons.Filled.Mic,
                                contentDescription = "Voice input",
                                onClick = onVoice
                            )
                            else -> IconButton(
                                onClick = { onSubmit(value) },
                                enabled = canSend,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(sendContainer)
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
