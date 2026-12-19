package com.jarvis.agent

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.jarvis.agent.abilities.AbilityCatalog
import com.jarvis.agent.data.JarvisApiClient
import com.jarvis.agent.data.JarvisConfig
import com.jarvis.agent.data.JarvisLogStore
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.service.DeviceActionExecutor
import com.jarvis.agent.service.FloatingChatHeadService
import com.jarvis.agent.service.JarvisAccessibilityService
import com.jarvis.agent.service.JarvisForegroundService
import com.jarvis.agent.service.JarvisNotificationService
import com.jarvis.agent.service.JarvisVoiceEngine
import com.jarvis.agent.service.JarvisCommandProcessor
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import com.jarvis.agent.service.PhoneStateMonitor
import com.jarvis.agent.service.StarkPhoneState
import com.jarvis.agent.worker.JarvisHeartbeatWorker
import com.jarvis.agent.chat.ChatScreen
import com.jarvis.agent.dashboard.DashboardScreen
import com.jarvis.agent.tools.QuickToolsScreen
import com.jarvis.agent.youtube.YouTubeScreen
import com.jarvis.agent.memory.MemoryScreen
import com.jarvis.agent.skills.SkillsScreen
import com.jarvis.agent.browser.BrowserScreen
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

// ═══════════════════════════════════════════════════════
// J.A.R.V.I.S. — Obsidian Void & Liquid Glass HUD
// Arc Reactor Cyan + Titanium Gold
// ═══════════════════════════════════════════════════════

object HudColors {
    val VoidBlack = Color(0xFF030508)
    val GlassSurface = Color(0xB00B111A)
    val GlassBorder = Color(0x2900E5FF)
    val GlassHighlight = Color(0x14FFFFFF)
    val ArcCyan = Color(0xFF00E5FF)
    val ArcCyanDim = Color(0xFF0088AA)
    val TitaniumGold = Color(0xFFF5C451)
    val IceWhite = Color(0xFFF2F8FF)
    val MutedSlate = Color(0xFF6C8198)
    val SuccessNeon = Color(0xFF00FF88)
    val AmberWarning = Color(0xFFFFB800)
    val ErrorRed = Color(0xFFFF4D6A)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val config = JarvisConfig(applicationContext)
        JarvisVoiceEngine.init(applicationContext)
        JarvisHeartbeatWorker.schedule(applicationContext)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = HudColors.ArcCyan,
                    background = HudColors.VoidBlack,
                    surface = HudColors.GlassSurface,
                    onPrimary = HudColors.VoidBlack,
                    onBackground = HudColors.IceWhite,
                    onSurface = HudColors.IceWhite
                )
            ) {
                JarvisHudScreen(config = config)
            }
        }
    }
}

