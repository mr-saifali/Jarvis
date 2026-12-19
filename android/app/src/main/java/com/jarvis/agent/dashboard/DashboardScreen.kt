package com.jarvis.agent.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import com.jarvis.agent.data.MarcusConfig

private val Carbon = Color(0xFF09090B)
private val Graphite = Color(0xFF101115)
private val Hairline = Color(0x33C9A86A)
private val Champagne = Color(0xFFC9A86A)
private val SoftBrass = Color(0xFFE5D3B3)
private val Ivory = Color(0xFFF3EFE6)
private val Ash = Color(0xFF948F86)
private val Sage = Color(0xFF5B9A7E)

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
    Tool("copy_clipboard", "📋", "DEVICE", "Write text to clipboard", "safe"),
    Tool("take_screenshot", "📸", "DEVICE", "Capture screen · approval required", "sensitive"),
    Tool("ring_phone", "📳", "DEVICE", "Ring the phone", "safe"),
    Tool("set_battery_saver", "🔋", "DEVICE", "Restricted · opens Battery settings", "limited"),
    Tool("open_settings", "⚙️", "DEVICE", "Open settings", "safe"),
    Tool("open_app", "📱", "DEVICE", "Launch any app", "safe"),
    Tool("open_url", "🌐", "DEVICE", "Open URL in browser", "safe"),
    Tool("navigate_maps", "🗺️", "DEVICE", "Open Google Maps", "safe"),
    Tool("play_youtube", "▶️", "DEVICE", "Search YouTube · handoff only", "limited"),
    Tool("ui_tap", "👆", "DEVICE", "Tap UI element · approval required", "sensitive"),
    Tool("ui_scroll", "📜", "DEVICE", "Scroll UI · approval required", "sensitive"),
    Tool("open_quick_settings", "⚡", "DEVICE", "Quick settings", "safe"),
    Tool("open_notifications", "📩", "DEVICE", "Notification shade", "safe"),
    Tool("navigate_home", "🏠", "DEVICE", "Home button", "safe"),
    Tool("navigate_back", "↩️", "DEVICE", "Back button", "safe"),
    Tool("lock_screen", "🔒", "DEVICE", "Lock screen · approval required", "sensitive"),
    Tool("summarize_notifications", "📝", "DEVICE", "Summarize notifs · approval required", "sensitive"),
    Tool("save_to_vault", "🗄️", "DEVICE", "Save to vault · approval required", "sensitive"),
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
    Tool("run_code", "💻", "AI", "Unsandboxed code execution", "sensitive"),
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
    Tool("screen_ocr", "👁️", "PHONE", "OCR · vision provider required", "limited"),
    Tool("create_reminder", "⏰", "PHONE", "Build reminder payload", "limited"),
    Tool("analyze_usage", "📊", "PHONE", "Analyze supplied usage data", "limited"),
    Tool("battery_tips", "🔋", "PHONE", "Battery tips"),
    Tool("focus_mode", "🎯", "PHONE", "Focus mode"),
    Tool("organize_files", "📁", "PHONE", "Categorize supplied file metadata", "limited")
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
fun DashboardScreen(config: MarcusConfig) {
    val brainConfigured = config.brainUrl.isNotBlank() && config.pairingToken.isNotBlank()
    val agentStatus = if (brainConfigured) "BRAIN CONFIGURED" else "LOCAL CATALOG"
    val toolCount = allTools.size.toString()
    var selectedCategory by remember { mutableStateOf("ALL") }
    var expandedTool by remember { mutableStateOf<String?>(null) }

    val categories = listOf("ALL", "DEVICE", "INSPECT", "BROWSER", "UTILITY", "AI", "PHONE", "PROD", "WEB")
    val filteredTools = if (selectedCategory == "ALL") allTools
        else allTools.filter { it.category == selectedCategory }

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
                    Text("AGENT DASHBOARD", fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 2.sp, color = Champagne, fontWeight = FontWeight.Bold)
                    Text("Tool index · shared requirements in Ability Matrix", fontSize = 13.sp, color = Ash)
                }
                Row(
                    modifier = Modifier
                        .background(if (brainConfigured) Sage.copy(alpha = 0.1f) else Graphite, RoundedCornerShape(20.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(if (brainConfigured) Sage else SoftBrass))
                    Text(agentStatus, fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = if (brainConfigured) Sage else Ash)
                }
            }
        }

        // QUICK STATS
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("TOOLS", toolCount, Champagne, Modifier.weight(1f))
                StatCard("SKILLS", "${utilitySkills.size + aiSkills.size + phoneSkills.size + productivitySkills.size + webSkills.size}", SoftBrass, Modifier.weight(1f))
                StatCard("CATEGORIES", "8", Sage, Modifier.weight(1f))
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
                            .background(if (isSelected) Champagne.copy(alpha = 0.2f) else Graphite)
                            .border(1.dp, if (isSelected) Champagne else Hairline, RoundedCornerShape(16.dp))
                            .clickable { selectedCategory = cat }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(cat, fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.5.sp, color = if (isSelected) Champagne else Ash)
                    }
                }
            }
        }

        // TOOLS COUNT
        item {
            Text("CAPABILITIES // ${filteredTools.size} TOOLS", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = Ash)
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
            .background(Graphite)
            .border(1.dp, if (tool.risk == "safe") Hairline else SoftBrass.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(tool.icon, fontSize = 20.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (tool.risk != "safe") {
                    Text(if (tool.risk == "sensitive") "⚠️" else "◆", fontSize = 10.sp)
                }
                Text(
                    tool.category,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 7.sp,
                    letterSpacing = 1.sp,
                    color = when (tool.category) {
                        "DEVICE" -> Champagne
                        "INSPECT" -> Sage
                        "BROWSER" -> SoftBrass
                        "UTILITY" -> Color(0xFFD4884A)
                        "AI" -> Color(0xFF948F86)
                        "PHONE" -> Color(0xFFC9A86A)
                        "PROD" -> Color(0xFFD4884A)
                        "WEB" -> Color(0xFF5B9A7E)
                        else -> Ash
                    },
                    modifier = Modifier
                        .background(
                            when (tool.category) {
                                "DEVICE" -> Champagne.copy(alpha = 0.1f)
                                "INSPECT" -> Sage.copy(alpha = 0.1f)
                                "BROWSER" -> SoftBrass.copy(alpha = 0.1f)
                                "UTILITY" -> Color(0xFFD4884A).copy(alpha = 0.1f)
                                "AI" -> Color(0xFF948F86).copy(alpha = 0.1f)
                                "PHONE" -> Color(0xFFC9A86A).copy(alpha = 0.1f)
                                "PROD" -> Color(0xFFD4884A).copy(alpha = 0.1f)
                                "WEB" -> Color(0xFF5B9A7E).copy(alpha = 0.1f)
                                else -> Color.Transparent
                            },
                            RoundedCornerShape(4.dp)
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Text(tool.name, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Ivory, fontFamily = FontFamily.Monospace, maxLines = 1)
        Text(tool.desc, fontSize = 9.sp, color = Ash, maxLines = if (expanded) 5 else 2, lineHeight = 12.sp)
        if (expanded) {
            Text("RISK: ${tool.risk.uppercase()}", fontFamily = FontFamily.Monospace, fontSize = 8.sp, letterSpacing = 1.sp, color = if (tool.risk == "safe") Sage else SoftBrass)
        }
    }
}

@Composable
fun StatCard(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(Graphite)
            .border(1.dp, color.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(value, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = color)
        Text(label, fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.5.sp, color = Ash)
    }
}
