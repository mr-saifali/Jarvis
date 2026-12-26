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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.AttachFile
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.service.CommandOutcome
import java.util.Calendar
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

/**
 * Chat-first home screen (v3 clean redesign).
 *
 * Ultra-clean chat home: the ONLY chrome is a smooth settings gear in the
 * top-right corner. Everything else — new chat, pairing, island controls —
 * lives behind that gear in Settings, so the first screen reads like a
 * normal agentic chatbot: messages, then a floating composer. Code
 * execution is not a mode: when Marcus needs a shell, the Brain plans the
 * sandbox tool and it runs from chat after a one-tap approval.
 */
@Composable
fun MarcusChatScreen(
    entries: List<WorkbenchEntry>,
    commandText: String,
    onCommandTextChange: (String) -> Unit,
    busy: Boolean,
    activeEntryId: String?,
    notice: String,
    onSubmit: (String) -> Unit,
    onVoice: () -> Unit,
    onStopActive: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenBrowser: (String) -> Unit,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit,
    onDismissNotice: () -> Unit,
    queuedPrompt: String?,
    onCancelQueued: () -> Unit,
    onSubmitImage: (String, String) -> Unit,
    onEditPrompt: (WorkbenchEntry) -> Unit,
    entranceSeen: (String) -> Boolean,
    markEntranceSeen: (String) -> Unit,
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

    var openedAtBottom by remember { mutableStateOf(false) }
    LaunchedEffect(latest?.id, latest?.events?.size, messages.size) {
        if (messages.isNotEmpty() && stickToBottom) {
            if (!openedAtBottom) {
                // First frame: jump straight to the latest message instead of
                // animating down through the whole history.
                listState.scrollToItem(messages.lastIndex)
                openedAtBottom = true
            } else {
                listState.animateScrollToItem(messages.lastIndex)
            }
        }
    }

    val darkTheme = palette.background.luminance() < 0.5f
    val auroraLift by animateFloatAsState(
        targetValue = if (busy) 1.7f else 1f,
        animationSpec = tween(900),
        label = "aurora-lift"
    )
    Box(modifier = modifier.background(palette.background)) {
    AuroraBackdrop(dark = darkTheme, intensity = auroraLift)
    Column(modifier = Modifier.fillMaxSize()) {
        MinimalTopBar(
            onOpenBrowser = { onOpenBrowser("") },
            onOpenSettings = onOpenSettings
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                EmptyChat(onSuggestion = onCommandTextChange)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(26.dp)
                ) {
                    items(items = messages, key = { it.id }) { entry ->
                        Box(
                            modifier = Modifier.animateItem(
                                fadeInSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                placementSpec = spring(
                                    dampingRatio = 0.86f,
                                    stiffness = Spring.StiffnessMediumLow
                                ),
                                fadeOutSpec = spring(stiffness = Spring.StiffnessMedium)
                            )
                        ) {
                        MarcusMessageBubble(
                            entry = entry,
                            isLatest = entry.id == latest?.id,
                            isActive = entry.id == activeEntryId,
                            busy = busy,
                            onApprove = onApprove,
                            onCancel = onCancel,
                            onReplay = onReplay,
                            onStopVoice = onStopVoice,
                            onRetry = onSubmit,
                            onEditPrompt = onEditPrompt,
                            entranceSeen = entranceSeen,
                            markEntranceSeen = markEntranceSeen
                        )
                        }
                    }
                }
            }

            // Messages melt under the top bar instead of being cut off.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(18.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(palette.background, palette.background.copy(alpha = 0f))
                        )
                    )
            )

            androidx.compose.animation.AnimatedVisibility(
                visible = showScrollButton && messages.isNotEmpty(),
                enter = fadeIn(spring(stiffness = Spring.StiffnessMedium)) +
                    scaleIn(spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium), initialScale = 0.5f),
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
            enter = fadeIn(tween(220)) + expandVertically(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(tween(160)) + shrinkVertically(spring(stiffness = Spring.StiffnessMedium))
        ) {
            NoticeBanner(
                text = notice,
                onDismiss = onDismissNotice,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        if (queuedPrompt != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Queued: ${queuedPrompt.take(70)}",
                    color = palette.secondaryText,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onCancelQueued, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Remove queued message",
                        tint = palette.secondaryText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        ChatComposer(
            value = commandText,
            onValueChange = onCommandTextChange,
            busy = busy,
            onSubmit = onSubmit,
            onSubmitImage = onSubmitImage,
            onVoice = onVoice,
            onStopActive = onStopActive
        )
    }
    }
}