// ═══ HUD GLASS CARD ═══
@Composable
fun HudGlassCard(
    modifier: Modifier = Modifier,
    accent: Color = HudColors.ArcCyan,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(HudColors.GlassSurface)
            .border(1.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

// ═══ HUD BADGE ═══
@Composable
fun HudBadge(text: String, color: Color = HudColors.ArcCyan) {
    Text(
        text = text.uppercase(),
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        letterSpacing = 1.5.sp,
        color = color,
        modifier = Modifier
            .background(color.copy(alpha = 0.1f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

// ═══ HUD BUTTON ═══
@Composable
fun HudButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    gold: Boolean = false,
    enabled: Boolean = true
) {
    val bgColor = when {
        gold -> HudColors.TitaniumGold
        primary -> Brush.horizontalGradient(listOf(HudColors.ArcCyan, HudColors.ArcCyanDim))
        else -> Brush.horizontalGradient(listOf(Color(0x3300E5FF), Color(0x1A00E5FF)))
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .shadow(if (primary || gold) 12.dp else 4.dp, RoundedCornerShape(24.dp))
            .clip(RoundedCornerShape(24.dp)),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (gold) HudColors.TitaniumGold else if (primary) HudColors.ArcCyan else Color(0x2200E5FF),
            contentColor = if (gold || primary) HudColors.VoidBlack else HudColors.ArcCyan,
            disabledContainerColor = Color(0x1100E5FF),
            disabledContentColor = HudColors.MutedSlate
        ),
        shape = RoundedCornerShape(24.dp),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
    ) {
        Text(
            text = text,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            letterSpacing = 0.5.sp
        )
    }
}

// ═══ ARC REACTOR ═══
@Composable
fun ArcReactorCore(size: Int = 120, onTap: (() -> Unit)? = null) {
    val coreTap = onTap
    val infiniteTransition = rememberInfiniteTransition(label = "reactor")
    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(8000, easing = LinearEasing)),
        label = "spin"
    )
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.7f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = EaseInOutCubic)),
        label = "pulse"
    )

    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .then(if (coreTap != null) Modifier.clickable(onClick = coreTap) else Modifier)
            .semantics { contentDescription = if (coreTap != null) "Speak to JARVIS" else "JARVIS reactor" }
            .background(
                Brush.radialGradient(
                    listOf(
                        HudColors.ArcCyan.copy(alpha = 0.3f * pulse),
                        HudColors.ArcCyan.copy(alpha = 0.05f),
                        Color.Transparent
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        // Outer ring
        Box(
            modifier = Modifier
                .size(size.dp)
                .padding(4.dp)
                .clip(CircleShape)
                .border(2.dp, HudColors.ArcCyan.copy(alpha = 0.6f), CircleShape)
                .rotate(rotation)
        )
        // Middle ring
        Box(
            modifier = Modifier
                .size((size * 0.7).dp)
                .clip(CircleShape)
                .border(1.5.dp, HudColors.TitaniumGold.copy(alpha = 0.5f), CircleShape)
                .rotate(-rotation * 0.5f)
        )
        // Core
        Box(
            modifier = Modifier
                .size((size * 0.35).dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(HudColors.ArcCyan, HudColors.ArcCyanDim)
                    )
                )
                .shadow(20.dp, CircleShape)
        )
        // Inner glow
        Box(
            modifier = Modifier
                .size((size * 0.15).dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.9f * pulse))
        )
    }
}

