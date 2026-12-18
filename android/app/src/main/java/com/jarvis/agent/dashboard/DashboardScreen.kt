package com.jarvis.agent.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.data.JarvisApiClient
import com.jarvis.agent.data.JarvisConfig
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// HUD colors
private val VoidBlack = Color(0xFF030508)
private val GlassSurface = Color(0xB00B111A)
private val GlassBorder = Color(0x2900E5FF)
private val ArcCyan = Color(0xFF00E5FF)
private val ArcCyanDim = Color(0xFF0088AA)
private val TitaniumGold = Color(0xFFF5C451)
private val IceWhite = Color(0xFFF2F8FF)
private val MutedSlate = Color(0xFF6C8198)
private val SuccessNeon = Color(0xFF00FF88)

data class Capability(
    val name: String,
    val icon: String,
    val category: String,
    val description: String
)

val allCapabilities = listOf(
    // Device (31)
    Capability("Flashlight", "🔦", "DEVICE", "Toggle torch on/off"),
    Capability("Screenshot", "📸", "DEVICE", "Capture screen"),
    Capability("Volume", "🔊", "DEVICE", "Control media volume"),
    Capability("WiFi", "📶", "DEVICE", "Toggle WiFi"),
    Capability("Bluetooth", "🔵", "DEVICE", "Toggle Bluetooth"),
    Capability("Airplane Mode", "✈️", "DEVICE", "Toggle airplane mode"),
    Capability("Do Not Disturb", "🌙", "DEVICE", "Toggle DND"),
    Capability("Battery", "🔋", "DEVICE", "Check battery level"),
    Capability("Brightness", "☀️", "DEVICE", "Adjust screen brightness"),
    Capability("Location", "📍", "DEVICE", "Toggle GPS"),
    Capability("Hotspot", "📡", "DEVICE", "Toggle mobile hotspot"),
    Capability("Rotation", "🔄", "DEVICE", "Toggle auto-rotate"),
    Capability("NFC", "📳", "DEVICE", "Toggle NFC"),
    Capability("Location Mode", "🗺️", "DEVICE", "Set location accuracy"),
    Capability("Dark Mode", "🌑", "DEVICE", "Toggle dark theme"),
    Capability("Font Size", "🔤", "DEVICE", "Adjust text size"),
    Capability("Screen Timeout", "⏰", "DEVICE", "Set screen timeout"),
    Capability("Vibrate", "📳", "DEVICE", "Toggle vibration"),
    Capability("Ringtone", "🎵", "DEVICE", "Change ringtone"),
    Capability("Open App", "📱", "DEVICE", "Launch any installed app"),
    Capability("Close App", "❌", "DEVICE", "Force stop an app"),
    Capability("App Info", "ℹ️", "DEVICE", "Show app details"),
    Capability("Dial", "📞", "DEVICE", "Make phone call"),
    Capability("SMS", "💬", "DEVICE", "Send text message"),
    Capability("Contact", "👤", "DEVICE", "Search contacts"),
    Capability("Calendar", "📅", "DEVICE", "Create/read events"),
    Capability("Alarm", "⏰", "DEVICE", "Set alarms"),
    Capability("Timer", "⏳", "DEVICE", "Start countdown timer"),
    Capability("Stopwatch", "⏱️", "DEVICE", "Start stopwatch"),
    Capability("Clipboard", "📋", "DEVICE", "Read/write clipboard"),
    Capability("Notification", "🔔", "DEVICE", "Post/read notifications"),
    // Browser (3)
    Capability("Open URL", "🌐", "BROWSER", "Open webpage in browser"),
    Capability("Close Tab", "🗂️", "BROWSER", "Close browser tab"),
    Capability("Web Search", "🔍", "BROWSER", "Search the web"),
    // Inspect (8)
    Capability("Inspect Page", "🔎", "INSPECT", "Extract page content"),
    Capability("Get Links", "🔗", "INSPECT", "Extract all links"),
    Capability("Get Images", "🖼️", "INSPECT", "Extract images"),
    Capability("Get Text", "📝", "INSPECT", "Extract page text"),
    Capability("Click Element", "👆", "INSPECT", "Click page element"),
    Capability("Fill Form", "✏️", "INSPECT", "Fill form fields"),
    Capability("Scroll", "📜", "INSPECT", "Scroll page"),
    Capability("Screenshot", "📸", "INSPECT", "Capture page"),
    // AI/Utility (12)
    Capability("Weather", "🌤️", "AI", "Get weather forecast"),
    Capability("News", "📰", "AI", "Get latest news"),
    Capability("Translate", "🌍", "AI", "Translate text"),
    Capability("Math", "🧮", "AI", "Solve math problems"),
    Capability("Define", "📖", "AI", "Word definitions"),
    Capability("Convert", "💱", "AI", "Unit/currency conversion"),
    Capability("Fun", "🎭", "AI", "Jokes & fun facts"),
    Capability("Search", "🔍", "AI", "Web search"),
    Capability("Remind", "⏰", "AI", "Set reminders"),
    Capability("Note", "📝", "AI", "Quick notes"),
    Capability("Timer", "⏳", "AI", "Set timers"),
    Capability("Calculator", "🧮", "AI", "Quick calculations")
)

