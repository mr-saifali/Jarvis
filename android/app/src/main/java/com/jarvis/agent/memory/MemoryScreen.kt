package com.jarvis.agent.memory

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.data.MarcusConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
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

data class Memory(
    val id: String,
    val text: String,
    val source: String = "",
    val createdAt: String = ""
)

@Composable
fun MemoryScreen(config: MarcusConfig) {
    val scope = rememberCoroutineScope()
    var memories by remember { mutableStateOf<List<Memory>>(emptyList()) }
    var newMemory by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var statusIsError by remember { mutableStateOf(false) }

    // Load memories on first composition
    LaunchedEffect(Unit) {
        isLoading = true
        scope.launch {
            try {
                memories = withContext(Dispatchers.IO) { fetchMemories(config) }
                statusIsError = false
            } catch (e: Exception) {
                status = "Load failed: ${e.message}"
                statusIsError = true
            } finally {
                isLoading = false
            }
        }
    }

    val filteredMemories = if (searchQuery.isBlank()) memories
        else memories.filter { it.text.contains(searchQuery, ignoreCase = true) }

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
                    Text("🧠", fontSize = 24.sp)
                    Column {
                        Text("MEMORY VAULT", fontFamily = FontFamily.Monospace, fontSize = 12.sp, letterSpacing = 2.sp, color = TitaniumGold, fontWeight = FontWeight.Bold)
                        Text("${memories.size} memories stored", fontSize = 13.sp, color = MutedSlate)
                    }
                }
                if (isLoading) {
                    CircularProgressIndicator(color = ArcCyan, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }

        // ADD NEW MEMORY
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
                Text("ADD MEMORY", fontFamily = FontFamily.Monospace, fontSize = 10.sp, letterSpacing = 1.5.sp, color = ArcCyan)
                OutlinedTextField(
                    value = newMemory,
                    onValueChange = { newMemory = it },
                    placeholder = { Text("What should Marcus remember?", color = MutedSlate, fontSize = 13.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ArcCyan, unfocusedBorderColor = GlassBorder,
                        focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = ArcCyan
                    ),
                    shape = RoundedCornerShape(12.dp),
                    minLines = 2,
                    maxLines = 4
                )
                Button(
                    onClick = {
                        if (newMemory.isBlank()) return@Button
                        val text = newMemory
                        scope.launch {
                            val saved = try {
                                withContext(Dispatchers.IO) { addMemory(config, text) }
                            } catch (e: Exception) {
                                status = "Save unconfirmed: ${e.message}. Check the list before retrying."
                                statusIsError = true
                                return@launch
                            }
                            if (saved == 0) {
                                status = "No memory saved; Brain accepted no new fact"
                                statusIsError = true
                                return@launch
                            }
                            newMemory = ""
                            status = "Memory saved"
                            statusIsError = false
                            try {
                                memories = withContext(Dispatchers.IO) { fetchMemories(config) }
                            } catch (e: Exception) {
                                status = "Memory saved, but list refresh failed. Reopen Memory to verify."
                                statusIsError = true
                            }
                        }
                    },
                    enabled = newMemory.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)),
                    colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidBlack),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text("SAVE TO VAULT", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = 0.5.sp)
                }
                if (status.isNotEmpty()) {
                    Text(
                        status,
                        fontSize = 11.sp,
                        color = if (statusIsError) Color(0xFFFF8FA0) else SuccessNeon,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // SEARCH
        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search memories...", color = MutedSlate, fontSize = 13.sp, fontFamily = FontFamily.Monospace) },
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = TitaniumGold, unfocusedBorderColor = GlassBorder,
                    focusedTextColor = IceWhite, unfocusedTextColor = IceWhite, cursorColor = TitaniumGold
                ),
                shape = RoundedCornerShape(24.dp),
                singleLine = true
            )
        }

        // MEMORY LIST
        items(filteredMemories, key = { it.id }) { memory ->
            MemoryCard(
                memory = memory,
                onDelete = {
                    scope.launch {
                        try {
                            val deleted = withContext(Dispatchers.IO) { deleteMemory(config, memory.id) }
                            if (deleted > 0) {
                                memories = memories.filter { it.id != memory.id }
                                status = "Memory deleted"
                                statusIsError = false
                            } else {
                                status = "Brain confirmed no deletion; refresh before retrying"
                                statusIsError = true
                            }
                        } catch (e: Exception) {
                            status = "Delete unconfirmed: ${e.message ?: "connection error"}. Refresh before retrying."
                            statusIsError = true
                        }
                    }
                }
            )
        }

        // EMPTY STATE
        if (filteredMemories.isEmpty() && !isLoading) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("🧠", fontSize = 48.sp)
                    Text(if (searchQuery.isBlank()) "No memories yet" else "No matches", fontSize = 16.sp, color = IceWhite, fontWeight = FontWeight.Medium)
                    Text(
                        if (searchQuery.isBlank()) "Add your first memory above" else "Try a different search",
                        fontSize = 13.sp, color = MutedSlate, textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
fun MemoryCard(memory: Memory, onDelete: () -> Unit) {
    var showDelete by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(4.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(GlassSurface)
            .border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
            .clickable { showDelete = !showDelete }
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("📌", fontSize = 12.sp)
                Text(memory.source.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 8.sp, letterSpacing = 1.5.sp, color = TitaniumGold)
            }
            if (memory.createdAt.isNotEmpty()) {
                Text(memory.createdAt.take(10), fontFamily = FontFamily.Monospace, fontSize = 8.sp, color = MutedSlate)
            }
        }
        Text(memory.text, fontSize = 13.sp, color = IceWhite, lineHeight = 18.sp)
        if (showDelete) {
            Button(
                onClick = { confirmDelete = true },
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0x33FF4D6A), contentColor = Color(0xFFFF8FA0)),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                Text("DELETE MEMORY", fontFamily = FontFamily.Monospace, fontSize = 11.sp, letterSpacing = 1.5.sp)
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this memory?") },
            text = { Text("This permanently deletes the selected memory. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("DELETE") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("CANCEL") }
            }
        )
    }
}