// ═══ MAIN HUD SCREEN ═══
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JarvisHudScreen(config: JarvisConfig) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logs by JarvisLogStore.logs.collectAsState()

    var brainUrl by remember { mutableStateOf(config.brainUrl) }
    var pairingToken by remember { mutableStateOf(config.pairingToken) }
    var showPairingToken by rememberSaveable { mutableStateOf(false) }
    var voiceFeedback by remember { mutableStateOf(config.voiceFeedback) }
    var localFirst by remember { mutableStateOf(config.localFirst) }
    val profileStore = remember { OperatorProfileStore(context) }
    var operatorProfile by remember { mutableStateOf(profileStore.profile) }
    val abilityCatalog = remember { AbilityCatalog(context) }
    val commandProcessor = remember { JarvisCommandProcessor(context) }
    var section by rememberSaveable { mutableStateOf(if (config.pairingToken.isBlank()) "Setup" else "Core") }
    var commandText by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Local JARVIS core ready") }
    var outcome by remember { mutableStateOf<CommandOutcome?>(null) }
    var busy by remember { mutableStateOf(false) }
    var permTick by remember { mutableStateOf(0) }
    var chatHeadActive by remember { mutableStateOf(false) }
    var phoneState by remember { mutableStateOf(PhoneStateMonitor.collect(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000L)
            phoneState = PhoneStateMonitor.collect(context)
        }
    }

    fun copyCredential(label: String, value: String, confirmation: String) {
        if (value.isBlank()) {
            statusText = "$label is empty."
            return
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
        statusText = confirmation
    }

    fun submitCommand(raw: String) {
        val prompt = raw.trim()
        if (prompt.isBlank() || busy) return
        commandText = prompt
        busy = true
        scope.launch {
            try {
                val result = commandProcessor.process(prompt, phoneState)
                outcome = result
                statusText = result.message
                if (result.state != CommandState.ERROR) commandText = ""
            } catch (e: Exception) {
                JarvisLogStore.append("Command processor error: ${e.message}")
                val error = CommandOutcome(
                    "JARVIS could not confirm that command. Check command history before retrying.",
                    CommandState.ERROR,
                    operatorProfile
                )
                outcome = error
                statusText = error.message
            } finally {
                busy = false
            }
        }
    }

    val runtimePermsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permTick++
        phoneState = PhoneStateMonitor.collect(context)
        JarvisLogStore.append("Updated runtime permissions")
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                commandText = spoken
                JarvisLogStore.append("Voice heard: \"$spoken\"")
                submitCommand(spoken)
            }
        }
    }

    fun launchVoice() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, operatorProfile.language)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to JARVIS...")
            }
            voiceLauncher.launch(intent)
        } catch (e: Exception) {
            statusText = "Voice input unavailable: ${e.message}. Type your command instead."
            JarvisLogStore.append("Voice input unavailable: ${e.message}")
        }
    }

    permTick.let { }
    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val batteryUnrestricted = phoneState.batteryUnrestricted
    val smsGranted = phoneState.sms
    val callGranted = phoneState.phone
    val micGranted = phoneState.microphone
    val cameraGranted = phoneState.camera
    val notifPermGranted = phoneState.notifications

    Box(modifier = Modifier.fillMaxSize().background(HudColors.VoidBlack)) {
        // Subtle nebula glow at top
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .background(
                    Brush.radialGradient(
                        listOf(
                            HudColors.ArcCyan.copy(alpha = 0.06f),
                            Color.Transparent
                        ),
                        center = androidx.compose.ui.geometry.Offset(0.5f, 0f)
                    )
                )
        )

        Column(modifier = Modifier.fillMaxSize()) {
            // ═══ TOP HUD HEADER ═══
            HudHeader(config = config, statusText = statusText, chatHeadActive = chatHeadActive)

            // ═══ SCROLLABLE CONTENT ═══
            if (section == "Abilities") {
                AbilityMatrixScreen(
                    catalog = abilityCatalog,
                    phoneState = phoneState,
                    brainConfigured = config.brainUrl.isNotBlank() && config.pairingToken.isNotBlank(),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    onUseCommand = {
                        section = "Core"
                        submitCommand(it)
                    },
                    onOpenSetup = { section = "Setup" }
                )
            } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(vertical = 16.dp)
            ) {
                // ── JARVIS COMMAND CENTER ──
                if (section == "Core") {
                    item("core") {
                        StarkOverview(
                            brainUrl = brainUrl,
                            pairingToken = pairingToken,
                            voiceFeedback = voiceFeedback,
                            localFirst = localFirst,
                            phoneState = phoneState,
                            operatorProfile = operatorProfile,
                            onProfileChange = {
                                operatorProfile = it
                                profileStore.profile = it
                                JarvisLogStore.append("Operator profile updated")
                            },
                            abilityCounts = abilityCatalog.counts,
                            commandText = commandText,
                            onCommandTextChange = { commandText = it },
                            outcome = outcome,
                            busy = busy,
                            onSubmit = ::submitCommand,
                            onVoice = ::launchVoice,
                            onReplay = { JarvisVoiceEngine.speak(context, it.message, operatorProfile.language) },
                            onStopVoice = { JarvisVoiceEngine.stop(context) },
                            onOpenAbilities = { section = "Abilities" },
                            onOpenSetup = { section = "Setup" }
                        )
                    }
                    item("mission-deck") { com.jarvis.agent.personal.MissionDeck() }
                }

                // ── CHAT SCREEN ──
                if (section == "Chat") {
                    item("chat") { ChatScreen(config = config) }
                }

                // ── DASHBOARD SCREEN ──
                if (section == "Dashboard") {
                    item("dashboard") { DashboardScreen(config = config) }
                }

                // ── QUICK TOOLS SCREEN ──
                if (section == "Tools") {
                    item("tools") { QuickToolsScreen(config = config) }
                }

                // ── YOUTUBE SCREEN ──
                if (section == "YouTube") {
                    item("youtube") { YouTubeScreen(config = config) }
                }

                // ── MEMORY SCREEN ──
                if (section == "Memory") {
                    item("memory") { MemoryScreen(config = config) }
                }

                // ── SKILLS SCREEN ──
                if (section == "Skills") {
                    item("skills") { SkillsScreen(config = config) }
                }

                // ── BROWSER SCREEN ──
                if (section == "Browser") {
                    item("browser") { BrowserScreen(config = config) }
                }

                // ── DESK SCREEN ──
                if (section == "Desk") {
                    item("desk-header") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("YOUR WORKSPACE", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = HudColors.IceWhite, letterSpacing = (-1).sp)
                            Text("Turn messages into tasks, keep notes and plan your time.", fontSize = 14.sp, color = HudColors.MutedSlate)
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text("TASKS.PENDING", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = HudColors.ArcCyan)
                                Text("FOCUS.LOCAL", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = HudColors.TitaniumGold)
                            }
                        }
                    }

                    item("follow-ribbon") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .shadow(8.dp, RoundedCornerShape(16.dp))
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            HudColors.TitaniumGold.copy(alpha = 0.2f),
                                            HudColors.ArcCyan.copy(alpha = 0.1f)
                                        )
                                    )
                                )
                                .border(1.dp, HudColors.TitaniumGold.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
                                .clickable { context.startActivity(Intent(context, com.jarvis.agent.inbox.FollowActivity::class.java)) }
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(HudColors.TitaniumGold)
                                        .shadow(8.dp, CircleShape)
                                )
                                Text("Kya baaki hai?", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = HudColors.IceWhite)
                            }
                            Text("OPEN FOLLOW-UPS ↗", fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.sp, color = HudColors.TitaniumGold)
                        }
                    }

                    item("desk") { com.jarvis.agent.personal.DeskCard() }
                    item("writer") { com.jarvis.agent.personal.WriterCard() }
                }

                // ── SETUP SCREEN ──
                if (section == "Setup") {
                    item("diag-strip") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DiagChip("PHONE ID", config.deviceId.takeLast(12), HudColors.ArcCyan, Modifier.weight(1f))
                            DiagChip("CHAT HEAD", if (chatHeadActive) "ACTIVE" else "DISABLED", if (chatHeadActive) HudColors.SuccessNeon else HudColors.MutedSlate, Modifier.weight(1f))
                            DiagChip("BRAIN LINK", if (config.pairingToken.isNotBlank()) "READY" else "PENDING", if (config.pairingToken.isNotBlank()) HudColors.SuccessNeon else HudColors.AmberWarning, Modifier.weight(1f))
                        }
                    }

                    item("assistant") { com.jarvis.agent.quick.AssistantSetup() }

                    item("pair") {
                        HudGlassCard {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("📡", fontSize = 16.sp)
                                Text("CLOUD BRAIN UPLINK", fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.5.sp, color = HudColors.ArcCyan, fontWeight = FontWeight.Bold)
                            }
                            OutlinedTextField(
                                value = brainUrl, onValueChange = { brainUrl = it },
                                label = { Text("Brain URL", color = HudColors.MutedSlate, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                                singleLine = true, modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = HudColors.ArcCyan, unfocusedBorderColor = HudColors.GlassBorder,
                                    focusedTextColor = HudColors.IceWhite, unfocusedTextColor = HudColors.IceWhite,
                                    cursorColor = HudColors.ArcCyan, focusedLabelColor = HudColors.ArcCyan
                                ),
                                shape = RoundedCornerShape(12.dp)
                            )
                            Text(
                                "FULL PHONE ID // COPY FOR DEVICE MAPPING",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                letterSpacing = 1.sp,
                                color = HudColors.MutedSlate
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = config.deviceId,
                                    modifier = Modifier.weight(1f),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    color = HudColors.IceWhite
                                )
                                HudButton(
                                    text = "COPY ID",
                                    onClick = {
                                        copyCredential(
                                            "Jarvis Phone ID",
                                            config.deviceId,
                                            "Full Phone ID copied."
                                        )
                                    }
                                )
                            }
                            OutlinedTextField(
                                value = pairingToken, onValueChange = { pairingToken = it },
                                label = { Text("Pairing Token", color = HudColors.MutedSlate, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                                visualTransformation = if (showPairingToken) {
                                    androidx.compose.ui.text.input.VisualTransformation.None
                                } else {
                                    androidx.compose.ui.text.input.PasswordVisualTransformation()
                                },
                                singleLine = true, modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = HudColors.ArcCyan, unfocusedBorderColor = HudColors.GlassBorder,
                                    focusedTextColor = HudColors.IceWhite, unfocusedTextColor = HudColors.IceWhite,
                                    cursorColor = HudColors.ArcCyan, focusedLabelColor = HudColors.ArcCyan
                                ),
                                shape = RoundedCornerShape(12.dp)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HudButton(
                                    text = if (showPairingToken) "HIDE TOKEN" else "SHOW TOKEN",
                                    modifier = Modifier.weight(1f),
                                    onClick = { showPairingToken = !showPairingToken }
                                )
                                HudButton(
                                    text = "COPY TOKEN",
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        copyCredential(
                                            "Jarvis Pairing Token",
                                            pairingToken,
                                            "Pairing token copied. Keep it private."
                                        )
                                    }
                                )
                            }
                            Text(
                                "Token sirf apne device par dikhayein/copy karein. Chat, screenshot ya public form me share na karein.",
                                fontSize = 11.sp,
                                color = HudColors.AmberWarning
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("ANDROID TEXT-TO-SPEECH", fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.sp, color = HudColors.IceWhite)
                                Switch(
                                    checked = voiceFeedback,
                                    onCheckedChange = {
                            voiceFeedback = it
                            config.voiceFeedback = it
                        },
                                    colors = SwitchDefaults.colors(checkedThumbColor = HudColors.ArcCyan, checkedTrackColor = HudColors.ArcCyan.copy(alpha = 0.3f))
                                )
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("LOCAL-FIRST SAFE COMMANDS", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = HudColors.IceWhite)
                                    Text("Timers, volume, brightness, DND, flashlight and navigation stay on the phone when possible.", fontSize = 11.sp, color = HudColors.MutedSlate)
                                }
                                Switch(
                                    checked = localFirst,
                                    onCheckedChange = { localFirst = it; config.localFirst = it },
                                    colors = SwitchDefaults.colors(checkedThumbColor = HudColors.ArcCyan, checkedTrackColor = HudColors.ArcCyan.copy(alpha = 0.3f))
                                )
                            }
                            HudButton(text = "SAVE & CONNECT", primary = true, modifier = Modifier.fillMaxWidth(), onClick = {
                                config.brainUrl = brainUrl
                                config.pairingToken = pairingToken
                                scope.launch {
                                    try {
                                        val latest = PhoneStateMonitor.collect(context)
                                        phoneState = latest
                                        JarvisApiClient(config).registerDevice(
                                            PhoneStateMonitor.telemetryJson(latest),
                                            PhoneStateMonitor.capabilitiesJson(latest),
                                            operatorProfile
                                        )
                                        JarvisForegroundService.start(context)
                                        statusText = "Device registered and telemetry accepted. Heartbeat acknowledgement is tracked separately."
                                        JarvisLogStore.append("Registered with $brainUrl")
                                        if (voiceFeedback) JarvisVoiceEngine.speak(context, "Jarvis registered, ${operatorProfile.name}. Phone telemetry was accepted.")
                                    } catch (e: Exception) {
                                        statusText = "Connection not confirmed: ${e.message}"
                                        JarvisLogStore.append("Pair error: ${e.message}")
                                    }
                                }
                            })
                            HudButton(
                                text = if (chatHeadActive) "🟢 CHAT HEAD ACTIVE" else "💬 ENABLE FLOATING CHAT HEAD",
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    if (chatHeadActive) {
                                        FloatingChatHeadService.stop(context); chatHeadActive = false; statusText = "Chat head disabled"
                                    } else {
                                        if (android.provider.Settings.canDrawOverlays(context)) {
                                            FloatingChatHeadService.start(context); chatHeadActive = true; statusText = "Chat head active — look for the J bubble!"
                                        } else {
                                            val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${context.packageName}"))
                                            context.startActivity(intent); statusText = "Grant 'Display over other apps' permission first"
                                        }
                                    }
                                }
                            )
                        }
                    }

                    item("permissions") {
                        HudGlassCard {
                            Text("ALL ANDROID PERMISSIONS // CLEARANCE MATRIX", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = HudColors.TitaniumGold)
                            HudButton(text = "GRANT CORE DEVICE PERMISSIONS", primary = true, modifier = Modifier.fillMaxWidth(), onClick = {
                                val list = mutableListOf(Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE, Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) list.add(Manifest.permission.POST_NOTIFICATIONS)
                                runtimePermsLauncher.launch(list.toTypedArray())
                            })
                            HudPermRow("SMS & Phone Call", smsGranted && callGranted) { runtimePermsLauncher.launch(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE)) }
                            HudPermRow("Camera & Flashlight", cameraGranted) { runtimePermsLauncher.launch(arrayOf(Manifest.permission.CAMERA)) }
                            HudPermRow("Mic & Notifications", micGranted && notifPermGranted) {
                                val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) list.add(Manifest.permission.POST_NOTIFICATIONS)
                                runtimePermsLauncher.launch(list.toTypedArray())
                            }
                            HudPermRow("Accessibility Service", JarvisAccessibilityService.isReady()) { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            HudPermRow("Notification Access", JarvisNotificationService.isReady()) { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                            HudPermRow("Unrestricted Battery", batteryUnrestricted) {
                                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = Uri.parse("package:${context.packageName}") }
                                context.startActivity(intent)
                            }
                            HudPermRow("Do Not Disturb Access", nm.isNotificationPolicyAccessGranted) { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                            HudPermRow("Modify System Settings", Settings.System.canWrite(context)) {
                                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply { data = Uri.parse("package:${context.packageName}") }
                                context.startActivity(intent)
                            }
                        }
                    }

                    item("telemetry-title") {
                        Text("RECENT ACTIVITY // TELEMETRY", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = HudColors.MutedSlate)
                    }
                    items(logs) { line ->
                        Text(text = line, color = HudColors.SuccessNeon, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }
                }
            }
            }

            // ═══ BOTTOM FLOATING GLASS DOCK ═══
            HudBottomDock(selected = section, onSelect = { section = it })
        }
    }
}

