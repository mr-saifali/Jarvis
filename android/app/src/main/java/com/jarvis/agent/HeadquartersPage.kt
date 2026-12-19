package com.jarvis.agent

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.abilities.AbilityCatalog
import com.jarvis.agent.browser.BrowserScreen
import com.jarvis.agent.chat.ChatScreen
import com.jarvis.agent.dashboard.DashboardScreen
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.memory.MemoryScreen
import com.jarvis.agent.personal.DeskCard
import com.jarvis.agent.personal.RoutineDeck
import com.jarvis.agent.personal.WriterCard
import com.jarvis.agent.quick.AssistantSetup
import com.jarvis.agent.service.MarcusAccessibilityService
import com.jarvis.agent.service.MarcusNotificationService
import com.jarvis.agent.service.StarkPhoneState
import com.jarvis.agent.skills.SkillsScreen
import com.jarvis.agent.tools.QuickToolsScreen
import com.jarvis.agent.youtube.YouTubeScreen

data class HeadquartersRequest(val tool: String, val input: String = "", val nonce: Long)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeadquartersPage(
    modifier: Modifier = Modifier,
    config: MarcusConfig,
    phoneState: StarkPhoneState,
    operatorProfile: OperatorProfile,
    abilityCatalog: AbilityCatalog,
    brainUrl: String,
    onBrainUrlChange: (String) -> Unit,
    pairingToken: String,
    onPairingTokenChange: (String) -> Unit,
    brainConfigured: Boolean,
    pairingPaused: Boolean,
    modelLabel: String,
    voiceFeedback: Boolean,
    onVoiceFeedbackChange: (Boolean) -> Unit,
    localFirst: Boolean,
    onLocalFirstChange: (Boolean) -> Unit,
    logs: List<String>,
    statusMessage: String,
    overlayRunning: Boolean,
    overlayPermission: Boolean,
    request: HeadquartersRequest?,
    onRequestHandled: () -> Unit,
    onProfileChange: (OperatorProfile) -> Unit,
    onSaveConnection: () -> Unit,
    onToggleOverlay: () -> Unit,
    onRequestPermissions: (Array<String>) -> Unit,
    onRunRoutine: (String) -> Unit,
    onUseCommand: (String) -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    var selectedTool by rememberSaveable { mutableStateOf<String?>(null) }
    var skillInput by rememberSaveable { mutableStateOf("") }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showProfileEditor by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(request?.nonce) {
        if (request != null) {
            selectedTool = request.tool
            skillInput = request.input
            onRequestHandled()
        }
    }

    if (selectedTool != null) {
        Column(modifier = modifier.fillMaxSize()) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selectedTool = null }) { Text("← Headquarters", color = HudColors.Champagne) }
                Text(selectedTool.orEmpty(), fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Muted)
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (selectedTool) {
                    "Routines" -> RoutineLedger(onRunRoutine)
                    "Personal Desk" -> PersonalDeskLedger()
                    "Profile" -> ProfileLedger(operatorProfile, onEdit = { showProfileEditor = true })
                    "Abilities" -> AbilityMatrixScreen(
                        catalog = abilityCatalog,
                        phoneState = phoneState,
                        brainConfigured = brainConfigured,
                        modifier = Modifier.fillMaxSize(),
                        onUseCommand = onUseCommand,
                        onOpenSetup = { selectedTool = "Setup" }
                    )
                    "Chat" -> ChatScreen(config)
                    "Dashboard" -> DashboardScreen(
                        catalog = abilityCatalog,
                        phoneState = phoneState,
                        brainConfigured = brainConfigured,
                        modifier = Modifier.fillMaxSize()
                    )
                    "Quick tools" -> QuickToolsScreen(config)
                    "Memory" -> MemoryScreen(config)
                    "Skills" -> SkillsScreen(config, initialSkill = "run_code", initialInput = skillInput)
                    "Browser" -> BrowserScreen(config)
                    "YouTube" -> YouTubeScreen(config)
                    "Setup" -> SetupLedger(
                        config = config,
                        phoneState = phoneState,
                        brainUrl = brainUrl,
                        onBrainUrlChange = onBrainUrlChange,
                        pairingToken = pairingToken,
                        onPairingTokenChange = onPairingTokenChange,
                        brainConfigured = brainConfigured,
                        pairingPaused = pairingPaused,
                        modelLabel = modelLabel,
                        voiceFeedback = voiceFeedback,
                        onVoiceFeedbackChange = onVoiceFeedbackChange,
                        localFirst = localFirst,
                        onLocalFirstChange = onLocalFirstChange,
                        overlayRunning = overlayRunning,
                        overlayPermission = overlayPermission,
                        onSaveConnection = onSaveConnection,
                        onToggleOverlay = onToggleOverlay,
                        onRequestPermissions = onRequestPermissions,
                        onStatus = onStatus
                    )
                }
            }
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item("heading") {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    LedgerSectionLabel("Headquarters", "Your phone, workspace and connected tools—without the dock")
                    Text("Everything in its place.", fontFamily = MarcusFonts.Editorial, fontSize = 34.sp, color = HudColors.Ivory)
                }
            }
            item("device") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HudColors.Recessed, RoundedCornerShape(14.dp))
                        .border(1.dp, HudColors.Hairline, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("PHONE ID · FULL VALUE", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, letterSpacing = 0.8.sp, color = HudColors.Muted)
                    SelectionContainer {
                        Text(config.deviceId, fontFamily = MarcusFonts.Mono, fontSize = 13.sp, color = HudColors.Ivory, softWrap = true)
                    }
                    HudButton("Copy Phone ID", onClick = {
                        copyText(context, "Marcus Phone ID", config.deviceId)
                        onStatus("Full Phone ID copied.")
                    })
                }
            }
            item("presence") {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    HeadquartersPresence("BATTERY", if (phoneState.batteryPercent >= 0) "${phoneState.batteryPercent}%" else "—")
                    HeadquartersPresence("NETWORK", phoneState.network)
                    HeadquartersPresence("VOICE", if (voiceFeedback) "On" else "Muted")
                    HeadquartersPresence("PILL", if (overlayRunning) "Active" else "Stopped")
                }
            }
            item("telemetry") {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("LIVE TELEMETRY", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, letterSpacing = 1.sp, color = HudColors.Champagne)
                        TextButton(onClick = { showDiagnostics = true }) { Text("Diagnostics →", color = HudColors.SoftBrass, fontSize = 12.sp) }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .background(HudColors.Recessed, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        TelemetryText("VOL", if (phoneState.volumePercent >= 0) "${phoneState.volumePercent}%" else "—")
                        TelemetryText("BRIGHT", if (phoneState.brightnessPercent >= 0) "${phoneState.brightnessPercent}%" else "—")
                        TelemetryText("DND", if (phoneState.dnd) "ON" else "OFF")
                        TelemetryText("SCREEN", if (phoneState.locked) "LOCKED" else "UNLOCKED")
                        TelemetryText("RAM", if (phoneState.availableMemoryMb >= 0) "${phoneState.availableMemoryMb} MB" else "—")
                        TelemetryText("UPTIME", formatUptime(phoneState.uptimeMinutes))
                        TelemetryText("ANDROID", phoneState.androidVersion.ifBlank { "—" })
                    }
                    Text(phoneState.deviceModel.ifBlank { "Device model not reported" }, fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Muted)
                }
            }
            if (statusMessage.isNotBlank()) item("status") { Text(statusMessage, color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp) }

            item("workspace-label") { LedgerSectionLabel("Workspace") }
            items(workspaceRows(abilityCatalog)) { row ->
                LedgerRow(row.title, row.detail, row.trailing) { selectedTool = row.title }
            }
            item("capability-label") { LedgerSectionLabel("Capabilities") }
            items(capabilityRows(abilityCatalog)) { row ->
                LedgerRow(row.title, row.detail, row.trailing) { selectedTool = row.title }
            }
            item("tools-label") { LedgerSectionLabel("Connected tools", "Existing screens, now reachable without an 11-item dock") }
            items(toolRows) { row ->
                LedgerRow(row.title, row.detail, row.trailing) { selectedTool = row.title }
            }
            item("system-label") { LedgerSectionLabel("System") }
            item("setup") { LedgerRow("Setup", "Pairing, model status, voice, local-first, assistant and each permission once", if (pairingPaused) "Attention" else "Ready") { selectedTool = "Setup" } }
            item("footer") {
                Text("Implementation labels describe code paths, not guaranteed real-world outcomes. Disconnected connectors remain labeled as setup or unavailable.", color = HudColors.Muted, fontSize = 11.sp, lineHeight = 17.sp)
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
    if (showDiagnostics) {
        ModalBottomSheet(
            onDismissRequest = { showDiagnostics = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = HudColors.Graphite,
            contentColor = HudColors.Ivory
        ) {
            DiagnosticsSheet(config, phoneState, modelLabel, logs)
        }
    }
}

private data class LedgerRowData(val title: String, val detail: String, val trailing: String)

private fun workspaceRows(catalog: AbilityCatalog) = listOf(
    LedgerRowData("Routines", "Preview exact steps, then run an on-phone routine", "Open"),
    LedgerRowData("Personal Desk", "Follow-ups, encrypted notes, focus planning and documents", "Open"),
    LedgerRowData("Profile", "Display name, interface title and voice locale", "Edit")
)

private fun capabilityRows(catalog: AbilityCatalog) = listOf(
    LedgerRowData("Abilities", "${catalog.counts.total} searchable entries · ${catalog.counts.ready} ready · ${catalog.counts.setup} needing setup", "Search"),
    LedgerRowData("Skills", "Utility, phone, web, AI, productivity and the explicit code runner", "Open")
)

private val toolRows = listOf(
    LedgerRowData("Chat", "Existing multi-turn Brain chat", "Open"),
    LedgerRowData("Dashboard", "Existing agent tool index", "Open"),
    LedgerRowData("Quick tools", "Existing deterministic device tools", "Open"),
    LedgerRowData("Memory", "Existing device-scoped memory controls", "Open"),
    LedgerRowData("Browser", "Existing authenticated browser tools", "Open"),
    LedgerRowData("YouTube", "Existing search and handoff controls", "Open")
)

@Composable
private fun LedgerRow(title: String, detail: String, trailing: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .tactileClickable(onClick = onClick)
            .padding(vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = HudColors.Ivory, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = HudColors.Ash, fontSize = 11.sp, lineHeight = 16.sp)
        }
        Text("$trailing  →", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Champagne, modifier = Modifier.padding(start = 10.dp))
    }
    HorizontalDivider(color = HudColors.Hairline)
}

