package com.jarvis.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.abilities.AbilityCounts
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import com.jarvis.agent.service.StarkPhoneState
import java.util.Calendar

@Composable
fun StarkOverview(
    modifier: Modifier = Modifier,
    brainUrl: String,
    pairingToken: String,
    voiceFeedback: Boolean,
    localFirst: Boolean,
    phoneState: StarkPhoneState,
    operatorProfile: OperatorProfile,
    onProfileChange: (OperatorProfile) -> Unit,
    abilityCounts: AbilityCounts,
    commandText: String,
    onCommandTextChange: (String) -> Unit,
    outcome: CommandOutcome?,
    busy: Boolean,
    onSubmit: (String) -> Unit,
    onVoice: () -> Unit,
    onReplay: (CommandOutcome) -> Unit,
    onStopVoice: () -> Unit,
    onOpenAbilities: () -> Unit,
    onOpenSetup: () -> Unit
) {
    var showProfileEditor by remember { mutableStateOf(false) }
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val greeting = when (hour) {
        in 0..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }
    val brainConfigured = brainUrl.isNotBlank() && pairingToken.isNotBlank()

    Box(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            HudGlassCard(accent = if (brainConfigured) HudColors.ArcCyan else HudColors.TitaniumGold) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ArcReactorCore(size = 112, onTap = onVoice)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "$greeting, ${operatorProfile.name}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = HudColors.IceWhite
                        )
                        Text(
                            "${operatorProfile.callSign} // ${operatorProfile.title}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            letterSpacing = 1.2.sp,
                            color = HudColors.TitaniumGold
                        )
                        Text(
                            if (brainConfigured) "BRAIN LINK CONFIGURED" else "ON-PHONE CORE // BRAIN NOT PAIRED",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            letterSpacing = 1.sp,
                            color = if (brainConfigured) HudColors.SuccessNeon else HudColors.AmberWarning
                        )
                        Text(
                            "Tap the reactor to speak. Safe controls run locally; sensitive actions always require approval.",
                            fontSize = 12.sp,
                            color = HudColors.MutedSlate
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudBadge(if (localFirst) "LOCAL FIRST" else "BRAIN FIRST", HudColors.ArcCyan)
                    HudBadge(if (voiceFeedback) "VOICE ON" else "VOICE MUTED", if (voiceFeedback) HudColors.SuccessNeon else HudColors.MutedSlate)
                    HudBadge(if (phoneState.locked) "LOCKED" else "UNLOCKED", if (phoneState.locked) HudColors.AmberWarning else HudColors.SuccessNeon)
                }
            }

            SectionLabel("LIVE PHONE TELEMETRY", "Actual Android state · refreshed every 5 seconds")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TelemetryCell(
                    label = "BATTERY",
                    value = if (phoneState.batteryPercent >= 0) "${phoneState.batteryPercent}%" else "--",
                    detail = when {
                        phoneState.charging -> "CHARGING"
                        phoneState.batteryTemperatureC != null -> "${phoneState.batteryTemperatureC}°C"
                        else -> "NOT CHARGING"
                    },
                    color = if (phoneState.batteryPercent in 0..20) HudColors.ErrorRed else HudColors.SuccessNeon,
                    modifier = Modifier.weight(1f)
                )
                TelemetryCell(
                    label = "NETWORK",
                    value = phoneState.network,
                    detail = if (phoneState.network == "Offline") "NO ACTIVE NETWORK" else "ACTIVE TRANSPORT",
                    color = if (phoneState.network == "Offline") HudColors.ErrorRed else HudColors.ArcCyan,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TelemetryCell(
                    label = "MEDIA VOLUME",
                    value = if (phoneState.volumePercent >= 0) "${phoneState.volumePercent}%" else "--",
                    detail = "ANDROID STREAM",
                    color = HudColors.ArcCyan,
                    modifier = Modifier.weight(1f)
                )
                TelemetryCell(
                    label = "BRIGHTNESS",
                    value = if (phoneState.brightnessPercent >= 0) "${phoneState.brightnessPercent}%" else "--",
                    detail = if (phoneState.brightnessAccess) "WRITE ACCESS GRANTED" else "WRITE ACCESS NEEDED",
                    color = if (phoneState.brightnessAccess) HudColors.ArcCyan else HudColors.AmberWarning,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TelemetryCell(
                    label = "DO NOT DISTURB",
                    value = if (phoneState.dnd) "ON" else "OFF",
                    detail = if (phoneState.dndAccess) "POLICY ACCESS GRANTED" else "POLICY ACCESS NEEDED",
                    color = if (phoneState.dnd) HudColors.TitaniumGold else HudColors.MutedSlate,
                    modifier = Modifier.weight(1f)
                )
                TelemetryCell(
                    label = "SCREEN",
                    value = if (phoneState.locked) "LOCKED" else "UNLOCKED",
                    detail = phoneState.activeApp.ifBlank { "ACTIVE APP NOT REPORTED" }.uppercase(),
                    color = if (phoneState.locked) HudColors.AmberWarning else HudColors.SuccessNeon,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DiagChip(
                    "MEMORY AVAILABLE",
                    if (phoneState.availableMemoryMb >= 0) "${phoneState.availableMemoryMb} MB" else "--",
                    HudColors.ArcCyan,
                    Modifier.weight(1f)
                )
                DiagChip(
                    "UPTIME",
                    formatUptime(phoneState.uptimeMinutes),
                    HudColors.ArcCyan,
                    Modifier.weight(1f)
                )
                DiagChip(
                    "ANDROID",
                    phoneState.androidVersion.ifBlank { "--" },
                    HudColors.TitaniumGold,
                    Modifier.weight(1f)
                )
            }
            Text(
                phoneState.deviceModel.ifBlank { "Android device model unavailable" },
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = HudColors.MutedSlate
            )

            HudGlassCard(accent = HudColors.TitaniumGold) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("OPERATOR IDENTITY", fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.4.sp, color = HudColors.TitaniumGold)
                    TextButton(onClick = { showProfileEditor = true }) { Text("EDIT", color = HudColors.ArcCyan) }
                }
                Text(operatorProfile.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = HudColors.IceWhite)
                Text(
                    "${operatorProfile.callSign}  //  ${operatorProfile.title}  //  ${operatorProfile.language}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = HudColors.ArcCyan
                )
                Text(
                    "Saved on this phone and sent only as display data with commands. This is a cinematic profile, not a login, biometric identity, or Stark Industries credential.",
                    fontSize = 12.sp,
                    color = HudColors.MutedSlate
                )
            }

            HudGlassCard {
                Text("COMMAND UPLINK", fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.4.sp, color = HudColors.ArcCyan)
                OutlinedTextField(
                    value = commandText,
                    onValueChange = onCommandTextChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    placeholder = { Text("Try “Marcus, status report”", color = HudColors.MutedSlate) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = HudColors.ArcCyan,
                        unfocusedBorderColor = HudColors.GlassBorder,
                        focusedTextColor = HudColors.IceWhite,
                        unfocusedTextColor = HudColors.IceWhite,
                        cursorColor = HudColors.ArcCyan
                    )
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    HudButton(text = "SPEAK", modifier = Modifier.weight(1f), onClick = onVoice, enabled = !busy)
                    HudButton(text = if (busy) "WORKING…" else "EXECUTE", primary = true, modifier = Modifier.weight(1f), onClick = { onSubmit(commandText) }, enabled = !busy && commandText.isNotBlank())
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Status report", "What can you do?", "Daily briefing", "Set brightness to 30%", "Calculate 12 * 8").forEach { suggestion ->
                        AssistChip(onClick = { onSubmit(suggestion) }, enabled = !busy, label = { Text(suggestion, fontSize = 11.sp) })
                    }
                }
                if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = HudColors.ArcCyan)
            }

            if (outcome != null) {
                HudGlassCard(accent = outcomeColor(outcome.state)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("MARCUS RESPONSE", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.4.sp, color = HudColors.MutedSlate)
                        HudBadge(outcome.statusLabel, outcomeColor(outcome.state))
                    }
                    Text(outcome.message, fontSize = 14.sp, color = HudColors.IceWhite, lineHeight = 21.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        HudButton(text = "REPLAY VOICE", modifier = Modifier.weight(1f), onClick = { onReplay(outcome) })
                        HudButton(text = "STOP VOICE", modifier = Modifier.weight(1f), onClick = onStopVoice)
                    }
                    Text(
                        "Status describes submission or Android acceptance only. Another app's delivery, playback, alarm, or visual effect is not independently verified unless the Brain says so.",
                        fontSize = 11.sp,
                        color = HudColors.MutedSlate
                    )
                }
            }

            SectionLabel("REAL MISSION PROTOCOLS", "Exact steps are shown before you run them")
            ProtocolCard(
                name = "FOCUS SPRINT",
                command = "Turn on Do Not Disturb, then set brightness to 30%, then set volume to 20%",
                steps = "DND ON  →  BRIGHTNESS 30%  →  MEDIA VOLUME 20%",
                requirements = "Needs DND + system-settings access",
                busy = busy,
                onRun = onSubmit
            )
            ProtocolCard(
                name = "READING LIGHT",
                command = "Set brightness to 80%, then turn off Do Not Disturb",
                steps = "BRIGHTNESS 80%  →  DND OFF",
                requirements = "Needs DND + system-settings access",
                busy = busy,
                onRun = onSubmit
            )
            ProtocolCard(
                name = "WIND DOWN",
                command = "Turn on Do Not Disturb, then set brightness to 10%, then mute",
                steps = "DND ON  →  BRIGHTNESS 10%  →  MUTE",
                requirements = "Ringer changes can be manufacturer-restricted",
                busy = busy,
                onRun = onSubmit
            )
            ProtocolCard(
                name = "MORNING BRIEFING",
                command = "Daily briefing",
                steps = "BATTERY  +  UNREAD  +  TODAY'S TASKS",
                requirements = "Requires paired Brain; unknown telemetry is labeled",
                busy = busy,
                onRun = onSubmit
            )
            ProtocolCard(
                name = "SYSTEM DIAGNOSTIC",
                command = "Status report",
                steps = "LIVE TELEMETRY  +  PERMISSION MATRIX",
                requirements = "Runs on-phone; changes no settings",
                busy = busy,
                onRun = onSubmit
            )

            HudGlassCard(
                accent = HudColors.TitaniumGold,
                modifier = Modifier.clickable(onClick = onOpenAbilities)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("STARK ABILITY MATRIX", fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.4.sp, color = HudColors.TitaniumGold)
                        Text("${abilityCounts.total} ability areas  //  ${abilityCounts.voice} voice examples", style = MaterialTheme.typography.titleMedium, color = HudColors.IceWhite)
                    }
                    Text("OPEN  →", fontFamily = FontFamily.Monospace, color = HudColors.ArcCyan)
                }
                Text(
                    "${abilityCounts.ready} ready implementations  ·  ${abilityCounts.limited} limited  ·  ${abilityCounts.api} API-only  ·  ${abilityCounts.setup} awaiting setup",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = HudColors.MutedSlate
                )
                Text("Search exact commands, requirements, execution location, Android limits, and sensitivity—without needing a network connection.", fontSize = 12.sp, color = HudColors.MutedSlate)
            }

            HudGlassCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("CLEARANCE & NEURAL LINK", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = HudColors.ArcCyan)
                        Text("Permissions, pairing, local-first mode, floating chat and background bridge", fontSize = 12.sp, color = HudColors.MutedSlate)
                    }
                    HudButton(text = "SETUP", onClick = onOpenSetup)
                }
            }
        }

        if (showProfileEditor) {
            OperatorProfileDialog(
                initial = operatorProfile,
                onDismiss = { showProfileEditor = false },
                onSave = {
                    onProfileChange(OperatorProfile.sanitized(it))
                    showProfileEditor = false
                }
            )
        }
    }
}

