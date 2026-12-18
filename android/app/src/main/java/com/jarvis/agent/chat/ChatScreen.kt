package com.jarvis.agent.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.data.JarvisApiClient
import com.jarvis.agent.data.JarvisConfig
import com.jarvis.agent.data.OperatorProfileStore
import kotlinx.coroutines.launch

// HUD colors
private val VoidBlack = Color(0xFF030508)
private val GlassSurface = Color(0xB00B111A)
private val GlassBorder = Color(0x2900E5FF)
private val ArcCyan = Color(0xFF00E5FF)
private val ArcCyanDim = Color(0xFF0088AA)
private val TitaniumGold = Color(0xFFF5C451)
private val IceWhite = Color(0xFFF2F8FF)
private val MutedSlate = Color(0xFF6C8198)
private val SuccessNeon = Color(0xFF00FF88)

data class ChatMessage(
    val role: String, // "user" | "jarvis" | "system"
    val text: String,
    val intent: String = "",
    val actionResult: String = ""
)

@Composable
fun ChatScreen(config: JarvisConfig) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = remember(config) { JarvisApiClient(config) }
    val messages = remember { mutableStateListOf<ChatMessage>() }
    var inputText by remember { mutableStateOf("") }
    var isTyping by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    // Auto-scroll to bottom on new message
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Chat header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(ArcCyan)
                        .shadow(4.dp, RoundedCornerShape(4.dp))
                )
                Text(
                    "JARVIS AI // AGENT CHAT",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    letterSpacing = 1.5.sp,
                    color = ArcCyan,
                    fontWeight = FontWeight.Bold
                )
            }
            if (isTyping) {
                Text(
                    "THINKING...",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    letterSpacing = 1.5.sp,
                    color = TitaniumGold
                )
            }
        }

        // Messages list
        if (messages.isEmpty()) {
            // Welcome state
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("⚡", fontSize = 48.sp)
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "JARVIS CHAT",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    letterSpacing = 3.sp,
                    color = ArcCyan,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    "Ask questions or submit phone commands.\nAbility limits and approval states stay visible with each response.",
                    fontSize = 13.sp,
                    color = MutedSlate,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    lineHeight = 20.sp
                )
                Spacer(modifier = Modifier.height(24.dp))
                // Quick suggestion chips
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChatSuggestionChip("Turn on flashlight") { inputText = it }
                    ChatSuggestionChip("What's the weather?") { inputText = it }
                    ChatSuggestionChip("Search YouTube for AI news") { inputText = it }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(messages) { msg ->
                    ChatBubble(msg)
                }
                if (isTyping) {
                    item { TypingIndicator() }
                }
            }
        }

        // Input area
        ChatInputBar(
            value = inputText,
            onValueChange = { inputText = it },
            enabled = !isTyping,
            onSend = {
                val text = inputText.trim()
                if (text.isEmpty() || isTyping) return@ChatInputBar
                inputText = ""
                messages.add(ChatMessage("user", text))
                isTyping = true

                scope.launch {
                    try {
                        val result = api.sendChatMessage(text, OperatorProfileStore(context).profile)
                        val reply = result.optString("reply", result.optString("response", "I received your message."))
                        val intent = result.optJSONObject("intent")?.optString("type", "").orEmpty()
                        val action = result.optJSONObject("actionResult")
                        val command = action?.optJSONObject("command")
                        val status = result.optString("dispatchStatus", "").ifBlank {
                            command?.optString("status", "").orEmpty()
                        }.ifBlank {
                            action?.optString("status", action?.optString("kind", "")).orEmpty()
                        }.ifBlank {
                            if (action?.has("error") == true) "failed" else ""
                        }
                        messages.add(ChatMessage("jarvis", reply, intent, status))
                    } catch (e: Exception) {
                        messages.add(ChatMessage("system", "Error: ${e.message ?: "Connection failed"}"))
                    } finally {
                        isTyping = false
                    }
                }
            }
        )
    }
}

