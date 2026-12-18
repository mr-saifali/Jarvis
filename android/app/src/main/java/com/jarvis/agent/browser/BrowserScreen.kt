package com.jarvis.agent.browser

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import java.net.URLEncoder

private val VoidBlack = Color(0xFF030508)
private val GlassSurface = Color(0xB00B111A)
private val GlassBorder = Color(0x2900E5FF)
private val ArcCyan = Color(0xFF00E5FF)
private val TitaniumGold = Color(0xFFF5C451)
private val IceWhite = Color(0xFFF2F8FF)
private val MutedSlate = Color(0xFF6C8198)
private val SuccessNeon = Color(0xFF00FF88)

data class BrowserAction(
    val name: String,
    val icon: String,
    val desc: String,
    val endpoint: String,
    val method: String = "POST",
    val inputLabel: String = ""
)

val browserActions = listOf(
    BrowserAction("Open URL", "🌐", "Open any webpage", "/api/agent/browser", "POST", "URL to open"),
    BrowserAction("Search Web", "🔍", "Search & open results", "/api/agent/browser", "POST", "Search query"),
    BrowserAction("Get Links", "🔗", "Extract all links", "/api/agent/inspect", "POST", "Page URL"),
    BrowserAction("Get Text", "📝", "Extract page text", "/api/agent/inspect", "POST", "Page URL"),
    BrowserAction("Get Images", "🖼️", "Extract images", "/api/agent/inspect", "POST", "Page URL"),
    BrowserAction("Page Meta", "🏷️", "Page metadata", "/api/agent/inspect", "POST", "Page URL"),
    BrowserAction("Find on Page", "🔎", "Find text on page", "/api/agent/browser", "POST", "Text to find"),
    BrowserAction("Bookmarks", "⭐", "Get bookmarks", "/api/agent/browser", "POST"),
    BrowserAction("History", "🕐", "Get browsing history", "/api/agent/browser", "POST")
)