@Composable
fun DashboardScreen(config: JarvisConfig) {
    val scope = rememberCoroutineScope()
    var agentStatus by remember { mutableStateOf("Checking...") }
    var toolCount by remember { mutableStateOf("...") }
    var selectedCategory by remember { mutableStateOf("ALL") }
    var showInspector by remember { mutableStateOf(false) }
    var inspectorResult by remember { mutableStateOf("") }

    val categories = listOf("ALL", "DEVICE", "BROWSER", "INSPECT", "AI")
    val filteredCaps = if (selectedCategory == "ALL") allCapabilities
        else allCapabilities.filter { it.category == selectedCategory }

    // Load status on first composition
    LaunchedEffect(Unit) {
        scope.launch {
            try {
                val api = JarvisApiClient(config)
                val tools = api.getTools()
                toolCount = tools.optString("count", "51")
                agentStatus = "ONLINE"
            } catch (e: Exception) {
                agentStatus = "OFFLINE"
                toolCount = "51"
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(16.dp)
    ) {
        // ── STATUS HEADER ──
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "AGENT DASHBOARD",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        letterSpacing = 2.sp,
                        color = ArcCyan,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "All capabilities at your fingertips",
                        fontSize = 13.sp,
                        color = MutedSlate
                    )
                }
                // Status badge
                Row(
                    modifier = Modifier
                        .background(
                            if (agentStatus == "ONLINE") SuccessNeon.copy(alpha = 0.1f) else Color(0x33FF4D6A),
                            RoundedCornerShape(20.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (agentStatus == "ONLINE") SuccessNeon else Color(0xFFFF4D6A))
                    )
                    Text(
                        agentStatus,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        letterSpacing = 1.5.sp,
                        color = if (agentStatus == "ONLINE") SuccessNeon else Color(0xFFFF8FA0)
                    )
                }
            }
        }

        // ── QUICK STATS ──
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StatCard("TOOLS", toolCount, ArcCyan, Modifier.weight(1f))
                StatCard("SKILLS", "50+", TitaniumGold, Modifier.weight(1f))
                StatCard("ACTIONS", "∞", SuccessNeon, Modifier.weight(1f))
            }
        }

        // ── CATEGORY FILTER ──
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                categories.forEach { cat ->
                    val isSelected = selectedCategory == cat
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (isSelected) ArcCyan.copy(alpha = 0.2f) else GlassSurface
                            )
                            .border(
                                1.dp,
                                if (isSelected) ArcCyan else GlassBorder,
                                RoundedCornerShape(16.dp)
                            )
                            .clickable { selectedCategory = cat }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            cat,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            letterSpacing = 1.5.sp,
                            color = if (isSelected) ArcCyan else MutedSlate
                        )
                    }
                }
            }
        }

        // ── INSPECTOR QUICK ACTION ──
        item {
            HudGlassCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("🔎", fontSize = 20.sp)
                        Column {
                            Text("PAGE INSPECTOR", fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.5.sp, color = ArcCyan, fontWeight = FontWeight.Bold)
                            Text("Extract links, images, text from any URL", fontSize = 11.sp, color = MutedSlate)
                        }
                    }
                    HudButton("RUN", primary = true) {
                        showInspector = !showInspector
                    }
                }
                if (showInspector) {
                    OutlinedTextField(
                        value = inspectorResult,
                        onValueChange = { inspectorResult = it },
                        placeholder = { Text("Enter URL to inspect...", color = MutedSlate, fontSize = 12.sp, fontFamily = FontFamily.Monospace) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ArcCyan, unfocusedBorderColor = GlassBorder,
                            focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = ArcCyan
                        ),
                        shape = RoundedCornerShape(12.dp),
                        singleLine = true
                    )
                }
            }
        }

        // ── CAPABILITIES GRID ──
        item {
            Text(
                "CAPABILITIES // ${filteredCaps.size} TOOLS",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                letterSpacing = 1.5.sp,
                color = MutedSlate
            )
        }

        // Grid of capabilities
        items(filteredCaps.chunked(2)) { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowItems.forEach { cap ->
                    CapabilityCard(cap, Modifier.weight(1f))
                }
                if (rowItems.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun StatCard(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(GlassSurface)
            .border(1.dp, color.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(value, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = color)
        Text(label, fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.5.sp, color = MutedSlate)
    }
}

@Composable
fun CapabilityCard(cap: Capability, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(GlassSurface)
            .border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(cap.icon, fontSize = 20.sp)
            Text(
                cap.category,
                fontFamily = FontFamily.Monospace,
                fontSize = 7.sp,
                letterSpacing = 1.sp,
                color = when (cap.category) {
                    "DEVICE" -> ArcCyan
                    "BROWSER" -> TitaniumGold
                    "INSPECT" -> SuccessNeon
                    else -> MutedSlate
                },
                modifier = Modifier
                    .background(
                        when (cap.category) {
                            "DEVICE" -> ArcCyan.copy(alpha = 0.1f)
                            "BROWSER" -> TitaniumGold.copy(alpha = 0.1f)
                            "INSPECT" -> SuccessNeon.copy(alpha = 0.1f)
                            else -> Color.Transparent
                        },
                        RoundedCornerShape(4.dp)
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        Text(cap.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = IceWhite, maxLines = 1)
        Text(cap.description, fontSize = 9.sp, color = MutedSlate, maxLines = 2, lineHeight = 12.sp)
    }
}

@Composable
fun HudGlassCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(18.dp))
            .clip(RoundedCornerShape(18.dp))
            .background(GlassSurface)
            .border(1.dp, GlassBorder, RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
fun HudButton(text: String, primary: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.shadow(if (primary) 8.dp else 2.dp, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp)),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) ArcCyan else Color(0x2200E5FF),
            contentColor = if (primary) VoidBlack else ArcCyan
        ),
        shape = RoundedCornerShape(20.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, letterSpacing = 0.5.sp)
    }
}

// Extension for JarvisApiClient to get tools
suspend fun JarvisApiClient.getTools(): JSONObject {
    // This calls GET /api/agent/tools
    // For now return a mock - actual implementation would make HTTP GET
    return JSONObject().put("count", 51).put("ok", true)
}
