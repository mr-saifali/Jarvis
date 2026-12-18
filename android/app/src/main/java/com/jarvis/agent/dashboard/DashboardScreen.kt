package com.jarvis.agent.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.data.JarvisApiClient
import com.jarvis.agent.data.JarvisConfig
import kotlinx.coroutines.launch

private val VoidBlack = Color(0xFF030508)
private val GlassSurface = Color(0xB00B111A)
private val GlassBorder = Color(0x2900E5FF)
private val ArcCyan = Color(0xFF00E5FF)
private val TitaniumGold = Color(0xFFF5C451)
private val IceWhite = Color(0xFFF2F8FF)
private val MutedSlate = Color(0xFF6C8198)
private val SuccessNeon = Color(0xFF00FF88)

data class Tool(
    val name: String,
    val icon: String,
    val category: String,
    val desc: String,
    val risk: String = "safe"
)

val deviceTools = listOf(
    Tool("set_flashlight", "🔦", "DEVICE", "Torch on/off", "safe"),
    Tool("set_brightness", "☀️", "DEVICE", "Screen brightness 5-100%", "safe"),
    Tool("set_volume", "🔊", "DEVICE", "Volume 0-100% / mute", "safe"),
    Tool("set_dnd", "🌙", "DEVICE", "Do Not Disturb on/off", "safe"),
    Tool("media_control", "🎵", "DEVICE", "Play/pause/next/prev", "safe"),
    Tool("set_alarm", "⏰", "DEVICE", "Set alarm HH:MM", "safe"),
    Tool("set_timer", "⏳", "DEVICE", "Start timer", "safe"),
    Tool("notify", "🔔", "DEVICE", "Show notification", "safe"),
    Tool("speak_tts", "🗣️", "DEVICE", "Text-to-speech", "safe"),
    Tool("copy_clipboard", "📋", "DEVICE", "Read/write clipboard", "safe"),
    Tool("take_screenshot", "📸", "DEVICE", "Capture screen", "safe"),
    Tool("ring_phone", "📳", "DEVICE", "Ring the phone", "safe"),
    Tool("set_battery_saver", "🔋", "DEVICE", "Battery saver", "safe"),
    Tool("open_settings", "⚙️", "DEVICE", "Open settings", "safe"),
    Tool("open_app", "📱", "DEVICE", "Launch any app", "safe"),
    Tool("open_url", "🌐", "DEVICE", "Open URL in browser", "safe"),
    Tool("navigate_maps", "🗺️", "DEVICE", "Open Google Maps", "safe"),
    Tool("play_youtube", "▶️", "DEVICE", "Play YouTube video", "safe"),
    Tool("ui_tap", "👆", "DEVICE", "Tap UI element", "safe"),
    Tool("ui_scroll", "📜", "DEVICE", "Scroll UI", "safe"),
    Tool("open_quick_settings", "⚡", "DEVICE", "Quick settings", "safe"),
    Tool("open_notifications", "📩", "DEVICE", "Notification shade", "safe"),
    Tool("navigate_home", "🏠", "DEVICE", "Home button", "safe"),
    Tool("navigate_back", "↩️", "DEVICE", "Back button", "safe"),
    Tool("lock_screen", "🔒", "DEVICE", "Lock screen", "safe"),
    Tool("summarize_notifications", "📝", "DEVICE", "Summarize notifs", "safe"),
    Tool("save_to_vault", "🗄️", "DEVICE", "Save to vault", "safe"),
    Tool("send_message", "💬", "DEVICE", "Send message", "sensitive"),
    Tool("send_sms", "📩", "DEVICE", "Send SMS", "sensitive"),
    Tool("make_call", "📞", "DEVICE", "Make phone call", "sensitive"),
    Tool("reply_notification", "↩️", "DEVICE", "Reply to notification", "sensitive")
)

val inspectTools = listOf(
    Tool("inspect_page", "🔎", "INSPECT", "Extract page content"),
    Tool("get_page_links", "🔗", "INSPECT", "Extract all links"),
    Tool("get_page_images", "🖼️", "INSPECT", "Extract images"),
    Tool("get_page_text", "📝", "INSPECT", "Extract page text"),
    Tool("find_element", "👆", "INSPECT", "Find page element"),
    Tool("get_page_forms", "✏️", "INSPECT", "Extract forms"),
    Tool("get_page_meta", "🏷️", "INSPECT", "Page metadata"),
    Tool("compare_pages", "⚖️", "INSPECT", "Compare two pages")
)

