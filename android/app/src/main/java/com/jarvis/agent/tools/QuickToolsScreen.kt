package com.jarvis.agent.tools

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

data class QuickTool(
    val id: String,
    val name: String,
    val icon: String,
    val color: Color,
    val endpoint: String,
    val method: String = "GET",
    val inputLabel: String = ""
)

val quickTools = listOf(
    QuickTool("weather", "Weather", "🌤️", Color(0xFF4DAAFF), "/api/utility/weather"),
    QuickTool("news", "News", "📰", Color(0xFFFF8C5A), "/api/utility/news"),
    QuickTool("translate", "Translate", "🌍", Color(0xFF4DFFAA), "/api/utility/translate", "POST", "Text to translate"),
    QuickTool("math", "Math Solver", "🧮", Color(0xFFB84DFF), "/api/utility/math", "POST", "Math problem"),
    QuickTool("define", "Dictionary", "📖", Color(0xFFFFD700), "/api/utility/define", "POST", "Word to define"),
    QuickTool("convert", "Converter", "💱", Color(0xFFFF4DAA), "/api/utility/convert", "POST", "Value to convert"),
    QuickTool("fun", "Fun Zone", "🎭", Color(0xFF4DFFFF), "/api/utility/fun")
)

@Composable
fun QuickToolsScreen(config: JarvisConfig) {
    val scope = rememberCoroutineScope()
    var selectedTool by remember { mutableStateOf<QuickTool?>(null) }
    var inputText by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(16.dp)
    ) {
        // HEADER
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("QUICK TOOLS", fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 2.sp, color = ArcCyan, fontWeight = FontWeight.Bold)
                Text("Instant utilities at your fingertips", fontSize = 13.sp, color = MutedSlate)
            }
        }

        // TOOL GRID
        items(quickTools.chunked(2)) { rowItems ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowItems.forEach { tool ->
                    QuickToolCard(
                        tool = tool,
                        isSelected = selectedTool?.id == tool.id,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            selectedTool = if (selectedTool?.id == tool.id) null else tool
                            inputText = ""
                            result = ""
                        }
                    )
                }
                if (rowItems.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }

        // SELECTED TOOL DETAIL
        selectedTool?.let { tool ->
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(8.dp, RoundedCornerShape(18.dp))
                        .clip(RoundedCornerShape(18.dp))
                        .background(GlassSurface)
                        .border(1.dp, tool.color.copy(alpha = 0.3f), RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tool.icon, fontSize = 24.sp)
                        Text(tool.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = IceWhite)
                    }

                    if (tool.inputLabel.isNotEmpty()) {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            label = { Text(tool.inputLabel, color = MutedSlate, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = tool.color, unfocusedBorderColor = GlassBorder,
                                focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = tool.color
                            ),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )
                    }

                    Button(
                        onClick = {
                            if (tool.inputLabel.isNotEmpty() && inputText.isBlank()) return@Button
                            isLoading = true
                            result = ""
                            scope.launch {
                                try {
                                    result = withContext(Dispatchers.IO) { callApi(config, tool, inputText) }
                                } catch (e: Exception) {
                                    result = "Error: ${e.message}"
                                } finally {
                                    isLoading = false
                                }
                            }
                        },
                        enabled = !isLoading,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)),
                        colors = ButtonDefaults.buttonColors(containerColor = tool.color, contentColor = VoidBlack),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        Text(if (isLoading) "LOADING..." else "RUN ${tool.name.uppercase()}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = 0.5.sp)
                    }

                    if (result.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(VoidBlack.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                                .border(1.dp, GlassBorder, RoundedCornerShape(12.dp))
                                .padding(12.dp)
                        ) {
                            Text(result, fontSize = 12.sp, color = SuccessNeon, fontFamily = FontFamily.Monospace, lineHeight = 18.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun QuickToolCard(tool: QuickTool, isSelected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier = modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(if (isSelected) tool.color.copy(alpha = 0.15f) else GlassSurface)
            .border(1.dp, if (isSelected) tool.color else GlassBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(tool.icon, fontSize = 28.sp)
        Text(tool.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (isSelected) tool.color else IceWhite)
        if (tool.inputLabel.isNotEmpty()) {
            Text("INPUT", fontFamily = FontFamily.Monospace, fontSize = 7.sp, letterSpacing = 1.5.sp, color = MutedSlate)
        } else {
            Text("ONE-TAP", fontFamily = FontFamily.Monospace, fontSize = 7.sp, letterSpacing = 1.5.sp, color = MutedSlate)
        }
    }
}

private fun callApi(config: JarvisConfig, tool: QuickTool, input: String): String {
    val base = config.brainUrl.trimEnd('/')
    val url = URL("$base${tool.endpoint}")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = tool.method
        connectTimeout = 10000
        readTimeout = 15000
        setRequestProperty("X-Jarvis-Token", config.pairingToken)
        if (tool.method == "POST") {
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
    }
    try {
        if (tool.method == "POST") {
            conn.outputStream.use { it.write(JSONObject().put("text", input).toString().toByteArray()) }
        }
        val code = conn.responseCode
        val text = if (code in 200..299) {
            conn.inputStream.bufferedReader().use { it.readText() }
        } else {
            conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
        }
        return try {
            val json = JSONObject(text)
            when {
                json.has("weather") -> formatWeather(json)
                json.has("articles") -> formatNews(json)
                json.has("translation") -> json.getString("translation")
                json.has("result") -> json.getString("result")
                json.has("definition") -> json.getString("definition")
                json.has("converted") -> json.getString("converted")
                json.has("joke") -> json.getString("joke")
                json.has("fact") -> json.getString("fact")
                else -> json.toString(2)
            }
        } catch (e: Exception) {
            text.take(500)
        }
    } finally {
        conn.disconnect()
    }
}

private fun formatWeather(json: JSONObject): String {
    val loc = json.optJSONObject("location")?.optString("name") ?: "Unknown"
    val temp = json.optJSONObject("current")?.optString("temperature") ?: "?"
    val cond = json.optJSONObject("current")?.optJSONObject("condition")?.optString("text") ?: ""
    val humid = json.optJSONObject("current")?.optString("humidity") ?: "?"
    return "📍 $loc\n🌡️ ${temp}°C\n☁️ $cond\n💧 Humidity: $humid%"
}

private fun formatNews(json: JSONObject): String {
    val articles = json.optJSONArray("articles") ?: return json.toString(2)
    val sb = StringBuilder()
    for (i in 0 until minOf(5, articles.length())) {
        val a = articles.optJSONObject(i) ?: continue
        sb.append("${i + 1}. ${a.optString("title", "No title")}\n")
        val src = a.optJSONObject("source")?.optString("name") ?: ""
        if (src.isNotEmpty()) sb.append("   📡 $src\n")
        sb.append("\n")
    }
    return sb.toString().trim()
}
