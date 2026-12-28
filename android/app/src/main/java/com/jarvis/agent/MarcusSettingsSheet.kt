package com.jarvis.agent

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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
 * Full-screen settings (v3.18 "living" redesign): drifting aurora behind
 * glass surfaces, a hero card with live system chips + readiness ring, a
 * sliding appearance control, gradient section tabs and springy page
 * transitions. Page bodies live in MarcusSettingsPages.kt; behaviour unchanged.
 */
@Composable
fun MarcusSettingsSheet(
    config: MarcusConfig,
    phoneState: StarkPhoneState,
    pairingPaused: Boolean,
    overlayRunning: Boolean,
    operatorProfile: OperatorProfile,
    busy: Boolean,
    status: SettingsStatus,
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
    onStatus: (String, Boolean) -> Unit,
    onStopVoice: () -> Unit,
    onNewChat: () -> Unit
) {
    val palette = MarcusColors.current
    val haptics = LocalHapticFeedback.current
    val dark = palette.background.luminance() < 0.5f
    BackHandler(onBack = onDismiss)

    var selectedName by rememberSaveable { mutableStateOf(MarcusSettingsPage.MEMORY.name) }
    val selected = MarcusSettingsPage.values().firstOrNull { it.name == selectedName }
        ?: MarcusSettingsPage.MEMORY
    fun open(page: MarcusSettingsPage) {
        selectedName = page.name
    }

    Box(modifier = Modifier.fillMaxSize().background(palette.background)) {
        AuroraBackdrop(dark = dark, intensity = if (busy) 1.4f else 1f)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .marcusSafeInsetPadding()
        ) {
            // Top bar: glass back button, title, New chat pill.
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(palette.surface.copy(alpha = 0.75f))
                        .border(1.dp, palette.outline.copy(alpha = 0.7f), CircleShape)
                        .tactileClickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to chat",
                        tint = palette.text,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Settings",
                        color = palette.text,
                        fontSize = 24.sp,
                        lineHeight = 29.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Tune how Marcus lives on your phone",
                        color = palette.mutedText,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
                val pill = RoundedCornerShape(999.dp)
                Row(
                    modifier = Modifier
                        .clip(pill)
                        .background(palette.surface.copy(alpha = 0.75f))
                        .border(1.dp, Brush.linearGradient(MarcusBrand.linear), pill)
                        .tactileClickable(enabled = !busy) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onNewChat()
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = palette.text, modifier = Modifier.size(16.dp))
                    Text("New chat", color = palette.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SettingsHero(
                    name = operatorProfile.name,
                    title = operatorProfile.title,
                    working = busy,
                    islandOn = overlayRunning,
                    micOn = phoneState.microphone && !config.globalMicMuted,
                    wakeOn = config.islandWakeListening && !config.globalMicMuted,
                    brainOn = !pairingPaused
                )
                SlidingSegmented(
                    options = MarcusThemeMode.values().toList(),
                    selected = themeMode,
                    label = { it.label },
                    icon = { mode ->
                        when (mode) {
                            MarcusThemeMode.SYSTEM -> Icons.Filled.BrightnessAuto
                            MarcusThemeMode.LIGHT -> Icons.Filled.LightMode
                            MarcusThemeMode.DARK -> Icons.Filled.DarkMode
                        }
                    },
                    onSelect = onThemeModeChange,
                    modifier = Modifier.fillMaxWidth().riseIn(delayMs = 60)
                )
            }

            Box(modifier = Modifier.riseIn(delayMs = 120)) {
                LivingTabBar(selected = selected, onSelect = { open(it) })
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, MarcusBrand.violet.copy(alpha = 0.45f), MarcusBrand.magenta.copy(alpha = 0.45f), Color.Transparent)
                        )
                    )
            )

            AnimatedVisibility(
                visible = status.message.isNotBlank(),
                enter = fadeIn(tween(220)) + expandVertically(tween(260, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(160)) + shrinkVertically(tween(200))
            ) {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    StatusBanner(
                        text = status.message,
                        isError = status.isError,
                        onDismiss = { onStatus("", false) }
                    )
                }
            }

            AnimatedContent(
                targetState = selected,
                transitionSpec = {
                    val direction = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                    (fadeIn(animationSpec = tween(260, delayMillis = 40)) +
                        scaleIn(initialScale = 0.97f, animationSpec = tween(320, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(animationSpec = tween(320, easing = FastOutSlowInEasing)) { direction * it / 5 }) togetherWith
                        (fadeOut(animationSpec = tween(160)) +
                            scaleOut(targetScale = 0.97f, animationSpec = tween(200)) +
                            slideOutHorizontally(animationSpec = tween(200)) { -direction * it / 6 })
                },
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
                        enabled = !busy,
                        onOpenConnections = { open(MarcusSettingsPage.CONNECTIONS) }
                    )
                    MarcusSettingsPage.CONNECTIONS -> ConnectionsPage(
                        config = config,
                        phoneState = phoneState,
                        pairingPaused = pairingPaused,
                        operatorProfile = operatorProfile,
                        busy = busy,
                        onSaveConnection = onSaveConnection,
                        onDownloadPairingJson = onDownloadPairingJson,
                        onPairNow = onPairNow,
                        onProfileChange = onProfileChange,
                        onVoiceFeedbackChange = onVoiceFeedbackChange,
                        onLocalFirstChange = onLocalFirstChange,
                        onRequestPermissions = onRequestPermissions,
                        onStatus = onStatus
                    )
                    MarcusSettingsPage.BRIEF -> BriefPage(
                        config = config,
                        enabled = !busy,
                        onOpenConnections = { open(MarcusSettingsPage.CONNECTIONS) }
                    )
                    MarcusSettingsPage.ISLAND -> IslandPage(
                        config = config,
                        phoneState = phoneState,
                        overlayRunning = overlayRunning,
                        onToggleOverlay = onToggleOverlay,
                        onRequestPermissions = onRequestPermissions,
                        onStatus = onStatus,
                        onStopVoice = onStopVoice
                    )
                }
            }
        }
    }
}