val browserTools = listOf(
    Tool("resolve_url", "🔗", "BROWSER", "Resolve URL"),
    Tool("open_url", "🌐", "BROWSER", "Open webpage"),
    Tool("search_and_open", "🔍", "BROWSER", "Search & open"),
    Tool("find_on_page", "🔎", "BROWSER", "Find on page"),
    Tool("scroll_page", "📜", "BROWSER", "Scroll page"),
    Tool("browser_back", "◀️", "BROWSER", "Go back"),
    Tool("browser_forward", "▶️", "BROWSER", "Go forward"),
    Tool("add_bookmark", "⭐", "BROWSER", "Add bookmark"),
    Tool("get_bookmarks", "📑", "BROWSER", "Get bookmarks"),
    Tool("get_history", "🕐", "BROWSER", "Get history"),
    Tool("new_tab", "➕", "BROWSER", "New tab"),
    Tool("close_tab", "❌", "BROWSER", "Close tab")
)

val utilitySkills = listOf(
    Tool("get_weather", "🌤️", "UTILITY", "Weather forecast"),
    Tool("get_news", "📰", "UTILITY", "Latest news"),
    Tool("translate", "🌍", "UTILITY", "Translate text"),
    Tool("convert_unit", "📏", "UTILITY", "Unit conversion"),
    Tool("define_word", "📖", "UTILITY", "Word definitions"),
    Tool("solve_math", "🧮", "UTILITY", "Math problems"),
    Tool("find_synonyms", " synonymous", "UTILITY", "Synonyms"),
    Tool("get_ip_info", " IP", "UTILITY", "IP info"),
    Tool("get_joke", "😂", "UTILITY", "Jokes"),
    Tool("get_fact", "🧠", "UTILITY", "Fun facts"),
    Tool("convert_currency", "💱", "UTILITY", "Currency conversion")
)

val aiSkills = listOf(
    Tool("run_code", "💻", "AI", "Run code"),
    Tool("sentiment", "💭", "AI", "Sentiment analysis"),
    Tool("tts_config", "🗣️", "AI", "TTS configuration"),
    Tool("generate_name", "🏷️", "AI", "Generate names"),
    Tool("roman_numeral", "🏛️", "AI", "Roman numerals"),
    Tool("calculate_age", "🎂", "AI", "Calculate age"),
    Tool("find_emoji", "😀", "AI", "Find emoji"),
    Tool("lorem_ipsum", "📄", "AI", "Lorem ipsum"),
    Tool("calculate_hours", "⏰", "AI", "Calculate hours")
)

val phoneSkills = listOf(
    Tool("screen_ocr", "👁️", "PHONE", "Screen OCR"),
    Tool("create_reminder", "⏰", "PHONE", "Create reminder"),
    Tool("analyze_usage", "📊", "PHONE", "App usage analysis"),
    Tool("battery_tips", "🔋", "PHONE", "Battery tips"),
    Tool("focus_mode", "🎯", "PHONE", "Focus mode"),
    Tool("organize_files", "📁", "PHONE", "Organize files")
)

val productivitySkills = listOf(
    Tool("create_email", "📧", "PROD", "Create email"),
    Tool("plan_day", "📅", "PROD", "Plan your day"),
    Tool("track_health", "💪", "PROD", "Track health"),
    Tool("plan_workout", "🏋️", "PROD", "Plan workout"),
    Tool("plan_study", "📚", "PROD", "Plan study"),
    Tool("find_recipe", "🍳", "PROD", "Find recipe"),
    Tool("generate_invoice", "🧾", "PROD", "Generate invoice"),
    Tool("plan_trip", "✈️", "PROD", "Plan trip")
)

val webSkills = listOf(
    Tool("web_search", "🔍", "WEB", "Web search"),
    Tool("read_page", "📖", "WEB", "Read page"),
    Tool("summarize", "📝", "WEB", "Summarize content"),
    Tool("shorten_url", "🔗", "WEB", "Shorten URL")
)

val allTools = deviceTools + inspectTools + browserTools + utilitySkills + aiSkills + phoneSkills + productivitySkills + webSkills