// ═══ TOP HUD HEADER ═══
@Composable
fun HudHeader(config: JarvisConfig, statusText: String, chatHeadActive: Boolean, localOnline: Boolean = true) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(HudColors.VoidBlack.copy(alpha = 0.95f))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            ArcReactorCore(size = 36)
            Column {
                Text("JARVIS", fontWeight = FontWeight.Black, fontSize = 18.sp, letterSpacing = 4.sp, color = HudColors.IceWhite)
                Text("PERSONAL ASSISTANT OS", fontFamily = FontFamily.Monospace, fontSize = 8.sp, letterSpacing = 2.sp, color = HudColors.MutedSlate)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .background((if (localOnline) HudColors.SuccessNeon else HudColors.MutedSlate).copy(alpha = 0.1f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(if (localOnline) HudColors.SuccessNeon else HudColors.MutedSlate))
                Text(if (localOnline) "LOCAL CORE" else "OFFLINE", fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.sp, color = if (localOnline) HudColors.SuccessNeon else HudColors.MutedSlate)
            }
            Text(
                config.deviceId.takeLast(12),
                fontFamily = FontFamily.Monospace, fontSize = 8.sp, letterSpacing = 1.sp,
                color = HudColors.MutedSlate,
                modifier = Modifier.background(HudColors.GlassSurface, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }
    }
}