@Composable
private fun HeadquartersPresence(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontFamily = MarcusFonts.Mono, fontSize = 7.sp, color = HudColors.Muted)
        Text(value, fontFamily = MarcusFonts.Mono, fontSize = 10.sp, color = HudColors.SoftBrass, maxLines = 1)
    }
}

@Composable
private fun TelemetryText(label: String, value: String) {
    Text("$label  $value", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Ash, maxLines = 1)
}

@Composable
private fun RoutineLedger(onRunRoutine: (String) -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { RoutineDeck() }
        item { LedgerSectionLabel("Command routines", "Review the exact request and requirements before running") }
        items(routineRows) { routine ->
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(routine.name, color = HudColors.Ivory, fontWeight = FontWeight.Medium)
                    HudButton("Run", { onRunRoutine(routine.command) }, primary = true)
                }
                Text(routine.steps, fontFamily = MarcusFonts.Mono, fontSize = 10.sp, color = HudColors.Champagne)
                Text(routine.command, color = HudColors.Ash, fontSize = 11.sp)
                Text(routine.requirements, color = HudColors.Muted, fontSize = 10.sp)
                HorizontalDivider(color = HudColors.Hairline)
            }
        }
    }
}

private data class RoutineRow(val name: String, val command: String, val steps: String, val requirements: String)
private val routineRows = listOf(
    RoutineRow("Focus sprint", "Turn on Do Not Disturb, then set brightness to 30%, then set volume to 20%", "DND ON → BRIGHTNESS 30% → MEDIA VOLUME 20%", "Needs DND + system-settings access"),
    RoutineRow("Reading light", "Set brightness to 80%, then turn off Do Not Disturb", "BRIGHTNESS 80% → DND OFF", "Needs DND + system-settings access"),
    RoutineRow("Wind down", "Turn on Do Not Disturb, then set brightness to 10%, then mute", "DND ON → BRIGHTNESS 10% → MUTE", "Ringer changes can be manufacturer-restricted"),
    RoutineRow("Morning briefing", "Daily briefing", "BATTERY + UNREAD + TODAY'S TASKS", "Requires paired Brain; unknown telemetry is labeled"),
    RoutineRow("System diagnostic", "Status report", "LIVE TELEMETRY + PERMISSION MATRIX", "Runs on-phone; changes no settings")
)