@Composable
private fun SectionLabel(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.5.sp, color = HudColors.ArcCyan, fontWeight = FontWeight.Bold)
        Text(subtitle, fontSize = 11.sp, color = HudColors.MutedSlate)
    }
}

@Composable
private fun TelemetryCell(label: String, value: String, detail: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(HudColors.GlassSurface)
            .border(1.dp, color.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(label, fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.sp, color = HudColors.MutedSlate)
        Text(value, fontFamily = FontFamily.Monospace, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = color, maxLines = 1)
        Text(detail, fontFamily = FontFamily.Monospace, fontSize = 8.sp, color = color.copy(alpha = 0.75f), maxLines = 2)
    }
}

@Composable
private fun ProtocolCard(name: String, command: String, steps: String, requirements: String, busy: Boolean, onRun: (String) -> Unit) {
    HudGlassCard {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(name, fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 1.sp, color = HudColors.IceWhite, fontWeight = FontWeight.Bold)
            HudButton(text = "RUN", primary = true, onClick = { onRun(command) }, enabled = !busy)
        }
        Text(steps, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = HudColors.ArcCyan)
        Text(requirements, fontSize = 11.sp, color = HudColors.MutedSlate)
    }
}

@Composable
private fun OperatorProfileDialog(initial: OperatorProfile, onDismiss: () -> Unit, onSave: (OperatorProfile) -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HudColors.GlassSurface,
        title = { Text("Operator identity", color = HudColors.IceWhite) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = draft.name, onValueChange = { draft = draft.copy(name = it.take(40)) }, label = { Text("Name / how MARCUS addresses you") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = draft.callSign, onValueChange = { draft = draft.copy(callSign = it.take(24)) }, label = { Text("Call sign") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = draft.title, onValueChange = { draft = draft.copy(title = it.take(60)) }, label = { Text("Interface title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("VOICE LOCALE", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = HudColors.TitaniumGold)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("en-IN", "en-GB", "en-US", "hi-IN").forEach { locale ->
                        FilterChip(selected = draft.language == locale, onClick = { draft = draft.copy(language = locale) }, label = { Text(locale) })
                    }
                }
                Text("Display data only. No password, biometric template, or affiliation credential is stored.", fontSize = 11.sp, color = HudColors.MutedSlate)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(draft) }, enabled = draft.name.isNotBlank()) { Text("SAVE", color = HudColors.ArcCyan) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("CANCEL", color = HudColors.MutedSlate) } }
    )
}

private fun outcomeColor(state: CommandState): Color = when (state) {
    CommandState.LOCAL_ANSWER, CommandState.BRAIN_ANSWER -> HudColors.ArcCyan
    CommandState.LOCAL_EXECUTED, CommandState.COMPLETED -> HudColors.SuccessNeon
    CommandState.QUEUED, CommandState.APPROVAL -> HudColors.TitaniumGold
    CommandState.LOCAL_FAILED, CommandState.FAILED, CommandState.ERROR -> HudColors.ErrorRed
}

private fun formatUptime(minutes: Long): String {
    if (minutes < 0) return "--"
    val hours = minutes / 60
    val days = hours / 24
    return if (days > 0) "${days}d ${hours % 24}h" else "${hours}h ${minutes % 60}m"
}