@Composable
private fun MinimalTopBar(
    onOpenBrowser: () -> Unit,
    onOpenSettings: () -> Unit
) {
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
        // Jarvis personal browser lives one tap away in the top bar.
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onOpenBrowser, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = Icons.Filled.Public,
                contentDescription = "Jarvis Browser",
                tint = palette.text,
                modifier = Modifier.size(24.dp)
            )
        }
        val gearInteraction = remember { MutableInteractionSource() }
        val gearPressed by gearInteraction.collectIsPressedAsState()
        val gearScale by animateFloatAsState(
            targetValue = if (gearPressed) 0.82f else 1f,
            animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
            label = "gear-press"
        )
        IconButton(
            onClick = {
                gearTurns++
                onOpenSettings()
            },
            interactionSource = gearInteraction,
            modifier = Modifier
                .size(48.dp)
                .graphicsLayer { scaleX = gearScale; scaleY = gearScale }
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
private fun EmptyChat(onSuggestion: (String) -> Unit) {
    val palette = MarcusColors.current
    val suggestions = remember {
        listOf("What can you do?", "Status report", "Turn on flashlight", "Open WhatsApp")
    }
    Box(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp)
        ) {
            Box(modifier = Modifier.staggerIn(0, fromScale = 0.6f)) { MarcusHaloAvatar(size = 56, working = false) }
            val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
            GradientText(
                when (hour) {
                    in 0..11 -> "Good morning"
                    in 12..16 -> "Good afternoon"
                    else -> "Good evening"
                },
                modifier = Modifier.padding(top = 18.dp).staggerIn(1),
                fontSize = 26.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Text(
                "Ask anything. I can answer, control this phone, or run tasks.",
                modifier = Modifier.padding(top = 8.dp).staggerIn(2),
                color = palette.secondaryText,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Column(
                modifier = Modifier.padding(top = 22.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val haptics = LocalHapticFeedback.current
                suggestions.forEachIndexed { index, suggestion ->
                    val chipInteraction = remember { MutableInteractionSource() }
                    val chipPressed by chipInteraction.collectIsPressedAsState()
                    val chipScale by animateFloatAsState(
                        targetValue = if (chipPressed) 0.94f else 1f,
                        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
                        label = "chip-press"
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.surfaceVariant,
                        modifier = Modifier
                            .staggerIn(3 + index)
                            .graphicsLayer { scaleX = chipScale; scaleY = chipScale }
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(
                                interactionSource = chipInteraction,
                                indication = androidx.compose.foundation.LocalIndication.current
                            ) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSuggestion(suggestion)
                            }
                    ) {
                        Text(
                            suggestion,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            color = palette.text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

private fun encodeImageDownscaled(
    context: android.content.Context,
    uri: Uri
): Pair<String, ImageBitmap>? {
    val resolver = context.contentResolver
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        ?: return null
    var sample = 1
    while (bounds.outWidth / sample > 1280 || bounds.outHeight / sample > 1280) sample *= 2
    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = resolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
        ?: return null
    val scaled = if (bitmap.width > 1280 || bitmap.height > 1280) {
        val ratio = minOf(1280f / bitmap.width, 1280f / bitmap.height)
        android.graphics.Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    } else {
        bitmap
    }
    val out = java.io.ByteArrayOutputStream()
    scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
    val b64 = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    return b64 to scaled.asImageBitmap()
}

@Composable
private fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    onSubmit: (String) -> Unit,
    onSubmitImage: (String, String) -> Unit,
    onVoice: () -> Unit,
    onStopActive: () -> Unit
) {
    val palette = MarcusColors.current
    val context = LocalContext.current
    val ioScope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var attachedBase64 by remember { mutableStateOf<String?>(null) }
    var attachedThumb by remember { mutableStateOf<ImageBitmap?>(null) }
    val canSend = (value.isNotBlank() || attachedBase64 != null) && (attachedBase64 == null || !busy)
    fun handleSubmit() {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val image = attachedBase64
        if (image != null) {
            if (!busy) {
                onSubmitImage(value, image)
                attachedBase64 = null
                attachedThumb = null
            }
        } else if (value.isNotBlank()) {
            onSubmit(value)
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !busy) {
            ioScope.launch(Dispatchers.IO) {
                val packed = runCatching { encodeImageDownscaled(context, uri) }.getOrNull()
                withContext(Dispatchers.Main) {
                    if (packed != null) {
                        attachedBase64 = packed.first
                        attachedThumb = packed.second
                    }
                }
            }
        }
    }
    val sendInteraction = remember { MutableInteractionSource() }
    val edgeAlpha by animateFloatAsState(
        targetValue = when {
            busy -> 1f
            value.isNotBlank() || attachedBase64 != null -> 0.55f
            else -> 0f
        },
        animationSpec = tween(450),
        label = "composer-edge"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        if (attachedThumb != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    bitmap = attachedThumb!!,
                    contentDescription = "Attached image",
                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))
                )
                Text(
                    "Image attached",
                    color = palette.secondaryText,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f).padding(start = 10.dp)
                )
                IconButton(
                    onClick = { attachedBase64 = null; attachedThumb = null },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Remove image",
                        tint = palette.secondaryText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = palette.surface,
            shadowElevation = 3.dp,
            border = BorderStroke(1.dp, palette.outline),
            modifier = Modifier
                .fillMaxWidth()
                .gradientEdge(active = edgeAlpha, corner = 28.dp)
                .animateContentSize(
                    spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
                )
        ) {
            Row(
                modifier = Modifier.padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                if (!busy) {
                    IconButton(
                        onClick = { imagePicker.launch("image/*") },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AttachFile,
                            contentDescription = "Attach image",
                            tint = palette.secondaryText,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
                TextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            "Message Marcus…",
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
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = { if (canSend) handleSubmit() }
                    )
                )

                val sendContainer by animateColorAsState(
                    targetValue = if (canSend) palette.accent else palette.surfaceVariant,
                    animationSpec = tween(200),
                    label = "send-container"
                )
                AnimatedContent(
                    targetState = when {
                        busy && value.isBlank() && attachedBase64 == null -> "busy"
                        value.isBlank() && attachedBase64 == null -> "mic"
                        else -> "send"
                    },
                    transitionSpec = {
                        // Springy morph between mic / send / stop, like iMessage.
                        (fadeIn(tween(140)) + scaleIn(spring(dampingRatio = 0.55f, stiffness = 520f), initialScale = 0.4f)) togetherWith
                            (fadeOut(tween(100)) + scaleOut(tween(120), targetScale = 0.4f))
                    },
                    label = "composer-action",
                    modifier = Modifier.padding(bottom = 2.dp)
                ) { action ->
                    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        when (action) {
                            "busy" -> IconButton(
                                onClick = onStopActive,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(palette.text)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Stop,
                                    contentDescription = "Stop current command",
                                    tint = palette.background,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            "mic" -> MarcusIconButton(
                                icon = Icons.Filled.Mic,
                                contentDescription = "Voice input",
                                onClick = onVoice
                            )
                            else -> {
                                val pressed by sendInteraction.collectIsPressedAsState()
                                val sendScale by animateFloatAsState(
                                    targetValue = if (pressed) 0.82f else 1f,
                                    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                                    label = "send-press"
                                )
                                IconButton(
                                    onClick = { handleSubmit() },
                                    enabled = canSend,
                                    interactionSource = sendInteraction,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .then(
                                            if (canSend) Modifier.background(brandButtonBrush())
                                            else Modifier.background(sendContainer)
                                        )
                                        .graphicsLayer { scaleX = sendScale; scaleY = sendScale }
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ArrowUpward,
                                        contentDescription = "Send message",
                                        tint = if (canSend) Color.White else palette.mutedText,
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (value.length > 3400) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, end = 6.dp),
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    "${value.length} / 4000",
                    color = palette.mutedText,
                    fontSize = 10.sp
                )
            }
        }
    }
}

/**
 * One-shot iOS-style entrance: each element springs up and fades in a beat
 * after the previous one.
 */
@Composable
private fun Modifier.staggerIn(index: Int, fromScale: Float = 0.92f): Modifier {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(60L + index * 65L)
        shown = true
    }
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.74f, stiffness = 320f),
        label = "stagger-$index"
    )
    return this.graphicsLayer {
        alpha = progress.coerceIn(0f, 1f)
        translationY = (1f - progress) * 22.dp.toPx()
        val scale = fromScale + (1f - fromScale) * progress
        scaleX = scale
        scaleY = scale
    }
}