@Composable
private fun PersonalDeskLedger() {
    val context = LocalContext.current
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HudColors.Graphite, RoundedCornerShape(14.dp))
                    .border(1.dp, HudColors.Hairline, RoundedCornerShape(14.dp))
                    .tactileClickable { context.startActivity(Intent(context, com.jarvis.agent.inbox.FollowActivity::class.java)) }
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Follow-ups", color = HudColors.Ivory, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    Text("Kya baaki hai? Open the existing shared-text inbox.", color = HudColors.Ash, fontSize = 12.sp)
                }
                Text("OPEN →", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Champagne)
            }
        }
        item { DeskCard() }
        item { WriterCard() }
    }
}

@Composable
private fun ProfileLedger(profile: OperatorProfile, onEdit: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            HudGlassCard {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    LedgerSectionLabel("Personal profile")
                    TextButton(onClick = onEdit) { Text("Edit", color = HudColors.Champagne) }
                }
                Text(profile.name, fontFamily = MarcusFonts.Editorial, fontSize = 32.sp, color = HudColors.Ivory)
                if (profile.callSign.isNotBlank()) {
                    Text(profile.callSign, fontFamily = MarcusFonts.Mono, fontSize = 11.sp, color = HudColors.Champagne)
                }
                Text(profile.title, color = HudColors.SoftBrass, fontSize = 14.sp)
                HorizontalDivider(color = HudColors.Hairline)
                DiagnosticRow("Voice locale", profile.language)
                Text("Saved on this phone and sent only as display data with commands. This is not a login, biometric identity, or affiliation credential.", color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
    }
}

