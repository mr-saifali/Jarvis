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
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.OperatorProfileStore
import kotlinx.coroutines.launch

// HUD colors
private val Carbon = Color(0xFF09090B)
private val Graphite = Color(0xFF101115)
private val Hairline = Color(0x33C9A86A)
private val Champagne = Color(0xFFC9A86A)
private val ChampagneDim = Color(0xFF8A7147)
private val SoftBrass = Color(0xFFE5D3B3)
private val Ivory = Color(0xFFF3EFE6)
private val Ash = Color(0xFF948F86)
private val Sage = Color(0xFF5B9A7E)

data class ChatMessage(
    val role: String, // "user" | "marcus" | "system"
    val text: String,
    val intent: String = "",
    val actionResult: String = ""
)

@Composable
fun ChatScreen(config: MarcusConfig) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = remember(config) { MarcusApiClient(config) }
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
                        .background(Champagne)
                        .shadow(4.dp, RoundedCornerShape(4.dp))
                )
                Text(
                    "MARCUS AI // AGENT CHAT",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    letterSpacing = 1.5.sp,
                    color = Champagne,
                    fontWeight = FontWeight.Bold
                )
            }
            if (isTyping) {
                Text(
                    "THINKING...",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    letterSpacing = 1.5.sp,
                    color = SoftBrass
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
                    "MARCUS CHAT",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    letterSpacing = 3.sp,
                    color = Champagne,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    "Ask questions or submit phone commands.\nAbility limits and approval states stay visible with each response.",
                    fontSize = 13.sp,
                    color = Ash,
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
                        messages.add(ChatMessage("marcus", reply, intent, status))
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
        "completed" -> Sage
        "failed", "error", "blocked", "cancelled" -> Color(0xFFB85448)
        else -> SoftBrass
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
                else -> "MARCUS"
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 8.sp,
            letterSpacing = 2.sp,
            color = when {
                isUser -> Champagne
                isSystem -> Ash
                else -> SoftBrass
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
                        isUser -> Champagne.copy(alpha = 0.15f)
                        isSystem -> Color(0x33B85448)
                        else -> Graphite
                    }
                )
                .border(
                    1.dp,
                    when {
                        isUser -> Champagne.copy(alpha = 0.3f)
                        isSystem -> Color(0x55B85448)
                        else -> Hairline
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
                color = if (isSystem) Color(0xFFB85448) else Ivory,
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
                color = ChampagneDim,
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
                    .background(Champagne.copy(alpha = 0.5f + i * 0.15f))
            )
        }
        Text(
            "Marcus is thinking...",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            letterSpacing = 1.sp,
            color = Ash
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
                    "Ask Marcus anything...",
                    color = Ash,
                    fontSize = 14.sp
                )
            },
            modifier = Modifier.weight(1f),
            enabled = enabled,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Champagne,
                unfocusedBorderColor = Hairline,
                focusedTextColor = Ivory,
                unfocusedTextColor = Ivory,
                cursorColor = Champagne,
                disabledTextColor = Ash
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
                    if (enabled && value.isNotBlank()) Champagne else Graphite
                )
                .border(
                    1.dp,
                    if (enabled && value.isNotBlank()) Champagne else Hairline,
                    RoundedCornerShape(24.dp)
                )
                .clickable(enabled = enabled && value.isNotBlank(), onClick = onSend),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "➤",
                fontSize = 18.sp,
                color = if (enabled && value.isNotBlank()) Carbon else Ash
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
            .background(Graphite)
            .border(1.dp, Hairline, RoundedCornerShape(20.dp))
            .clickable { onClick(text) }
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(
            text,
            fontSize = 13.sp,
            color = Champagne,
            fontFamily = FontFamily.Monospace
        )
    }
}