@Composable
fun DashboardScreen(config: JarvisConfig) {
    val scope = rememberCoroutineScope()
    var agentStatus by remember { mutableStateOf("Checking...") }
    var toolCount by remember { mutableStateOf("...") }
    var selectedCategory by remember { mutableStateOf("ALL") }
    var expandedTool by remember { mutableStateOf<String?>(null) }

    val categories = listOf("ALL", "DEVICE", "INSPECT", "BROWSER", "UTILITY", "AI", "PHONE", "PROD", "WEB")
    val filteredTools = if (selectedCategory == "ALL") allTools
        else allTools.filter { it.category == selectedCategory }

    LaunchedEffect(Unit) {
        scope.launch {
            try {
                val api = JarvisApiClient(config)
                agentStatus = "ONLINE"
                toolCount = "${allTools.size}"
            } catch (e: Exception) {
                agentStatus = "OFFLINE"
                toolCount = "${allTools.size}"
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(16.dp)
    ) {
        // STATUS HEADER
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("AGENT DASHBOARD", fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 2.sp, color = ArcCyan, fontWeight = FontWeight.Bold)
                    Text("Full capability matrix", fontSize = 13.sp, color = MutedSlate)
                }
                Row(
                    modifier = Modifier
                        .background(if (agentStatus == "ONLINE") SuccessNeon.copy(alpha = 0.1f) else Color(0x33FF4D6A), RoundedCornerShape(20.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(if (agentStatus == "ONLINE") SuccessNeon else Color(0xFFFF4D6A)))
                    Text(agentStatus, fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = if (agentStatus == "ONLINE") SuccessNeon else Color(0xFFFF8FA0))
                }
            }
        }

        // QUICK STATS
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("TOOLS", toolCount, ArcCyan, Modifier.weight(1f))
                StatCard("SKILLS", "${utilitySkills.size + aiSkills.size + phoneSkills.size + productivitySkills.size + webSkills.size}", TitaniumGold, Modifier.weight(1f))
                StatCard("CATEGORIES", "8", SuccessNeon, Modifier.weight(1f))
            }
        }

        // CATEGORY FILTER
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                categories.forEach { cat ->
                    val isSelected = selectedCategory == cat
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (isSelected) ArcCyan.copy(alpha = 0.2f) else GlassSurface)
                            .border(1.dp, if (isSelected) ArcCyan else GlassBorder, RoundedCornerShape(16.dp))
                            .clickable { selectedCategory = cat }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(cat, fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.5.sp, color = if (isSelected) ArcCyan else MutedSlate)
                    }
                }
            }
        }

        // TOOLS COUNT
        item {
            Text("CAPABILITIES // ${filteredTools.size} TOOLS", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = MutedSlate)
        }

        // TOOL GRID
        items(filteredTools.chunked(2)) { rowItems ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowItems.forEach { tool ->
                    ToolCard(tool, Modifier.weight(1f), expanded = expandedTool == tool.name, onClick = {
                        expandedTool = if (expandedTool == tool.name) null else tool.name
                    })
                }
                if (rowItems.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun ToolCard(tool: Tool, modifier: Modifier = Modifier, expanded: Boolean = false, onClick: () -> Unit = {}) {
    Column(
        modifier = modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(GlassSurface)
            .border(1.dp, if (tool.risk == "sensitive") TitaniumGold.copy(alpha = 0.3f) else GlassBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(tool.icon, fontSize = 20.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (tool.risk == "sensitive") {
                    Text("⚠️", fontSize = 10.sp)
                }
                Text(
                    tool.category,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 7.sp,
                    letterSpacing = 1.sp,
                    color = when (tool.category) {
                        "DEVICE" -> ArcCyan
                        "INSPECT" -> SuccessNeon
                        "BROWSER" -> TitaniumGold
                        "UTILITY" -> Color(0xFFFF8C5A)
                        "AI" -> Color(0xFFB84DFF)
                        "PHONE" -> Color(0xFF4DAAFF)
                        "PROD" -> Color(0xFFFF4DAA)
                        "WEB" -> Color(0xFF4DFFAA)
                        else -> MutedSlate
                    },
                    modifier = Modifier
                        .background(
                            when (tool.category) {
                                "DEVICE" -> ArcCyan.copy(alpha = 0.1f)
                                "INSPECT" -> SuccessNeon.copy(alpha = 0.1f)
                                "BROWSER" -> TitaniumGold.copy(alpha = 0.1f)
                                "UTILITY" -> Color(0xFFFF8C5A).copy(alpha = 0.1f)
                                "AI" -> Color(0xFFB84DFF).copy(alpha = 0.1f)
                                "PHONE" -> Color(0xFF4DAAFF).copy(alpha = 0.1f)
                                "PROD" -> Color(0xFFFF4DAA).copy(alpha = 0.1f)
                                "WEB" -> Color(0xFF4DFFAA).copy(alpha = 0.1f)
                                else -> Color.Transparent
                            },
                            RoundedCornerShape(4.dp)
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Text(tool.name, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = IceWhite, fontFamily = FontFamily.Monospace, maxLines = 1)
        Text(tool.desc, fontSize = 9.sp, color = MutedSlate, maxLines = if (expanded) 5 else 2, lineHeight = 12.sp)
        if (expanded) {
            Text("RISK: ${tool.risk.uppercase()}", fontFamily = FontFamily.Monospace, fontSize = 8.sp, letterSpacing = 1.sp, color = if (tool.risk == "sensitive") TitaniumGold else SuccessNeon)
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