@Composable
fun ChatBubble(msg: ChatMessage) {
    val isUser = msg.role == "user"
    val isSystem = msg.role == "system"
    val actionColor = when (msg.actionResult.lowercase()) {
        "completed" -> SuccessNeon
        "failed", "error", "blocked", "cancelled" -> Color(0xFFFF4D6A)
        else -> TitaniumGold
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        // Role label
        Text(
            when {
                isUser -> "YOU"
                isSystem -> "SYSTEM"
                else -> "JARVIS"
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 8.sp,
            letterSpacing = 2.sp,
            color = when {
                isUser -> ArcCyan
                isSystem -> MutedSlate
                else -> TitaniumGold
            },
            modifier = Modifier.padding(bottom = 4.dp, start = 4.dp, end = 4.dp)
        )

        // Message bubble
        Box(
            modifier = Modifier
                .shadow(4.dp, RoundedCornerShape(16.dp))
                .clip(
                    RoundedCornerShape(
                        topStart = 16.dp,
                        topEnd = 16.dp,
                        bottomStart = if (isUser) 16.dp else 4.dp,
                        bottomEnd = if (isUser) 4.dp else 16.dp
                    )
                )
                .background(
                    when {
                        isUser -> ArcCyan.copy(alpha = 0.15f)
                        isSystem -> Color(0x33FF4D6A)
                        else -> GlassSurface
                    }
                )
                .border(
                    1.dp,
                    when {
                        isUser -> ArcCyan.copy(alpha = 0.3f)
                        isSystem -> Color(0x55FF4D6A)
                        else -> GlassBorder
                    },
                    RoundedCornerShape(
                        topStart = 16.dp,
                        topEnd = 16.dp,
                        bottomStart = if (isUser) 16.dp else 4.dp,
                        bottomEnd = if (isUser) 4.dp else 16.dp
                    )
                )
                .padding(14.dp)
        ) {
            Text(
                text = msg.text,
                fontSize = 14.sp,
                color = if (isSystem) Color(0xFFFF8FA0) else IceWhite,
                lineHeight = 20.sp
            )
        }

        // Action result / metadata
        if (msg.actionResult.isNotBlank()) {
            Row(
                modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (msg.actionResult == "completed") "✓ STATUS" else "◆ STATUS",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.sp,
                    letterSpacing = 1.5.sp,
                    color = actionColor
                )
                Text(
                    msg.actionResult.take(60),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    color = actionColor,
                    maxLines = 1
                )
            }
        }
        if (msg.intent.isNotBlank()) {
            Text(
                "INTENT: ${msg.intent.uppercase()}",
                fontFamily = FontFamily.Monospace,
                fontSize = 8.sp,
                letterSpacing = 1.5.sp,
                color = ArcCyanDim,
                modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp)
            )
        }
    }
}

@Composable
fun TypingIndicator() {
    Row(
        modifier = Modifier.padding(start = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(3) { i ->
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(ArcCyan.copy(alpha = 0.5f + i * 0.15f))
            )
        }
        Text(
            "Jarvis is thinking...",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            letterSpacing = 1.sp,
            color = MutedSlate
        )
    }
}

@Composable
fun ChatInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    onSend: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = {
                Text(
                    "Ask Jarvis anything...",
                    color = MutedSlate,
                    fontSize = 14.sp
                )
            },
            modifier = Modifier.weight(1f),
            enabled = enabled,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ArcCyan,
                unfocusedBorderColor = GlassBorder,
                focusedTextColor = IceWhite,
                unfocusedTextColor = IceWhite,
                cursorColor = ArcCyan,
                disabledTextColor = MutedSlate
            ),
            shape = RoundedCornerShape(24.dp),
            singleLine = true
        )
        Box(
            modifier = Modifier
                .size(48.dp)
                .shadow(8.dp, RoundedCornerShape(24.dp))
                .clip(RoundedCornerShape(24.dp))
                .background(
                    if (enabled && value.isNotBlank()) ArcCyan else GlassSurface
                )
                .border(
                    1.dp,
                    if (enabled && value.isNotBlank()) ArcCyan else GlassBorder,
                    RoundedCornerShape(24.dp)
                )
                .clickable(enabled = enabled && value.isNotBlank(), onClick = onSend),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "➤",
                fontSize = 18.sp,
                color = if (enabled && value.isNotBlank()) VoidBlack else MutedSlate
            )
        }
    }
}

@Composable
fun ChatSuggestionChip(text: String, onClick: (String) -> Unit) {
    Box(
        modifier = Modifier
            .shadow(4.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .background(GlassSurface)
            .border(1.dp, GlassBorder, RoundedCornerShape(20.dp))
            .clickable { onClick(text) }
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            text,
            fontSize = 13.sp,
            color = ArcCyan,
            fontFamily = FontFamily.Monospace
        )
    }
}