@Composable
fun BrowserScreen(config: JarvisConfig) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedAction by remember { mutableStateOf<BrowserAction?>(null) }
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("🌐", fontSize = 24.sp)
                Column {
                    Text("BROWSER CONTROL", fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 2.sp, color = ArcCyan, fontWeight = FontWeight.Bold)
                    Text("Full web automation suite", fontSize = 13.sp, color = MutedSlate)
                }
            }
        }

        // QUICK OPEN
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(8.dp, RoundedCornerShape(18.dp))
                    .clip(RoundedCornerShape(18.dp))
                    .background(GlassSurface)
                    .border(1.dp, GlassBorder, RoundedCornerShape(18.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("QUICK OPEN", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = ArcCyan)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = { Text("https://example.com", color = MutedSlate, fontSize = 13.sp, fontFamily = FontFamily.Monospace) },
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ArcCyan, unfocusedBorderColor = GlassBorder,
                            focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = ArcCyan
                        ),
                        shape = RoundedCornerShape(24.dp),
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            if (inputText.isBlank()) return@Button
                            val url = if (inputText.startsWith("http")) inputText else "https://$inputText"
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            } catch (e: Exception) {
                                result = "Cannot open: ${e.message}"
                            }
                        },
                        modifier = Modifier.clip(RoundedCornerShape(24.dp)),
                        colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidBlack),
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Text("OPEN", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    }
                }
            }
        }

        // ACTION GRID
        item {
            Text("BROWSER ACTIONS // ${browserActions.size} TOOLS", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = MutedSlate)
        }

        items(browserActions.chunked(2)) { rowItems ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                rowItems.forEach { action ->
                    BrowserActionCard(
                        action = action,
                        isSelected = selectedAction?.name == action.name,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            selectedAction = if (selectedAction?.name == action.name) null else action
                            inputText = ""
                            result = ""
                        }
                    )
                }
                if (rowItems.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }

        // SELECTED ACTION DETAIL
        selectedAction?.let { action ->
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(8.dp, RoundedCornerShape(18.dp))
                        .clip(RoundedCornerShape(18.dp))
                        .background(GlassSurface)
                        .border(1.dp, TitaniumGold.copy(alpha = 0.3f), RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(action.icon, fontSize = 20.sp)
                        Column {
                            Text(action.name.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.5.sp, color = TitaniumGold, fontWeight = FontWeight.Bold)
                            Text(action.desc, fontSize = 12.sp, color = MutedSlate)
                        }
                    }
                    if (action.inputLabel.isNotEmpty()) {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            label = { Text(action.inputLabel, color = MutedSlate, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = TitaniumGold, unfocusedBorderColor = GlassBorder,
                                focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = TitaniumGold
                            ),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true
                        )
                    }
                    Button(
                        onClick = {
                            if (action.inputLabel.isNotEmpty() && inputText.isBlank()) return@Button
                            isLoading = true
                            result = ""
                            scope.launch {
                                try {
                                    result = withContext(Dispatchers.IO) { runBrowserAction(config, action, inputText) }
                                } catch (e: Exception) {
                                    result = "Error: ${e.message}"
                                } finally {
                                    isLoading = false
                                }
                            }
                        },
                        enabled = !isLoading,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)),
                        colors = ButtonDefaults.buttonColors(containerColor = TitaniumGold, contentColor = VoidBlack),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        Text(if (isLoading) "EXECUTING..." else "RUN ${action.name.uppercase()}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    if (result.isNotEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().background(VoidBlack.copy(alpha = 0.5f), RoundedCornerShape(12.dp)).padding(12.dp)
                        ) {
                            Text(result, fontSize = 12.sp, color = SuccessNeon, fontFamily = FontFamily.Monospace, lineHeight = 18.sp, maxLines = 20)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun BrowserActionCard(action: BrowserAction, isSelected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier = modifier
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(if (isSelected) TitaniumGold.copy(alpha = 0.15f) else GlassSurface)
            .border(1.dp, if (isSelected) TitaniumGold else GlassBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(action.icon, fontSize = 20.sp)
            if (action.inputLabel.isNotEmpty()) {
                Text("INPUT", fontFamily = FontFamily.Monospace, fontSize = 7.sp, letterSpacing = 1.sp, color = MutedSlate,
                    modifier = Modifier.background(GlassSurface, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
            }
        }
        Text(action.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (isSelected) TitaniumGold else IceWhite)
        Text(action.desc, fontSize = 9.sp, color = MutedSlate, maxLines = 2, lineHeight = 12.sp)
    }
}

private fun runBrowserAction(config: JarvisConfig, action: BrowserAction, input: String): String {
    val base = config.brainUrl.trimEnd('/')
    val url = URL("$base${action.endpoint}")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = action.method
        connectTimeout = 15000
        readTimeout = 20000
        setRequestProperty("X-Jarvis-Token", config.pairingToken)
        if (action.method == "POST") {
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
    }
    try {
        if (action.method == "POST") {
            val body = when {
                action.name == "Open URL" -> JSONObject().put("action", "open_url").put("url", input)
                action.name == "Search Web" -> JSONObject().put("action", "search_and_open").put("query", input)
                action.name == "Get Links" -> JSONObject().put("action", "get_page_links").put("url", input)
                action.name == "Get Text" -> JSONObject().put("action", "get_page_text").put("url", input)
                action.name == "Get Images" -> JSONObject().put("action", "get_page_images").put("url", input)
                action.name == "Page Meta" -> JSONObject().put("action", "get_page_meta").put("url", input)
                action.name == "Find on Page" -> JSONObject().put("action", "find_on_page").put("text", input)
                action.name == "Bookmarks" -> JSONObject().put("action", "get_bookmarks")
                action.name == "History" -> JSONObject().put("action", "get_history")
                else -> JSONObject().put("text", input)
            }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = conn.responseCode
        val text = if (code in 200..299) {
            conn.inputStream.bufferedReader().use { it.readText() }
        } else {
            conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
        }
        return try {
            val json = JSONObject(text)
            json.optString("result", json.optString("output", json.optString("text", json.toString(2))))
        } catch (e: Exception) {
            text.take(1000)
        }
    } finally {
        conn.disconnect()
    }
}