private fun fetchMemories(config: MarcusConfig): List<Memory> {
    val base = config.brainUrl.trimEnd('/')
    val url = URL("$base/api/memory")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 10000
        readTimeout = 15000
        setRequestProperty("X-Jarvis-Token", config.pairingToken)
    }
    try {
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        val json = JSONObject(text)
        val arr = json.optJSONArray("memories") ?: return emptyList()
        val list = mutableListOf<Memory>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            list.add(Memory(
                id = m.optString("id", "$i"),
                text = m.optString("text", ""),
                source = m.optString("source", "user"),
                createdAt = m.optString("created_at", m.optString("createdAt", ""))
            ))
        }
        return list
    } finally {
        conn.disconnect()
    }
}

private fun addMemory(config: MarcusConfig, text: String): Int {
    val base = config.brainUrl.trimEnd('/')
    val url = URL("$base/api/memory")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        connectTimeout = 10000
        readTimeout = 15000
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        setRequestProperty("X-Jarvis-Token", config.pairingToken)
    }
    try {
        conn.outputStream.use { it.write(JSONObject().put("text", text).toString().toByteArray()) }
        val response = conn.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(response).optJSONArray("remembered")?.length() ?: 0
    } finally {
        conn.disconnect()
    }
}

private fun deleteMemory(config: MarcusConfig, id: String): Int {
    val base = config.brainUrl.trimEnd('/')
    val url = URL("$base/api/memory?id=${java.net.URLEncoder.encode(id, "UTF-8")}")
    val conn = (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "DELETE"
        connectTimeout = 10000
        readTimeout = 15000
        setRequestProperty("X-Jarvis-Token", config.pairingToken)
    }
    try {
        val response = conn.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(response).optInt("deleted", 0)
    } finally {
        conn.disconnect()
    }
}
