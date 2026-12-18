package com.jarvis.agent.youtube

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
private val YouTubeRed = Color(0xFFFF0000)
private val IceWhite = Color(0xFFF2F8FF)
private val MutedSlate = Color(0xFF6C8198)

data class YouTubeResult(
    val title: String,
    val url: String,
    val channel: String = "",
    val duration: String = ""
)

@Composable
fun YouTubeScreen(config: JarvisConfig) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<YouTubeResult>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    // Quick search suggestions
    val suggestions = listOf("AI news", "Coding tutorial", "Music", "Podcast", "Tech review")

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(16.dp)
    ) {
        // HEADER
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("▶️", fontSize = 24.sp)
                Column {
                    Text("YOUTUBE PLAYER", fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 2.sp, color = YouTubeRed, fontWeight = FontWeight.Bold)
                    Text("Search & play any video", fontSize = 13.sp, color = MutedSlate)
                }
            }
        }

        // SEARCH BAR
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search YouTube...", color = MutedSlate, fontSize = 14.sp) },
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = YouTubeRed, unfocusedBorderColor = GlassBorder,
                        focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = YouTubeRed
                    ),
                    shape = RoundedCornerShape(24.dp),
                    singleLine = true
                )
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .shadow(8.dp, RoundedCornerShape(24.dp))
                        .clip(RoundedCornerShape(24.dp))
                        .background(if (searchQuery.isNotBlank()) YouTubeRed else GlassSurface)
                        .border(1.dp, if (searchQuery.isNotBlank()) YouTubeRed else GlassBorder, RoundedCornerShape(24.dp))
                        .clickable(enabled = searchQuery.isNotBlank()) {
                            isLoading = true
                            error = ""
                            scope.launch {
                                try {
                                    results = withContext(Dispatchers.IO) { searchYouTube(config, searchQuery) }
                                } catch (e: Exception) {
                                    error = "Search failed: ${e.message}"
                                    results = emptyList()
                                } finally {
                                    isLoading = false
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text("🔍", fontSize = 18.sp)
                }
            }
        }

        // SUGGESTIONS
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                suggestions.take(3).forEach { s ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(GlassSurface)
                            .border(1.dp, GlassBorder, RoundedCornerShape(16.dp))
                            .clickable { searchQuery = s }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(s, fontSize = 11.sp, color = ArcCyan, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }

        // LOADING
        if (isLoading) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(color = YouTubeRed, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("Searching YouTube...", fontSize = 13.sp, color = MutedSlate, fontFamily = FontFamily.Monospace)
                }
            }
        }

        // ERROR
        if (error.isNotEmpty()) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().background(Color(0x33FF4D6A), RoundedCornerShape(12.dp)).padding(12.dp)
                ) {
                    Text(error, fontSize = 12.sp, color = Color(0xFFFF8FA0), fontFamily = FontFamily.Monospace)
                }
            }
        }

        // RESULTS
        items(results) { video ->
            YouTubeVideoCard(video = video, onClick = {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(video.url))
                    context.startActivity(intent)
                } catch (e: Exception) {
                    // Fallback: open in browser
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(video.url))
                    context.startActivity(intent)
                }
            })
        }

        // EMPTY STATE
        if (results.isEmpty() && !isLoading && error.isEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("▶️", fontSize = 48.sp)
                    Text("Search for videos", fontSize = 16.sp, color = IceWhite, fontWeight = FontWeight.Medium)
                    Text("Type a query and hit search,\nor tap a suggestion above", fontSize = 13.sp, color = MutedSlate, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
    }
}

@Composable
fun YouTubeVideoCard(video: YouTubeResult, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(GlassSurface)
            .border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Thumbnail placeholder
        Box(
            modifier = Modifier
                .size(80.dp, 48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x33FF0000)),
            contentAlignment = Alignment.Center
        ) {
            Text("▶️", fontSize = 20.sp)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(video.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = IceWhite, maxLines = 2)
            if (video.channel.isNotEmpty()) {
                Text(video.channel, fontSize = 11.sp, color = MutedSlate, maxLines = 1)
            }
        }
        Text("OPEN ↗", fontFamily = FontFamily.Monospace, fontSize = 9.sp, letterSpacing = 1.5.sp, color = YouTubeRed)
    }
}

private fun searchYouTube(config: JarvisConfig, query: String): List<YouTubeResult> {
    val base = config.brainUrl.trimEnd('/')
    val encoded = URLEncoder.encode(query, "UTF-8")
    val url = URL("$base/api/agent/youtube?q=$encoded")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 10000
        readTimeout = 15000
        setRequestProperty("X-Jarvis-Token", config.pairingToken)
    }
    try {
        val code = conn.responseCode
        if (code !in 200..299) throw RuntimeException("HTTP $code")
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        val json = JSONObject(text)
        val items = json.optJSONArray("results") ?: json.optJSONArray("items") ?: return emptyList()
        val results = mutableListOf<YouTubeResult>()
        for (i in 0 until minOf(10, items.length())) {
            val item = items.optJSONObject(i) ?: continue
            val videoId = item.optString("id", item.optString("videoId", ""))
            val title = item.optString("title", "Unknown")
            val channel = item.optString("channel", item.optString("channelTitle", ""))
            val url2 = if (videoId.isNotEmpty()) "https://www.youtube.com/watch?v=$videoId" else item.optString("url", "")
            if (url2.isNotEmpty()) {
                results.add(YouTubeResult(title, url2, channel))
            }
        }
        return results
    } finally {
        conn.disconnect()
    }
}
