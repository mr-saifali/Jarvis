package com.jarvis.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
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
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.quick.AssistantSetup
import com.jarvis.agent.service.MarcusAccessibilityService
import com.jarvis.agent.service.MarcusNotificationService
import com.jarvis.agent.service.StarkPhoneState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarcusSettingsSheet(
    config: MarcusConfig,
    phoneState: StarkPhoneState,
    pairingPaused: Boolean,
    overlayRunning: Boolean,
    operatorProfile: OperatorProfile,
    busy: Boolean,
    statusMessage: String,
    onDismiss: () -> Unit,
    onSaveConnection: (String, String) -> Unit,
    onDownloadPairingJson: () -> Unit,
    onPairNow: () -> Unit,
    onProfileChange: (OperatorProfile) -> Unit,
    onVoiceFeedbackChange: (Boolean) -> Unit,
    onLocalFirstChange: (Boolean) -> Unit,
    onToggleOverlay: () -> Unit,
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String) -> Unit,
    onStopVoice: () -> Unit
) {
    val context = LocalContext.current
    var brainUrl by remember { mutableStateOf(config.brainUrl) }
    var pairingToken by remember { mutableStateOf(config.pairingToken) }
    var showToken by remember { mutableStateOf(false) }
    var voiceFeedback by remember { mutableStateOf(config.voiceFeedback) }
    var localFirst by remember { mutableStateOf(config.localFirst) }
    var profileExpanded by rememberSaveable { mutableStateOf(false) }
    var assistantExpanded by rememberSaveable { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var moreExpanded by rememberSaveable { mutableStateOf(false) }
    var profileDraft by remember(operatorProfile) { mutableStateOf(operatorProfile) }

    // Saved connection changes update the advanced drafts without overwriting unrelated edits.
    LaunchedEffect(config.brainUrl, config.pairingToken) {
        brainUrl = config.brainUrl
        pairingToken = config.pairingToken
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = HudColors.Carbon
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Settings", color = HudColors.Ivory, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                        Text("Pairing and device access", color = HudColors.Ash, fontSize = 12.sp)
                    }
                    TextButton(onClick = onDismiss) { Text("Done", color = HudColors.Champagne) }
                }
            }
            if (statusMessage.isNotBlank()) {
                item {
                    Text(
                        statusMessage,
                        modifier = Modifier.fillMaxWidth(),
                        color = HudColors.Amber,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
            }
            item {
                SettingsSection(
                    title = "Brain pairing",
                    detail = "Needed for cloud commands. Recognized on-device requests can work without it."
                ) {
                    Text(
                        if (pairingPaused) "Not paired or pairing needs attention" else "Paired with Brain; reachability is not guaranteed",
                        color = if (pairingPaused) HudColors.Amber else HudColors.Ash,
                        fontSize = 12.sp
                    )
                    Text("Device ID", color = HudColors.Ash, fontSize = 11.sp)
                    Text(
                        config.deviceId,
                        color = HudColors.SoftBrass,
                        fontFamily = MarcusFonts.Mono,
                        fontSize = 11.sp
                    )
                    HudButton(
                        "Download JSON",
                        onDownloadPairingJson,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && config.pairingToken.isNotBlank()
                    )
                    Text(
                        "Save the private JSON, merge this phone’s entry into Vercel JARVIS_DEVICE_TOKENS (keep other phones), then redeploy.",
                        color = HudColors.Muted,
                        fontSize = 10.sp,
                        lineHeight = 15.sp
                    )
                    HudButton(
                        "Pair now",
                        onPairNow,
                        modifier = Modifier.fillMaxWidth(),
                        primary = true,
                        enabled = !busy && config.pairingToken.isNotBlank()
                    )
                    Text(
                        "Pair now checks the exact Device ID/token with Brain. Device actions still need their permissions.",
                        color = HudColors.Muted,
                        fontSize = 10.sp,
                        lineHeight = 15.sp
                    )
                    TextButton(onClick = { advancedExpanded = !advancedExpanded }) {
                        Text(
                            if (advancedExpanded) "Hide advanced" else "Advanced / self-hosted",
                            color = HudColors.Champagne
                        )
                    }
                    if (advancedExpanded) {
                        OutlinedTextField(
                            value = brainUrl,
                            onValueChange = { brainUrl = it },
                            enabled = !busy,
                            label = { Text("Brain URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = MarcusFieldColors()
                        )
                        Text(
                            "Default is Marcus Cloud. A saved custom URL still wins; tap Save & connect to use edits.",
                            color = HudColors.Muted,
                            fontSize = 10.sp,
                            lineHeight = 15.sp
                        )
                        OutlinedTextField(
                            value = pairingToken,
                            onValueChange = { pairingToken = it },
                            enabled = !busy,
                            label = { Text("Pairing token") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                            colors = MarcusFieldColors()
                        )
                        TextButton(onClick = { showToken = !showToken }) {
                            Text(if (showToken) "Hide token" else "Show token", color = HudColors.Ash)
                        }
                        HudButton(
                            if (brainUrl.isBlank() && pairingToken.isBlank()) "Remove pairing" else "Save & connect",
                            {
                                val removingPairing = brainUrl.isBlank() && pairingToken.isBlank()
                                onSaveConnection(brainUrl, pairingToken)
                                if (removingPairing) brainUrl = MarcusConfig.DEFAULT_BRAIN_URL
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy
                        )
                        Text(
                            "Clear both fields and tap Remove pairing to clear the token and restore the default URL.",
                            color = HudColors.Muted,
                            fontSize = 10.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
            item {
                TextButton(onClick = { moreExpanded = !moreExpanded }) {
                    Text(
                        if (moreExpanded) "Hide more settings" else "More settings",
                        color = HudColors.Champagne
                    )
                }
            }
            if (moreExpanded) {
            item {
                SettingsSection("Preferences") {
                    MarcusPreferenceSwitch(
                        "Voice feedback",
                        "Android text-to-speech for responses",
                        voiceFeedback,
                        { voiceFeedback = it; onVoiceFeedbackChange(it) }
                    )
                    MarcusPreferenceSwitch(
                        "Local-first safe commands",
                        "Recognized phone commands stay on-device when possible",
                        localFirst,
                        { localFirst = it; onLocalFirstChange(it) }
                    )
                    TextButton(onClick = onStopVoice) { Text("Stop current voice", color = HudColors.Ash) }
                }
            }
            item {
                SettingsSection("Floating Marcus", "Optional foreground overlay; Android can still restrict background work") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Display over other apps", color = HudColors.Ivory, fontWeight = FontWeight.Medium)
                            Text(
                                when {
                                    overlayRunning -> "Foreground pill active"
                                    phoneState.overlay -> "Permission granted · pill stopped"
                                    else -> "Permission needed · the switch opens system settings"
                                },
                                color = HudColors.Ash,
                                fontSize = 11.sp
                            )
                        }
                        Switch(
                            checked = overlayRunning,
                            onCheckedChange = { onToggleOverlay() },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = HudColors.Champagne,
                                checkedTrackColor = HudColors.ChampagneDim,
                                uncheckedThumbColor = HudColors.Ash,
                                uncheckedTrackColor = HudColors.Recessed
                            )
                        )
                    }
                }
            }
            }
            item { DeviceAccessSection(phoneState, onRequestPermissions, onStatus, context) }
            if (moreExpanded) {
            item {
                SettingsSection("Personal profile", "Display data only; never a password or biometric credential") {
                    TextButton(onClick = { profileExpanded = !profileExpanded }) {
                        Text(if (profileExpanded) "Hide profile" else "Edit profile", color = HudColors.Champagne)
                    }
                    if (profileExpanded) {
                        ProfileFields(profileDraft, { profileDraft = it }, busy) { onProfileChange(profileDraft) }
                    }
                }
            }
            item {
                SettingsSection("Assistant shortcut") {
                    TextButton(onClick = { assistantExpanded = !assistantExpanded }) {
                        Text(if (assistantExpanded) "Hide assistant setup" else "Open assistant setup", color = HudColors.Champagne)
                    }
                    if (assistantExpanded) AssistantSetup()
                }
            }
            }
        }
    }
}

@Composable
private fun SettingsSection(title: String, detail: String? = null, content: @Composable ColumnScope.() -> Unit) {
    HudGlassCard {
        LedgerSectionLabel(title, detail)
        content()
    }
}

@Composable
private fun MarcusPreferenceSwitch(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = HudColors.Ivory, fontWeight = FontWeight.Medium)
            Text(detail, color = HudColors.Ash, fontSize = 11.sp, lineHeight = 16.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ProfileFields(
    profile: OperatorProfile,
    onChange: (OperatorProfile) -> Unit,
    busy: Boolean,
    onSave: () -> Unit
) {
    OutlinedTextField(
        value = profile.name,
        onValueChange = { onChange(profile.copy(name = it.take(40))) },
        enabled = !busy,
        label = { Text("Name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = MarcusFieldColors()
    )
    OutlinedTextField(
        value = profile.callSign,
        onValueChange = { onChange(profile.copy(callSign = it.take(24))) },
        enabled = !busy,
        label = { Text("Short label (optional)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = MarcusFieldColors()
    )
    OutlinedTextField(
        value = profile.title,
        onValueChange = { onChange(profile.copy(title = it.take(60))) },
        enabled = !busy,
        label = { Text("Interface title") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = MarcusFieldColors()
    )
    Text("Voice locale", color = HudColors.Ash, fontSize = 11.sp)
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("en-IN", "en-GB", "en-US", "hi-IN").forEach { locale ->
            HudButton(locale, { onChange(profile.copy(language = locale)) }, primary = profile.language == locale)
        }
    }
    HudButton("Save profile", onSave, enabled = !busy && profile.name.isNotBlank(), primary = true)
}

@Composable
private fun DeviceAccessSection(
    state: StarkPhoneState,
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String) -> Unit,
    context: Context
) {
    SettingsSection("Device access", "Granted rows open the relevant system settings for review") {
        HudPermRow("SMS & phone call", state.sms && state.phone) {
            onRequestPermissions(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE))
        }
        HudPermRow("Camera & flashlight", state.camera) { onRequestPermissions(arrayOf(Manifest.permission.CAMERA)) }
        HudPermRow("Microphone", state.microphone) { onRequestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        HudPermRow("Posted notifications", state.notifications) {
            if (Build.VERSION.SDK_INT >= 33) onRequestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        HudPermRow("Accessibility service", MarcusAccessibilityService.isReady()) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        HudPermRow("Notification access", MarcusNotificationService.isReady()) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        HudPermRow("Unrestricted battery", state.batteryUnrestricted) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
            }.onFailure { onStatus("Battery settings are unavailable on this device: ${it.message}") }
        }
        HudPermRow("Do Not Disturb access", state.dndAccess) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        HudPermRow("Modify system settings", state.brightnessAccess) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
        }
    }
}
