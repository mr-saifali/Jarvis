package com.jarvis.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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

    Column(modifier = modifier.background(HudColors.Carbon)) {
        ChatHeader(pairingPaused, onOpenSettings)
        HorizontalDivider(color = HudColors.Hairline)

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                EmptyChat()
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

        if (notice.isNotBlank()) {
            Text(
                notice,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                color = HudColors.Amber,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
        }
        HorizontalDivider(color = HudColors.Hairline)
        ChatComposer(
            value = commandText,
            onValueChange = onCommandTextChange,
            busy = busy,
            onSubmit = onSubmit,
            onVoice = onVoice
        )
    }
}

@Composable
private fun ChatHeader(pairingPaused: Boolean, onOpenSettings: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            MarcusMonogram(size = 38)
            Column {
                Text(
                    "Marcus",
                    color = HudColors.Ivory,
                    fontFamily = MarcusFonts.Sans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 20.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(5.dp)
                            .background(if (pairingPaused) HudColors.Amber else HudColors.Ash, CircleShape)
                    )
                    Text(
                        if (pairingPaused) "Setup needed" else "Brain configured",
                        color = HudColors.Ash,
                        fontSize = 11.sp
                    )
                }
            }
        }
        TextButton(onClick = onOpenSettings) {
            Text("Settings", color = HudColors.Champagne, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun EmptyChat() {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        MarcusMonogram(size = 54)
        Text(
            "Message Marcus",
            modifier = Modifier.padding(top = 16.dp),
            color = HudColors.Ivory,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            "Your conversation will appear here.",
            modifier = Modifier.padding(top = 6.dp),
            color = HudColors.Ash,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    onSubmit: (String) -> Unit,
    onVoice: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            enabled = !busy,
            placeholder = { Text("Message Marcus", color = HudColors.Ash) },
            maxLines = 4,
            shape = RoundedCornerShape(20.dp),
            colors = MarcusFieldColors(),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Send
            ),
            keyboardActions = KeyboardActions(
                onSend = { if (!busy && value.isNotBlank()) onSubmit(value) }
            )
        )
        OutlinedButton(
            onClick = onVoice,
            enabled = !busy,
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            contentPadding = PaddingValues(0.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = HudColors.Champagne)
        ) {
            Text("MIC", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
        }
        Button(
            onClick = { onSubmit(value) },
            enabled = !busy && value.isNotBlank(),
            modifier = Modifier.height(48.dp),
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(horizontal = 16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = HudColors.Champagne,
                contentColor = HudColors.Carbon,
                disabledContainerColor = HudColors.Recessed,
                disabledContentColor = HudColors.Muted
            )
        ) {
            Text("Send", fontWeight = FontWeight.SemiBold)
        }
    }
}