@Composable
private fun SetupLedger(
    config: MarcusConfig,
    phoneState: StarkPhoneState,
    brainUrl: String,
    onBrainUrlChange: (String) -> Unit,
    pairingToken: String,
    onPairingTokenChange: (String) -> Unit,
    brainConfigured: Boolean,
    pairingPaused: Boolean,
    modelLabel: String,
    voiceFeedback: Boolean,
    onVoiceFeedbackChange: (Boolean) -> Unit,
    localFirst: Boolean,
    onLocalFirstChange: (Boolean) -> Unit,
    overlayRunning: Boolean,
    overlayPermission: Boolean,
    onSaveConnection: () -> Unit,
    onToggleOverlay: () -> Unit,
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    var showToken by rememberSaveable { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { AssistantSetup() }
        item {
            HudGlassCard(accent = if (pairingPaused) HudColors.Amber else HudColors.Hairline) {
                LedgerSectionLabel("Cloud pairing", "Authenticated Brain registration; local diagnostics work without it")
                DiagnosticRow("Connection", if (pairingPaused) "Paused or not configured" else "Configured")
                DiagnosticRow("Model", modelLabel)
                OutlinedTextField(
                    value = brainUrl,
                    onValueChange = onBrainUrlChange,
                    label = { Text("Brain URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = MarcusFieldColors()
                )
                Text("Use the full Phone ID at the top of Headquarters for device mapping.", color = HudColors.Ash, fontSize = 11.sp)
                OutlinedTextField(
                    value = pairingToken,
                    onValueChange = onPairingTokenChange,
                    label = { Text("Pairing token") },
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = MarcusFieldColors()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudButton(if (showToken) "Hide token" else "Show token", { showToken = !showToken }, modifier = Modifier.weight(1f))
                    HudButton("Copy token", {
                        if (pairingToken.isBlank()) onStatus("Pairing token is empty.")
                        else {
                            copyText(context, "Marcus Pairing Token", pairingToken)
                            onStatus("Pairing token copied. Keep it private.")
                        }
                    }, modifier = Modifier.weight(1f))
                }
                Text("Token sirf apne device par dikhayein/copy karein. Chat, screenshot, logs ya public form me share na karein.", color = HudColors.Amber, fontSize = 11.sp, lineHeight = 16.sp)
                HudButton("Save & Connect", onSaveConnection, primary = true, modifier = Modifier.fillMaxWidth())
                Text("Registration acceptance and heartbeat acknowledgement are tracked separately.", color = HudColors.Muted, fontSize = 10.sp)
            }
        }
        item {
            HudGlassCard {
                LedgerSectionLabel("Preferences")
                PreferenceSwitch("Voice feedback", "Android text-to-speech for responses", voiceFeedback, onVoiceFeedbackChange)
                PreferenceSwitch("Local-first safe commands", "Recognized timers, volume, brightness, DND, flashlight and navigation stay on-phone when possible", localFirst, onLocalFirstChange)
            }
        }
        item {
            HudGlassCard {
                LedgerSectionLabel("Floating Marcus pill", "User-initiated foreground overlay; Android can still restrict or stop background work")
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Display over other apps", color = HudColors.Ivory, fontWeight = FontWeight.Medium)
                        Text(
                            when {
                                overlayRunning -> "Foreground pill active"
                                overlayPermission -> "Permission granted · pill stopped"
                                else -> "Permission needed · tap the switch to open settings"
                            },
                            color = if (overlayRunning) HudColors.Sage else HudColors.Ash,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = overlayRunning,
                        onCheckedChange = { onToggleOverlay() },
                        colors = SwitchDefaults.colors(checkedThumbColor = HudColors.Champagne, checkedTrackColor = HudColors.ChampagneDim, uncheckedThumbColor = HudColors.Ash, uncheckedTrackColor = HudColors.Recessed)
                    )
                }
            }
        }
        item {
            HudGlassCard {
                LedgerSectionLabel("Android access", "Each permission appears once. Granted rows open the relevant system settings for review.")
                HudPermRow("SMS & phone call", phoneState.sms && phoneState.phone) {
                    onRequestPermissions(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE))
                }
                HudPermRow("Camera & flashlight", phoneState.camera) { onRequestPermissions(arrayOf(Manifest.permission.CAMERA)) }
                HudPermRow("Microphone", phoneState.microphone) { onRequestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO)) }
                HudPermRow("Posted notifications", phoneState.notifications) {
                    if (Build.VERSION.SDK_INT >= 33) onRequestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }
                HudPermRow("Accessibility service", MarcusAccessibilityService.isReady()) { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                HudPermRow("Notification access", MarcusNotificationService.isReady()) { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                HudPermRow("Unrestricted battery", phoneState.batteryUnrestricted) {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
                    }.onFailure { onStatus("Battery settings are unavailable on this device: ${it.message}") }
                }
                HudPermRow("Do Not Disturb access", phoneState.dndAccess) { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                HudPermRow("Modify system settings", phoneState.brightnessAccess) {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
                }
            }
        }
    }
}

