package com.jarvis.agent

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusThemeMode
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.service.StarkPhoneState

internal enum class MarcusSettingsPage(val label: String, val icon: ImageVector) {
    MEMORY("Memory", Icons.Filled.Memory),
    AUTOMATION("Automation", Icons.Filled.Schedule),
    CONNECTIONS("Connections", Icons.Filled.Link),
    BRIEF("Brief", Icons.Filled.WbSunny),
    ISLAND("Island", Icons.Filled.Terminal)
}

/**
 * Full-screen settings page (v3): back button, appearance segmented control,
 * icon tab pills, and an animated page area. Chat stays the home destination.
 * Page bodies live in MarcusSettingsPages.kt with unchanged behaviour.
 */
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
    onStopVoice: () -> Unit,
    sandboxMode: Boolean,
    sandboxStatusLabel: String,
    onSandboxModeChange: (Boolean) -> Unit,
    onNewChat: () -> Unit
) {
    val palette = MarcusColors.current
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
            .background(palette.background)
            .systemBarsPadding()
            .imePadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to chat",
                    tint = palette.text,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.padding(start = 4.dp)) {
                Text(
                    "Settings",
                    color = palette.text,
                    fontSize = 20.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Memory, automation and connections",
                    color = palette.secondaryText,
                    fontSize = 12.sp
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Appearance",
                modifier = Modifier.weight(1f),
                color = palette.secondaryText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Surface(shape = RoundedCornerShape(999.dp), color = palette.surfaceVariant) {
                Row(modifier = Modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    MarcusThemeMode.values().forEach { mode ->
                        val active = mode == themeMode
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (active) palette.accent else palette.surfaceVariant)
                                .clickable { onThemeModeChange(mode) }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                mode.label,
                                color = if (active) palette.onAccent else palette.secondaryText,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "Chat",
                color = palette.secondaryText,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = palette.surface,
                border = BorderStroke(1.dp, palette.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Terminal,
                            contentDescription = null,
                            tint = palette.text,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp)
                        ) {
                            Text(
                                "Terminal mode",
                                color = palette.text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                if (sandboxMode) {
                                    sandboxStatusLabel
                                } else {
                                    "Run isolated Linux sandbox commands"
                                },
                                color = palette.secondaryText,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }
                        Switch(
                            checked = sandboxMode,
                            onCheckedChange = onSandboxModeChange,
                            enabled = !busy
                        )
                    }
                    HorizontalDivider(
                        color = palette.outline,
                        modifier = Modifier.padding(start = 46.dp)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) { onNewChat() }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                            tint = palette.text,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(1.dp)
                        ) {
                            Text(
                                "New chat",
                                color = palette.text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "Clear this conversation",
                                color = palette.secondaryText,
                                fontSize = 12.sp
                            )
                        }
                        Text(
                            "Clear",
                            color = palette.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MarcusSettingsPage.values().forEach { page ->
                val active = page == selected
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (active) palette.accent else palette.surfaceVariant,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { open(page) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(
                            imageVector = page.icon,
                            contentDescription = null,
                            tint = if (active) palette.onAccent else palette.secondaryText,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            page.label,
                            color = if (active) palette.onAccent else palette.secondaryText,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = palette.outline)

        if (statusMessage.isNotBlank()) {
            val lowered = statusMessage.lowercase()
            val isError = listOf("not confirmed", "could not", "failed", "not granted", "unavailable", "missing", "disabled")
                .any { lowered.contains(it) }
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                StatusBanner(
                    text = statusMessage,
                    isError = isError,
                    onDismiss = { onStatus("") }
                )
            }
        }

        AnimatedContent(
            targetState = selected,
            transitionSpec = { fadeIn(animationSpec = tween(180)) togetherWith fadeOut(animationSpec = tween(180)) },
            label = "settings-page",
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) { page ->
            when (page) {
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
                MarcusSettingsPage.ISLAND -> IslandPage(
                    config = config,
                    phoneState = phoneState,
                    onRequestPermissions = onRequestPermissions,
                    onStatus = onStatus,
                    onStopVoice = onStopVoice
                )
            }
        }
    }
}
