package com.jarvis.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.StarkPhoneState
import java.util.Calendar

@Composable
fun AgentConsolePage(
    modifier: Modifier = Modifier,
    phoneState: StarkPhoneState,
    operatorProfile: OperatorProfile,
    brainConfigured: Boolean,
    pairingPaused: Boolean,
    modelLabel: String,
    voiceEnabled: Boolean,
    commandText: String,
    onCommandTextChange: (String) -> Unit,
    mode: AutonomyMode,
    onModeChange: (AutonomyMode) -> Unit,
    busy: Boolean,
    entries: List<WorkbenchEntry>,
    statusMessage: String,
    onSubmit: (String) -> Unit,
    onVoice: () -> Unit,
    onOpenCode: (String) -> Unit,
    onOpenSetup: () -> Unit,
    onOpenAbilities: () -> Unit,
    onApprove: (WorkbenchEntry) -> Unit,
    onCancel: (WorkbenchEntry) -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit
) {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val greeting = when (hour) {
        in 0..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            LedgerSectionLabel("Agent Console", "A quiet surface for real requests and receipts")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size(6.dp).background(if (pairingPaused) HudColors.Amber else HudColors.Sage, CircleShape))
                Text(if (pairingPaused) "LOCAL / PAIRING NEEDED" else "LOCAL + BRAIN", fontFamily = MarcusFonts.Mono, fontSize = 8.sp, color = if (pairingPaused) HudColors.Amber else HudColors.Sage)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                "$greeting, ${operatorProfile.name}.",
                fontFamily = MarcusFonts.Editorial,
                fontSize = 38.sp,
                lineHeight = 42.sp,
                color = HudColors.Ivory
            )
            Text("What should Marcus handle?", fontFamily = MarcusFonts.Editorial, fontSize = 23.sp, color = HudColors.SoftBrass)
            Text("Safe controls can stay on this phone. Sensitive actions keep their explicit approval gate.", color = HudColors.Ash, fontSize = 13.sp, lineHeight = 19.sp)
        }

        PresenceStrip(phoneState, voiceEnabled)

        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("AUTONOMY", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, letterSpacing = 1.1.sp, color = HudColors.Muted)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                AutonomyMode.values().forEach { item ->
                    val selected = item == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .background(if (selected) HudColors.Champagne.copy(alpha = 0.13f) else HudColors.Recessed, RoundedCornerShape(10.dp))
                            .border(1.dp, if (selected) HudColors.ChampagneDim else HudColors.Hairline, RoundedCornerShape(10.dp))
                            .tactileClickable(enabled = !busy) { onModeChange(item) }
                            .padding(vertical = 9.dp, horizontal = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(item.label, fontSize = 11.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, color = if (selected) HudColors.SoftBrass else HudColors.Ash)
                    }
                }
            }
            Text(mode.description, color = HudColors.Ash, fontSize = 11.sp, lineHeight = 16.sp)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(HudColors.Graphite, RoundedCornerShape(18.dp))
                .border(1.dp, HudColors.Hairline, RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = commandText,
                onValueChange = { if (it.length <= 1000) onCommandTextChange(it) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                minLines = 3,
                maxLines = 6,
                placeholder = { Text(if (mode == AutonomyMode.CODE) "Describe what to open in the code runner…" else "Message Marcus…", color = HudColors.Muted) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default),
                shape = RoundedCornerShape(12.dp),
                colors = MarcusFieldColors()
            )
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                CompilerControl("CONTEXT", "This phone", onClick = onOpenAbilities)
                CompilerControl("MODEL", modelLabel, onClick = onOpenSetup)
                CompilerControl("VOICE", if (voiceEnabled) "Feedback on" else "Muted", onClick = onOpenSetup)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                HudButton("Voice", onVoice, enabled = !busy, modifier = Modifier.weight(1f))
                HudButton(
                    text = when {
                        busy -> "Working…"
                        mode == AutonomyMode.CODE -> "Open runner"
                        mode.requiresReview -> "Review"
                        else -> "Send"
                    },
                    onClick = {
                        if (mode == AutonomyMode.CODE) onOpenCode(commandText) else onSubmit(commandText)
                    },
                    enabled = !busy && commandText.isNotBlank(),
                    primary = true,
                    modifier = Modifier.weight(1f)
                )
            }
            if (statusMessage.isNotBlank()) {
                Text(statusMessage, color = HudColors.Ash, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("QUICK STARTERS", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, letterSpacing = 1.sp, color = HudColors.Muted)
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                val starters = when (mode) {
                    AutonomyMode.DEVICE -> listOf("Status report", "Set brightness to 30%", "Set volume to 20%", "Turn on Do Not Disturb")
                    AutonomyMode.CODE -> listOf("Open the run_code skill", "Calculate 12 * 8", "Explain this code")
                    AutonomyMode.COMMS -> listOf("Draft a follow-up", "Summarize notifications", "Open WhatsApp")
                    else -> listOf("Status report", "What can you do?", "Daily briefing", "Set brightness to 30%")
                }
                starters.forEach { starter ->
                    Text(
                        starter,
                        fontSize = 11.sp,
                        color = HudColors.SoftBrass,
                        modifier = Modifier
                            .background(HudColors.Recessed, RoundedCornerShape(9.dp))
                            .border(1.dp, HudColors.Hairline, RoundedCornerShape(9.dp))
                            .tactileClickable(enabled = !busy) {
                                if (mode == AutonomyMode.CODE) onOpenCode(starter) else onCommandTextChange(starter)
                            }
                            .padding(horizontal = 11.dp, vertical = 8.dp)
                    )
                }
            }
            Text("Starters fill the composer; they do not execute until you press Send or Review.", color = HudColors.Muted, fontSize = 10.sp)
        }

        HorizontalDivider(color = HudColors.Hairline)
        ExecutionWorkbench(
            entries = entries,
            onApprove = onApprove,
            onCancel = onCancel,
            onReplay = onReplay,
            onStopVoice = onStopVoice
        )
        Text("Brain configured: ${if (brainConfigured) "yes" else "no"}. Submission, queueing, Android acceptance and real-world effects are separate states.", color = HudColors.Muted, fontSize = 10.sp, lineHeight = 15.sp)
    }
}

@Composable
private fun PresenceStrip(state: StarkPhoneState, voiceEnabled: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(HudColors.Recessed, RoundedCornerShape(12.dp))
            .border(1.dp, HudColors.Hairline, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        PresenceValue("BATTERY", if (state.batteryPercent >= 0) "${state.batteryPercent}%" else "—")
        PresenceValue("NETWORK", state.network)
        PresenceValue("DND", if (state.dnd) "On" else "Off")
        PresenceValue("VOICE", if (voiceEnabled) "On" else "Muted")
    }
}

@Composable
private fun PresenceValue(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontFamily = MarcusFonts.Mono, fontSize = 7.sp, letterSpacing = 0.6.sp, color = HudColors.Muted)
        Text(value, fontFamily = MarcusFonts.Mono, fontSize = 10.sp, color = HudColors.SoftBrass, maxLines = 1)
    }
}

@Composable
private fun CompilerControl(label: String, value: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .background(HudColors.Recessed, RoundedCornerShape(8.dp))
            .tactileClickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontFamily = MarcusFonts.Mono, fontSize = 8.sp, color = HudColors.Muted)
        Text(value, fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Champagne)
    }
}