@Composable
private fun PreferenceSwitch(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = HudColors.Ivory, fontWeight = FontWeight.Medium)
            Text(detail, color = HudColors.Ash, fontSize = 11.sp, lineHeight = 16.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedThumbColor = HudColors.Champagne, checkedTrackColor = HudColors.ChampagneDim))
    }
    HorizontalDivider(color = HudColors.Hairline)
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(label, color = HudColors.Ash, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(value.ifBlank { "Not reported" }, fontFamily = MarcusFonts.Mono, fontSize = 11.sp, color = HudColors.SoftBrass, modifier = Modifier.weight(1.4f), softWrap = true)
    }
    HorizontalDivider(color = HudColors.Hairline)
}

@Composable
private fun DiagnosticsSheet(config: MarcusConfig, state: StarkPhoneState, modelLabel: String, logs: List<String>) {
    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Diagnostics", fontFamily = MarcusFonts.Editorial, fontSize = 30.sp, color = HudColors.Ivory)
        Text("Actual Android snapshot · no simulated values", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Muted)
        DiagnosticRow("Phone ID", config.deviceId)
        DiagnosticRow("Device", state.deviceModel.ifBlank { "Not reported" })
        DiagnosticRow("Android", state.androidVersion.ifBlank { "Not reported" })
        DiagnosticRow("Model", modelLabel)
        DiagnosticRow("Battery", if (state.batteryPercent >= 0) "${state.batteryPercent}%" else "Not reported")
        DiagnosticRow("Charging", if (state.charging) "Yes" else "No")
        DiagnosticRow("Battery temperature", state.batteryTemperatureC?.let { "$it°C" } ?: "Not reported")
        DiagnosticRow("Network", state.network)
        DiagnosticRow("Media volume", if (state.volumePercent >= 0) "${state.volumePercent}%" else "Not reported")
        DiagnosticRow("Brightness", if (state.brightnessPercent >= 0) "${state.brightnessPercent}%" else "Not reported")
        DiagnosticRow("Do Not Disturb", if (state.dnd) "On" else "Off")
        DiagnosticRow("Screen", if (state.locked) "Locked" else "Unlocked")
        DiagnosticRow("Active app", state.activeApp.ifBlank { "Not reported" })
        DiagnosticRow("Available memory", if (state.availableMemoryMb >= 0) "${state.availableMemoryMb} MB" else "Not reported")
        DiagnosticRow("Uptime", formatUptime(state.uptimeMinutes))
        Text("RECENT LOCAL ACTIVITY", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Champagne, modifier = Modifier.padding(top = 12.dp))
        if (logs.isEmpty()) Text("No local log entries in this process.", color = HudColors.Muted, fontSize = 12.sp)
        logs.forEach { line -> Text(line, fontFamily = MarcusFonts.Mono, fontSize = 10.sp, color = HudColors.Ash, lineHeight = 15.sp) }
    }
}

