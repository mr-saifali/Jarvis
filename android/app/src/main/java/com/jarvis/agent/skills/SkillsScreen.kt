package com.jarvis.agent.skills

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.data.JarvisConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private val VoidBlack = Color(0xFF030508)
private val GlassSurface = Color(0xB00B111A)
private val GlassBorder = Color(0x2900E5FF)
private val ArcCyan = Color(0xFF00E5FF)
private val TitaniumGold = Color(0xFFF5C451)
private val IceWhite = Color(0xFFF2F8FF)
private val MutedSlate = Color(0xFF6C8198)
private val SuccessNeon = Color(0xFF00FF88)

data class Skill(
    val name: String,
    val description: String,
    val category: String,
    val type: String = "utility"
)

@Composable
fun SkillsScreen(config: JarvisConfig) {
    val scope = rememberCoroutineScope()
    var skills by remember { mutableStateOf<List<Skill>>(emptyList()) }
    var selectedCategory by remember { mutableStateOf("ALL") }
    var selectedSkill by remember { mutableStateOf<Skill?>(null) }
    var skillInput by remember { mutableStateOf("") }
    var skillResult by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }

    // Load skills
    LaunchedEffect(Unit) {
        isLoading = true
        scope.launch {
            try {
                skills = withContext(Dispatchers.IO) { fetchSkills(config) }
            } catch (e: Exception) {
                // Fallback with static list
                skills = getFallbackSkills()
            } finally {
                isLoading = false
            }
        }
    }

    val categories = listOf("ALL", "UTILITY", "PHONE", "WEB", "AI", "PRODUCTIVITY")
    val filteredSkills = if (selectedCategory == "ALL") skills
        else skills.filter { it.category.equals(selectedCategory, ignoreCase = true) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(16.dp)
    ) {
        // HEADER
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("🛠️", fontSize = 24.sp)
                    Column {
                        Text("SKILLS HUB", fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 2.sp, color = SuccessNeon, fontWeight = FontWeight.Bold)
                        Text("${skills.size} skills available", fontSize = 13.sp, color = MutedSlate)
                    }
                }
                if (isLoading) {
                    CircularProgressIndicator(color = SuccessNeon, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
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
                            .background(if (isSelected) SuccessNeon.copy(alpha = 0.15f) else GlassSurface)
                            .border(1.dp, if (isSelected) SuccessNeon else GlassBorder, RoundedCornerShape(16.dp))
                            .clickable { selectedCategory = cat }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(cat, fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.5.sp, color = if (isSelected) SuccessNeon else MutedSlate)
                    }
                }
            }
        }

        // SKILL DETAIL (if selected)
        selectedSkill?.let { skill ->
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(8.dp, RoundedCornerShape(18.dp))
                        .clip(RoundedCornerShape(18.dp))
                        .background(GlassSurface)
                        .border(1.dp, SuccessNeon.copy(alpha = 0.3f), RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("⚡", fontSize = 20.sp)
                        Column {
                            Text(skill.name.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 1.5.sp, color = SuccessNeon, fontWeight = FontWeight.Bold)
                            Text(skill.description, fontSize = 12.sp, color = MutedSlate)
                        }
                    }
                    OutlinedTextField(
                        value = skillInput,
                        onValueChange = { skillInput = it },
                        placeholder = { Text("Enter input for ${skill.name}...", color = MutedSlate, fontSize = 12.sp, fontFamily = FontFamily.Monospace) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SuccessNeon, unfocusedBorderColor = GlassBorder,
                            focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = SuccessNeon
                        ),
                        shape = RoundedCornerShape(12.dp),
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                isLoading = true
                                skillResult = ""
                                scope.launch {
                                    try {
                                        skillResult = withContext(Dispatchers.IO) { runSkill(config, skill.name, skillInput) }
                                    } catch (e: Exception) {
                                        skillResult = "Error: ${e.message}"
                                    } finally {
                                        isLoading = false
                                    }
                                }
                            },
                            enabled = !isLoading,
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(24.dp)),
                            colors = ButtonDefaults.buttonColors(containerColor = SuccessNeon, contentColor = VoidBlack),
                            shape = RoundedCornerShape(24.dp)
                        ) {
                            Text(if (isLoading) "RUNNING..." else "RUN SKILL", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { selectedSkill = null; skillInput = ""; skillResult = "" },
                            modifier = Modifier.clip(RoundedCornerShape(24.dp)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MutedSlate)
                        ) {
                            Text("CLOSE", fontSize = 12.sp)
                        }
                    }
                    if (skillResult.isNotEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().background(VoidBlack.copy(alpha = 0.5f), RoundedCornerShape(12.dp)).padding(12.dp)
                        ) {
                            Text(skillResult, fontSize = 12.sp, color = SuccessNeon, fontFamily = FontFamily.Monospace, lineHeight = 18.sp)
                        }
                    }
                }
            }
        }

        // SKILLS LIST
        items(filteredSkills.chunked(2)) { rowItems ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowItems.forEach { skill ->
                    SkillCard(skill = skill, modifier = Modifier.weight(1f), onClick = {
                        selectedSkill = skill
                        skillInput = ""
                        skillResult = ""
                    })
                }
                if (rowItems.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun SkillCard(skill: Skill, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val catColor = when (skill.category.uppercase()) {
        "UTILITY" -> Color(0xFFFF8C5A)
        "PHONE" -> Color(0xFF4DAAFF)
        "WEB" -> Color(0xFF4DFFAA)
        "AI" -> Color(0xFFB84DFF)
        "PRODUCTIVITY" -> Color(0xFFFF4DAA)
        else -> ArcCyan
    }
    Column(
        modifier = modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(GlassSurface)
            .border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("⚡", fontSize = 16.sp)
            Text(
                skill.category.uppercase(),
                fontFamily = FontFamily.Monospace,
                fontSize = 7.sp,
                letterSpacing = 1.sp,
                color = catColor,
                modifier = Modifier.background(catColor.copy(alpha = 0.1f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        Text(skill.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = IceWhite, fontFamily = FontFamily.Monospace, maxLines = 1)
        Text(skill.description, fontSize = 9.sp, color = MutedSlate, maxLines = 2, lineHeight = 12.sp)
    }
}

private fun fetchSkills(config: JarvisConfig): List<Skill> {
    val base = config.brainUrl.trimEnd('/')
    val url = URL("$base/api/utility/skills")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 10000
        readTimeout = 15000
        setRequestProperty("X-Jarvis-Token", config.pairingToken)
    }
    try {
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        val json = JSONObject(text)
        val list = mutableListOf<Skill>()
        val categories = listOf("utility", "phone", "web", "ai", "productivity")
        for (cat in categories) {
            val arr = json.optJSONArray(cat) ?: continue
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                list.add(Skill(
                    name = s.optString("name", ""),
                    description = s.optString("description", ""),
                    category = cat.uppercase(),
                    type = s.optString("type", "utility")
                ))
            }
        }
        return list
    } finally {
        conn.disconnect()
    }
}

private fun runSkill(config: JarvisConfig, skillName: String, input: String): String {
    val base = config.brainUrl.trimEnd('/')
    val url = URL("$base/api/utility/run")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 15000
        readTimeout = 20000
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("X-Jarvis-Token", config.pairingToken)
    }
    try {
        val body = JSONObject().put("skill", skillName).put("input", input).put("params", JSONObject().put("text", input).put("query", input))
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = if (code in 200..299) {
            conn.inputStream.bufferedReader().use { it.readText() }
        } else {
            conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
        }
        return try {
            val json = JSONObject(text)
            json.optString("result", json.optString("output", json.toString(2)))
        } catch (e: Exception) {
            text.take(500)
        }
    } finally {
        conn.disconnect()
    }
}

private fun getFallbackSkills(): List<Skill> = listOf(
    Skill("get_weather", "Weather forecast", "UTILITY"),
    Skill("get_news", "Latest news", "UTILITY"),
    Skill("translate", "Translate text", "UTILITY"),
    Skill("solve_math", "Math problems", "UTILITY"),
    Skill("define_word", "Word definitions", "UTILITY"),
    Skill("convert_unit", "Unit conversion", "UTILITY"),
    Skill("get_joke", "Jokes", "UTILITY"),
    Skill("get_fact", "Fun facts", "UTILITY"),
    Skill("convert_currency", "Currency conversion", "UTILITY"),
    Skill("find_synonyms", "Synonyms", "UTILITY"),
    Skill("get_ip_info", "IP info", "UTILITY"),
    Skill("screen_ocr", "Screen OCR", "PHONE"),
    Skill("create_reminder", "Create reminder", "PHONE"),
    Skill("analyze_usage", "App usage", "PHONE"),
    Skill("battery_tips", "Battery tips", "PHONE"),
    Skill("focus_mode", "Focus mode", "PHONE"),
    Skill("organize_files", "Organize files", "PHONE"),
    Skill("web_search", "Web search", "WEB"),
    Skill("read_page", "Read page", "WEB"),
    Skill("summarize", "Summarize", "WEB"),
    Skill("shorten_url", "Shorten URL", "WEB"),
    Skill("run_code", "Run code", "AI"),
    Skill("sentiment", "Sentiment analysis", "AI"),
    Skill("generate_name", "Generate names", "AI"),
    Skill("find_emoji", "Find emoji", "AI"),
    Skill("lorem_ipsum", "Lorem ipsum", "AI"),
    Skill("calculate_age", "Calculate age", "AI"),
    Skill("roman_numeral", "Roman numerals", "AI"),
    Skill("calculate_hours", "Calculate hours", "AI"),
    Skill("tts_config", "TTS config", "AI"),
    Skill("create_email", "Create email", "PRODUCTIVITY"),
    Skill("plan_day", "Plan day", "PRODUCTIVITY"),
    Skill("track_health", "Track health", "PRODUCTIVITY"),
    Skill("plan_workout", "Plan workout", "PRODUCTIVITY"),
    Skill("plan_study", "Plan study", "PRODUCTIVITY"),
    Skill("find_recipe", "Find recipe", "PRODUCTIVITY"),
    Skill("generate_invoice", "Generate invoice", "PRODUCTIVITY"),
    Skill("plan_trip", "Plan trip", "PRODUCTIVITY")
)