// ═══ BOTTOM FLOATING GLASS DOCK ═══
@Composable
fun HudBottomDock(selected: String, onSelect: (String) -> Unit) {
    val tabs = listOf(
        Triple("Core", "⚡", "COMMAND"),
        Triple("Abilities", "◇", "MATRIX"),
        Triple("Chat", "💬", "AI"),
        Triple("Dashboard", "📊", "TOOLS"),
        Triple("Tools", "🛠️", "QUICK"),
        Triple("Desk", "▤", "WORKSPACE"),
        Triple("Memory", "▣", "VAULT"),
        Triple("Skills", "⚙", "SKILLS"),
        Triple("Browser", "◎", "WEB"),
        Triple("YouTube", "▶", "VIDEO"),
        Triple("Setup", "⌁", "CLEARANCE")
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 10.dp)
            .shadow(16.dp, RoundedCornerShape(28.dp))
            .clip(RoundedCornerShape(28.dp))
            .background(HudColors.GlassSurface)
            .border(1.dp, HudColors.GlassBorder, RoundedCornerShape(28.dp))
            .padding(6.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        tabs.forEach { (name, icon, label) ->
            val isSelected = selected == name
            Column(
                modifier = Modifier
                    .width(72.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(if (isSelected) HudColors.ArcCyan.copy(alpha = 0.15f) else Color.Transparent)
                    .clickable { onSelect(name) }
                    .padding(vertical = 8.dp, horizontal = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(icon, fontSize = 14.sp, color = if (isSelected) HudColors.ArcCyan else HudColors.MutedSlate)
                Text(
                    name.uppercase(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.sp,
                    letterSpacing = 0.5.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSelected) HudColors.ArcCyan else HudColors.MutedSlate
                )
                Text(
                    label,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 6.sp,
                    letterSpacing = 0.4.sp,
                    color = if (isSelected) HudColors.ArcCyan.copy(alpha = 0.6f) else HudColors.MutedSlate.copy(alpha = 0.5f)
                )
            }
        }
    }
}

// ═══ QUICK ACTION TILE ═══
@Composable
fun QuickTile(label: String, icon: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier = modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(HudColors.GlassSurface)
            .border(1.dp, HudColors.GlassBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(icon, fontSize = 24.sp)
        Text(label, fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.5.sp, color = HudColors.ArcCyan)
    }
}

// ═══ DIAGNOSTIC CHIP ═══
@Composable
fun DiagChip(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(HudColors.GlassSurface, RoundedCornerShape(8.dp))
            .border(1.dp, color.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(label, fontFamily = FontFamily.Monospace, fontSize = 8.sp, letterSpacing = 1.5.sp, color = HudColors.MutedSlate)
        Text(value, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = color, maxLines = 1)
    }
}

// ═══ PERMISSION ROW (HUD Style) ═══
@Composable
fun HudPermRow(label: String, granted: Boolean, onGrant: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (granted) HudColors.SuccessNeon else HudColors.AmberWarning)
                    .shadow(4.dp, CircleShape)
            )
            Column {
                Text(label, color = HudColors.IceWhite, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (granted) "GRANTED" else "TAP TO AUTHORIZE",
                    fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.sp,
                    color = if (granted) HudColors.SuccessNeon else HudColors.AmberWarning
                )
            }
        }
        Text(
            if (granted) "SETTINGS" else "GRANT",
            fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp,
            color = HudColors.ArcCyan,
            modifier = Modifier
                .background(HudColors.ArcCyan.copy(alpha = 0.1f), RoundedCornerShape(6.dp))
                .clickable(onClick = onGrant)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}