@Composable
private fun OperatorProfileDialog(initial: OperatorProfile, onDismiss: () -> Unit, onSave: (OperatorProfile) -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HudColors.Graphite,
        title = { Text("Personal profile", color = HudColors.Ivory, fontFamily = MarcusFonts.Editorial, fontSize = 26.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = draft.name, onValueChange = { draft = draft.copy(name = it.take(40)) }, label = { Text("Name / how Marcus addresses you") }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = MarcusFieldColors())
                OutlinedTextField(value = draft.callSign, onValueChange = { draft = draft.copy(callSign = it.take(24)) }, label = { Text("Short label (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = MarcusFieldColors())
                OutlinedTextField(value = draft.title, onValueChange = { draft = draft.copy(title = it.take(60)) }, label = { Text("Interface title") }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = MarcusFieldColors())
                Text("VOICE LOCALE", fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = HudColors.Champagne)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("en-IN", "en-GB", "en-US", "hi-IN").forEach { locale ->
                        HudButton(locale, { draft = draft.copy(language = locale) }, primary = draft.language == locale)
                    }
                }
                Text("Display data only. No password, biometric template, or affiliation credential is stored.", fontSize = 11.sp, color = HudColors.Ash)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(draft) }, enabled = draft.name.isNotBlank()) { Text("Save", color = HudColors.Champagne) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = HudColors.Ash) } }
    )
}

private fun copyText(context: Context, label: String, value: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
}

private fun formatUptime(minutes: Long): String {
    if (minutes < 0) return "—"
    val hours = minutes / 60
    val days = hours / 24
    return if (days > 0) "${days}d ${hours % 24}h" else "${hours}h ${minutes % 60}m"
}
