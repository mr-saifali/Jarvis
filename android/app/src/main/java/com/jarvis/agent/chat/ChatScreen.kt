package com.jarvis.agent.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.MarcusFonts
import com.jarvis.agent.MarcusMonogram
import com.jarvis.agent.tactileClickable
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.OperatorProfileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val Carbon = Color(0xFF09090B)
private val Graphite = Color(0xFF101115)
private val Recessed = Color(0xFF0B0C0F)
private val Hairline = Color(0xFF29262A)
private val Champagne = Color(0xFFC9A86A)
private val ChampagneDim = Color(0xFF8A7147)
private val SoftBrass = Color(0xFFE5D3B3)
private val Ivory = Color(0xFFF3EFE6)
private val Ash = Color(0xFF948F86)
private val Muted = Color(0xFF5C5852)
private val Amber = Color(0xFFD4884A)
private val Oxide = Color(0xFFB85448)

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
    var awaitingResponse by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(modifier = Modifier.fillMaxSize().background(Carbon)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Brain conversation", fontFamily = MarcusFonts.Editorial, fontSize = 28.sp, color = Ivory)
                Text("MULTI-TURN SESSION · FULL STATUS", fontFamily = MarcusFonts.Mono, fontSize = 8.sp, letterSpacing = 0.8.sp, color = Muted)
            }
            if (awaitingResponse) Text("WAITING", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = Amber)
        }
        HorizontalDivider(color = Hairline)

        if (messages.isEmpty()) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                MarcusMonogram(size = 54)
                Text("Ask, then inspect the receipt.", fontFamily = MarcusFonts.Editorial, fontSize = 27.sp, color = Ivory, modifier = Modifier.padding(top = 16.dp))
                Text(
                    "Questions and phone commands use the existing authenticated Brain session. Queued, approval and failure states remain distinct.",
                    fontSize = 13.sp,
                    color = Ash,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(top = 8.dp, bottom = 20.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChatSuggestionChip("Turn on flashlight") { inputText = it }
                    ChatSuggestionChip("What's the weather?") { inputText = it }
                    ChatSuggestionChip("Search YouTube for AI news") { inputText = it }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(0.dp),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
            ) {
                items(messages) { message -> ChatLedgerRow(message) }
                if (awaitingResponse) {
                    item {
                        Text(
                            "Waiting for the Brain response; no outcome is assumed.",
                            fontFamily = MarcusFonts.Mono,
                            fontSize = 10.sp,
                            color = Ash,
                            modifier = Modifier.padding(vertical = 14.dp)
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = Hairline)
        ChatInputBar(
            value = inputText,
            onValueChange = { if (it.length <= 1000) inputText = it },
            enabled = !awaitingResponse,
            onSend = {
                val text = inputText.trim()
                if (text.isEmpty() || awaitingResponse) return@ChatInputBar
                inputText = ""
                messages.add(ChatMessage("user", text))
                awaitingResponse = true
                scope.launch {
                    try {
                        val result = api.sendChatMessage(text, OperatorProfileStore(context).profile)
                        val action = result.optJSONObject("actionResult")
                        val command = action?.optJSONObject("command")
                        val intent = result.optJSONObject("intent")?.optString("type", "").orEmpty()
                        val status = result.optString("dispatchStatus", "").ifBlank {
                            command?.optString("status", "").orEmpty()
                        }.ifBlank {
                            action?.optString("status", action?.optString("kind", "")).orEmpty()
                        }.ifBlank {
                            if (action?.has("error") == true) "failed" else ""
                        }
                        val commandReply = command?.let { cmd ->
                            cmd.optString("result_message", "").ifBlank { cmd.optString("summary", "") }
                        }.orEmpty()
                        val reply = result.optString("reply", result.optString("response", "")).ifBlank { commandReply }
                        if (reply.isNotBlank()) {
                            messages.add(ChatMessage("marcus", reply, intent, status))
                        } else {
                            messages.add(ChatMessage("system", "The Brain returned no text reply. No answer or action outcome is assumed.", intent, status.ifBlank { "not reported" }))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        messages.add(ChatMessage("system", "Not confirmed: ${e.message ?: "Connection failed"}. Check command history before retrying.", actionResult = "not confirmed"))
                    } finally {
                        awaitingResponse = false
                    }
                }
            }
        )
    }
}

@Composable
private fun ChatLedgerRow(message: ChatMessage) {
    val isUser = message.role == "user"
    val isSystem = message.role == "system"
    val roleColor = when {
        isSystem -> Oxide
        isUser -> Champagne
        else -> SoftBrass
    }
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            when {
                isUser -> "YOU"
                isSystem -> "NOT CONFIRMED / SYSTEM"
                else -> "MARCUS"
            },
            fontFamily = MarcusFonts.Mono,
            fontSize = 8.sp,
            letterSpacing = 1.sp,
            color = roleColor
        )
        Text(message.text, fontSize = 14.sp, color = if (isSystem) Oxide else Ivory, lineHeight = 21.sp, softWrap = true)
        if (message.actionResult.isNotBlank()) {
            Text(
                "STATUS · ${chatStatusLabel(message.actionResult)}",
                fontFamily = MarcusFonts.Mono,
                fontSize = 9.sp,
                lineHeight = 14.sp,
                color = chatStatusColor(message.actionResult),
                softWrap = true
            )
        }
        if (message.intent.isNotBlank()) {
            Text("INTENT · ${message.intent}", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = ChampagneDim, softWrap = true)
        }
    }
    HorizontalDivider(color = Hairline)
}

private fun chatStatusLabel(raw: String): String = when (raw.trim().lowercase()) {
    "completed", "done" -> "BRAIN REPORTED COMPLETED · EFFECTS NOT INDEPENDENTLY VERIFIED"
    "queued" -> "QUEUED · ANDROID EXECUTION NOT CONFIRMED"
    "awaiting_approval" -> "AWAITING APPROVAL · NOTHING EXECUTED"
    "approving" -> "APPROVAL IN PROGRESS · EXECUTION NOT CONFIRMED"
    "executing" -> "EXECUTING REPORTED · EFFECTS NOT VERIFIED"
    "failed", "error" -> "FAILURE REPORTED · INSPECT COMMAND HISTORY"
    "blocked" -> "BLOCKED · NOT EXECUTED"
    "cancelled" -> "CANCELLED · NOT EXECUTED"
    "not confirmed" -> "NOT CONFIRMED · CHECK COMMAND HISTORY BEFORE RETRYING"
    "not reported", "" -> "STATUS NOT REPORTED"
    else -> "${raw.trim().uppercase()} · DETAILS NOT REPORTED"
}

private fun chatStatusColor(raw: String): Color = when (raw.trim().lowercase()) {
    "completed", "done" -> Champagne
    "failed", "error", "blocked", "not confirmed" -> Oxide
    "cancelled" -> Ash
    "queued", "awaiting_approval", "approving", "executing" -> Amber
    else -> Ash
}

@Composable
private fun ChatInputBar(value: String, onValueChange: (String) -> Unit, enabled: Boolean, onSend: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().background(Graphite).padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text("Message Marcus…", color = Muted, fontSize = 13.sp) },
            modifier = Modifier.weight(1f),
            enabled = enabled,
            minLines = 1,
            maxLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Champagne,
                unfocusedBorderColor = Hairline,
                focusedTextColor = Ivory,
                unfocusedTextColor = Ivory,
                cursorColor = Champagne,
                disabledTextColor = Ash,
                focusedContainerColor = Recessed,
                unfocusedContainerColor = Recessed
            ),
            shape = RoundedCornerShape(14.dp)
        )
        Button(
            onClick = onSend,
            enabled = enabled && value.isNotBlank(),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Champagne, contentColor = Carbon, disabledContainerColor = Recessed, disabledContentColor = Muted),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
        ) {
            Text("Send", fontFamily = MarcusFonts.Sans, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
    }
}

@Composable
private fun ChatSuggestionChip(text: String, onClick: (String) -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Recessed, RoundedCornerShape(12.dp))
            .border(1.dp, Hairline, RoundedCornerShape(12.dp))
            .tactileClickable { onClick(text) }
            .padding(horizontal = 14.dp, vertical = 11.dp)
    ) {
        Text(text, fontSize = 12.sp, color = Champagne, fontFamily = MarcusFonts.Mono)
    }
}
