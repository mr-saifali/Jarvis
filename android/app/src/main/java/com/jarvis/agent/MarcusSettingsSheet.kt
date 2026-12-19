package com.jarvis.agent

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusThemeMode
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.service.StarkPhoneState

internal enum class MarcusSettingsPage(val label: String) {
    MEMORY("Memory"),
    AUTOMATION("Automation"),
    CONNECTIONS("Connections"),
    BRIEF("Brief")
}

/** Full-screen, four-destination settings space; chat remains the app's home. */
@Composable
fun MarcusSettingsSheet(
    config: MarcusConfig,
    phoneState: StarkPhoneState,
    pairingPaused: Boolean,
    overlayRunning: Boolean,
    operatorProfile: OperatorProfile,
    busy: Boolean,
    statusMessage: String,
    themeMode: MarcusThemeMode,
    onThemeModeChange: (MarcusThemeMode) -> Unit,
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
    BackHandler(onBack = onDismiss)
    var selectedName by rememberSaveable { mutableStateOf(MarcusSettingsPage.MEMORY.name) }
    val selected = MarcusSettingsPage.values().firstOrNull { it.name == selectedName }
        ?: MarcusSettingsPage.MEMORY
    fun open(page: MarcusSettingsPage) {
        selectedName = page.name
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MarcusColors.current.background)
            .systemBarsPadding()
            .imePadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onDismiss) {
                Text("‹ Chat", color = MarcusColors.current.accent, fontSize = 14.sp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Settings", color = MarcusColors.current.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text("Your Marcus agent", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
            }
            Spacer(modifier = Modifier.width(64.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MarcusThemeMode.values().forEach { mode ->
                val active = mode == themeMode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) MarcusColors.current.accent else MarcusColors.current.surfaceVariant)
                        .clickable { onThemeModeChange(mode) }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        mode.label,
                        color = if (active) MarcusColors.current.onAccent else MarcusColors.current.secondaryText,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            MarcusSettingsPage.values().forEach { page ->
                val active = page == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) MarcusColors.current.surface else MarcusColors.current.background)
                        .clickable { open(page) }
                        .padding(vertical = 10.dp, horizontal = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        page.label,
                        color = if (active) MarcusColors.current.accent else MarcusColors.current.secondaryText,
                        fontSize = 11.sp,
                        maxLines = 1,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
        HorizontalDivider(color = MarcusColors.current.outline)
        if (statusMessage.isNotBlank()) {
            Text(
                statusMessage,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                color = MarcusColors.current.warning,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (selected) {
                MarcusSettingsPage.MEMORY -> MemoryPage(
                    config = config,
                    enabled = !busy,
                    onOpenConnections = { open(MarcusSettingsPage.CONNECTIONS) }
                )
                MarcusSettingsPage.AUTOMATION -> AutomationPage(
                    config = config,
                    operatorProfile = operatorProfile,
                    enabled = !busy,
                    onOpenConnections = { open(MarcusSettingsPage.CONNECTIONS) }
                )
                MarcusSettingsPage.CONNECTIONS -> ConnectionsPage(
                    config = config,
                    phoneState = phoneState,
                    pairingPaused = pairingPaused,
                    overlayRunning = overlayRunning,
                    operatorProfile = operatorProfile,
                    busy = busy,
                    onSaveConnection = onSaveConnection,
                    onDownloadPairingJson = onDownloadPairingJson,
                    onPairNow = onPairNow,
                    onProfileChange = onProfileChange,
                    onVoiceFeedbackChange = onVoiceFeedbackChange,
                    onLocalFirstChange = onLocalFirstChange,
                    onToggleOverlay = onToggleOverlay,
                    onRequestPermissions = onRequestPermissions,
                    onStatus = onStatus,
                    onStopVoice = onStopVoice
                )
                MarcusSettingsPage.BRIEF -> BriefPage(
                    config = config,
                    enabled = !busy,
                    onOpenConnections = { open(MarcusSettingsPage.CONNECTIONS) }
                )
            }
        }
    }
}
