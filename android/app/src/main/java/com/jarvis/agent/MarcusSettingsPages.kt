package com.jarvis.agent

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.data.MarcusVoiceEngineKind
import com.jarvis.agent.data.MarcusVoiceStyle
import com.jarvis.agent.service.MarcusNeuralVoiceEngine
import com.jarvis.agent.service.MarcusVoiceEngine
import com.jarvis.agent.quick.AssistantSetup
import com.jarvis.agent.service.MarcusAccessibilityService
import com.jarvis.agent.service.MarcusNotificationService
import com.jarvis.agent.service.StarkPhoneState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import com.jarvis.agent.service.FloatingChatHeadService
import com.jarvis.agent.service.island.DynamicIslandPositionManager
import com.jarvis.agent.service.island.PermissionManager

internal data class AgentMemoryItem(
    val id: String,
    val text: String,
    val source: String,
    val createdAt: String
)

internal data class AgentAutomationItem(
    val id: String,
    val name: String,
    val kind: String,
    val enabled: Boolean,
    val detail: String
)

private fun errorText(error: Exception): String {
    val message = error.message?.trim().orEmpty()
    return if (message.isBlank()) {
        "The request could not be confirmed. Check the connection and try again."
    } else {
        message.take(240)
    }
}

private fun parseMemories(response: JSONObject): List<AgentMemoryItem> {
    val json = response.optJSONArray("memories") ?: JSONArray()
    return (0 until json.length()).mapNotNull { index ->
        val item = json.optJSONObject(index) ?: return@mapNotNull null
        val text = item.optString("text", item.optString("content", "")).trim()
        if (text.isEmpty()) return@mapNotNull null
        AgentMemoryItem(
            id = item.optString("id", "memory-$index"),
            text = text,
            source = item.optString("source", "user"),
            createdAt = item.optString("created_at", item.optString("createdAt", ""))
        )
    }
}

private fun parseAutomations(response: JSONObject): List<AgentAutomationItem> {
    val result = mutableListOf<AgentAutomationItem>()
    val tasks = response.optJSONArray("tasks") ?: JSONArray()
    for (index in 0 until tasks.length()) {
        val item = tasks.optJSONObject(index) ?: continue
        val schedule = when (item.optString("schedule_type", "")) {
            "once" -> item.optString("run_at", "One-time schedule")
            "cron" -> "Cron · ${item.optString("cron_expr", "")}"
            "interval" -> "Every ${item.optInt("interval_seconds", 0)} seconds"
            else -> "Schedule"
        }
        result.add(
            AgentAutomationItem(
                id = item.optString("id"),
                name = item.optString("name", "Automation"),
                kind = "task",
                enabled = item.optBoolean("enabled", false),
                detail = schedule
            )
        )
    }
    val rules = response.optJSONArray("rules") ?: JSONArray()
    for (index in 0 until rules.length()) {
        val item = rules.optJSONObject(index) ?: continue
        result.add(
            AgentAutomationItem(
                id = item.optString("id"),
                name = item.optString("name", "Automation rule"),
                kind = "rule",
                enabled = item.optBoolean("enabled", false),
                detail = "Event · ${item.optString("event_type", "rule")}"
            )
        )
    }
    return result.filter { it.id.isNotBlank() }
}

@Composable
internal fun AgentPageTitle(title: String, subtitle: String) {
    Column(
        modifier = Modifier.riseIn(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 4.dp, height = 22.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(brandButtonBrush())
            )
            Spacer(modifier = Modifier.width(10.dp))
            GradientText(title, fontSize = 22.sp, lineHeight = 28.sp)
        }
        Text(
            subtitle,
            color = MarcusColors.current.secondaryText,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(start = 14.dp)
        )
    }
}

@Composable
private fun AgentStatus(text: String, error: Boolean = false) {
    if (text.isBlank()) return
    StatusBanner(text = text, isError = error)
}

@Composable
internal fun MemoryPage(
    config: MarcusConfig,
    enabled: Boolean,
    onOpenConnections: () -> Unit
) {
    val client = remember(config) { MarcusApiClient(config) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var memories by remember { mutableStateOf<List<AgentMemoryItem>>(emptyList()) }
    var draft by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf("") }
    var statusError by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<AgentMemoryItem?>(null) }

    suspend fun fetch() {
        memories = parseMemories(client.listMemories())
    }

    fun refresh() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                fetch()
                status = ""
                statusError = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = errorText(e)
                statusError = true
            } finally {
                busy = false
            }
        }
    }

    fun save() {
        val text = draft.trim()
        if (text.isEmpty() || busy || !enabled) return
        busy = true
        scope.launch {
            try {
                val response = client.saveMemory(text)
                val count = response.optJSONArray("remembered")?.length() ?: 0
                if (count == 0) {
                    status = "Not saved. Write a clear fact and try again."
                    statusError = true
                } else {
                    draft = ""
                    try {
                        fetch()
                        status = "Memory saved."
                        statusError = false
                    } catch (e: Exception) {
                        status = "Saved. List did not refresh — reopen to verify."
                        statusError = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Save unconfirmed: ${errorText(e)}"
                statusError = true
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }
    val filtered = if (query.isBlank()) memories
    else memories.filter { it.text.contains(query, ignoreCase = true) || it.source.contains(query, ignoreCase = true) }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { AgentPageTitle("Memory", "Facts Marcus remembers about you.") }
            item { OwnerIdentityCard() }
            item { MarcusCoreCard() }
            item { PersonalMemoryCard(context) }
            item { SaifOSCard(context) }
            item { BrowserMultiTaskCard(context) }
            item { CloudDeckCard(context) }
            item {
                MarcusCard {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(2000) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = enabled && !busy,
                        minLines = 3,
                        maxLines = 5,
                        placeholder = { Text("e.g. I live in Patna. I prefer short morning briefs.") },
                        colors = MarcusFieldColors()
                    )
                    MarcusButton(
                        "Save memory",
                        ::save,
                        modifier = Modifier.fillMaxWidth(),
                        primary = true,
                        enabled = enabled && !busy && draft.isNotBlank()
                    )
                    Text(
                        "Only this form and explicit Remember requests are saved. Normal chat is not saved.",
                        color = MarcusColors.current.mutedText,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Search memories") },
                    colors = MarcusFieldColors()
                )
            }
            item { AgentStatus(status, statusError) }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = ::refresh, enabled = !busy) {
                        Text("Refresh", color = MarcusColors.current.accent, fontSize = 12.sp)
                    }
                }
            }
            if (statusError) {
                item {
                    TextButton(onClick = onOpenConnections) {
                        Text("Open Connections", color = MarcusColors.current.accent)
                    }
                }
            }
            if (busy) item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)), color = MarcusBrand.magenta, trackColor = MarcusColors.current.surfaceVariant) }
            items(items = filtered, key = { it.id }) { memory ->
                MarcusCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            memory.source.ifBlank { "user" },
                            color = MarcusColors.current.accent,
                                                        fontSize = 11.sp
                        )
                        TextButton(
                            onClick = { pendingDelete = memory },
                            enabled = !busy
                        ) { Text("Delete", color = MarcusColors.current.error, fontSize = 12.sp) }
                    }
                    Text(memory.text, color = MarcusColors.current.text, fontSize = 14.sp, lineHeight = 21.sp)
                    if (memory.createdAt.isNotBlank()) {
                        Text(memory.createdAt.take(10), color = MarcusColors.current.mutedText, fontSize = 11.sp)
                    }
                }
            }
            if (filtered.isEmpty() && !busy) {
                item {
                    Text(
                        if (query.isBlank()) "No memories yet. Add the first one above." else "No matching memories.",
                        color = MarcusColors.current.secondaryText,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                }
            }
        }
        pendingDelete?.let { memory ->
            AlertDialog(
                onDismissRequest = { if (!busy) pendingDelete = null },
                title = { Text("Delete this memory?") },
                text = {
                    Text(
                        modifier = Modifier
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                        text = buildString {
                            append("Review the exact memory:\n\n")
                            append(memory.text)
                            if (memory.source.isNotBlank()) append("\n\nSource: ").append(memory.source)
                            append("\n\nThis deletes it permanently.")
                        },
                        color = MarcusColors.current.secondaryText,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            val target = memory
                            pendingDelete = null
                            busy = true
                            scope.launch {
                                try {
                                    val response = client.deleteMemory(target.id)
                                    if (response.optInt("deleted", 0) > 0) {
                                        memories = memories.filterNot { it.id == target.id }
                                        status = "Memory deleted."
                                        statusError = false
                                    } else {
                                        status = "Brain confirmed no deletion. Refresh before retrying."
                                        statusError = true
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    status = "Delete unconfirmed: ${errorText(e)}"
                                    statusError = true
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    ) { Text("Delete") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDelete = null }, enabled = !busy) { Text("Cancel") }
                }
            )
        }
    }
}

@Composable
internal fun AutomationPage(
    config: MarcusConfig,
    enabled: Boolean,
    onOpenConnections: () -> Unit
) {
    val client = remember(config) { MarcusApiClient(config) }
    val scope = rememberCoroutineScope()
    var automations by remember { mutableStateOf<List<AgentAutomationItem>>(emptyList()) }
    var prompt by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf("") }
    var statusError by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<AgentAutomationItem?>(null) }

    suspend fun fetch() {
        automations = parseAutomations(client.listAutomations())
    }

    fun refresh() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                fetch()
                status = ""
                statusError = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = errorText(e)
                statusError = true
            } finally {
                busy = false
            }
        }
    }

    fun create() {
        val text = prompt.trim()
        if (text.isEmpty() || busy || !enabled) return
        busy = true
        scope.launch {
            try {
                val response = client.createAutomation(text)
                val task = response.optJSONObject("task")
                val rule = response.optJSONObject("rule")
                val accepted = task != null || rule != null
                if (!accepted) {
                    status = "No automation was created. ${response.optString("summary", "Describe a timed reminder or notification.")}"
                    statusError = true
                } else {
                    prompt = ""
                    try {
                        fetch()
                        status = when {
                            task != null -> "Schedule saved: ${task.optString("name", "Automation")}. Execution receipts remain separate."
                            else -> "Rule saved: ${rule?.optString("name", "Automation")}. Execution receipts remain separate."
                        }
                        statusError = false
                    } catch (e: Exception) {
                        status = "Saved. List did not refresh — reopen to verify."
                        statusError = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Automation not confirmed: ${errorText(e)}"
                statusError = true
            } finally {
                busy = false
            }
        }
    }

    fun toggle(item: AgentAutomationItem, desired: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                client.setAutomationEnabled(item.id, item.kind, desired)
                fetch()
                status = "Automation updated."
                statusError = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Update unconfirmed: ${errorText(e)}"
                statusError = true
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val filteredAutomations = if (query.isBlank()) automations
    else automations.filter {
        it.name.contains(query, ignoreCase = true) || it.detail.contains(query, ignoreCase = true)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { AgentPageTitle("Automation", "Create a schedule or rule.") }
            item {
                MarcusCard {
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it.take(1000) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = enabled && !busy,
                        minLines = 3,
                        maxLines = 5,
                        placeholder = { Text("Every day at 08:00 notify me to drink water") },
                        colors = MarcusFieldColors()
                    )
                    Text(
                        "Examples: ‘In 30 minutes notify me to stretch’ · ‘Every day at 08:00 turn on DND’ · ‘When battery is low, warn me’",
                        color = MarcusColors.current.mutedText,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                    MarcusButton(
                        "Create automation",
                        ::create,
                        modifier = Modifier.fillMaxWidth(),
                        primary = true,
                        enabled = enabled && !busy && prompt.isNotBlank()
                    )
                    Text(
                        "Only validated safe actions run on this phone. Calls, messages and sensitive steps ask for approval first.",
                        color = MarcusColors.current.secondaryText,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
            item { AgentStatus(status, statusError) }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = ::refresh, enabled = !busy) {
                        Text("Refresh", color = MarcusColors.current.accent, fontSize = 12.sp)
                    }
                }
            }
            if (statusError) {
                item {
                    TextButton(onClick = onOpenConnections) {
                        Text("Open Connections", color = MarcusColors.current.accent)
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Search automations") },
                    colors = MarcusFieldColors()
                )
            }
            if (busy) item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)), color = MarcusBrand.magenta, trackColor = MarcusColors.current.surfaceVariant) }
            items(items = filteredAutomations, key = { "${it.kind}:${it.id}" }) { automation ->
                MarcusCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(automation.name, color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                            Text(automation.detail, color = MarcusColors.current.secondaryText, fontSize = 11.sp)
                        }
                        MarcusSwitch(
                            checked = automation.enabled,
                            onCheckedChange = { toggle(automation, it) },
                            enabled = !busy
                        )
                    }
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            if (automation.enabled) "Enabled" else "Disabled",
                            color = MarcusColors.current.mutedText,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { pendingDelete = automation }, enabled = !busy) {
                            Text("Delete", color = MarcusColors.current.error, fontSize = 12.sp)
                        }
                    }
                }
            }
            if (filteredAutomations.isEmpty() && !busy) {
                item {
                    Text(
                        if (automations.isEmpty()) "No automations on this phone yet. Create one above."
                        else "No matching automations.",
                        color = MarcusColors.current.secondaryText,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                }
            }
        }
        pendingDelete?.let { automation ->
            AlertDialog(
                onDismissRequest = { if (!busy) pendingDelete = null },
                title = { Text("Delete automation?") },
                text = { Text("Delete “${automation.name}” from this phone? This does not delete its previous execution receipts.") },
                confirmButton = {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            val target = automation
                            pendingDelete = null
                            busy = true
                            scope.launch {
                                try {
                                    val response = client.deleteAutomation(target.id, target.kind)
                                    if (response.optBoolean("deleted", false)) {
                                        automations = automations.filterNot { it.id == target.id && it.kind == target.kind }
                                        status = "Automation deleted."
                                        statusError = false
                                    } else {
                                        status = "Delete was not confirmed. Refresh before retrying."
                                        statusError = true
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    status = "Delete unconfirmed: ${errorText(e)}"
                                    statusError = true
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    ) { Text("Delete") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDelete = null }, enabled = !busy) { Text("Cancel") }
                }
            )
        }
    }
}

@Composable
internal fun BriefPage(
    config: MarcusConfig,
    enabled: Boolean,
    onOpenConnections: () -> Unit
) {
    val client = remember(config) { MarcusApiClient(config) }
    val scope = rememberCoroutineScope()
    var brief by rememberSaveable { mutableStateOf("") }
    var modelUsed by remember { mutableStateOf(false) }
    var generatedAt by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf("") }
    var statusError by remember { mutableStateOf(false) }

    suspend fun fetch() {
        val response = client.dailyBriefing()
        val text = response.optString("text", response.optString("summary", "")).trim()
        if (text.isEmpty()) throw IllegalStateException("Brain returned an empty brief.")
        brief = text
        modelUsed = response.optBoolean("modelUsed", false)
        generatedAt = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date())
    }

    fun refresh() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                fetch()
                status = ""
                statusError = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = errorText(e)
                statusError = true
            } finally {
                busy = false
            }
        }
    }

    fun remindDaily() {
        if (busy || !enabled) return
        busy = true
        scope.launch {
            try {
                val response = client.createAutomation("Every day at 08:00 notify me to open my Marcus brief")
                if (response.optJSONObject("task") == null) {
                    status = "Reminder was not created."
                    statusError = true
                } else {
                    status = "Reminder saved for 08:00 daily."
                    statusError = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Reminder not confirmed: ${errorText(e)}"
                statusError = true
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { AgentPageTitle("Daily brief", "Battery, unread notifications and today's tasks.") }
        item {
            MarcusCard {
                if (busy && brief.isBlank()) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)), color = MarcusBrand.magenta, trackColor = MarcusColors.current.surfaceVariant)
                }
                Text(
                    brief.ifBlank { "No brief yet. Tap Refresh." },
                    color = MarcusColors.current.text,
                    fontSize = 15.sp,
                    lineHeight = 23.sp
                )
                Text(
                    if (modelUsed) "Uses AI" else "Phone data only · no AI",
                    color = MarcusColors.current.accent,
                                        fontSize = 11.sp
                )
                if (generatedAt.isNotBlank()) {
                    Text(
                        "Generated $generatedAt",
                        color = MarcusColors.current.mutedText,
                        fontSize = 11.sp
                    )
                }
                MarcusButton(
                    "Refresh brief",
                    ::refresh,
                    modifier = Modifier.fillMaxWidth(),
                    primary = true,
                    enabled = enabled && !busy
                )
            }
        }
        item {
            MarcusCard {
                Text("Daily reminder", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                Text(
                    "Sends a reminder at 08:00. Open this page for a fresh brief.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                MarcusButton(
                    "Remind daily at 08:00",
                    ::remindDaily,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled && !busy
                )
            }
        }
        item { AgentStatus(status, statusError) }
        if (statusError) {
            item {
                TextButton(onClick = onOpenConnections) {
                    Text("Open Connections", color = MarcusColors.current.accent)
                }
            }
        }
    }
}

@Composable
internal fun ConnectionsPage(
    config: MarcusConfig,
    phoneState: StarkPhoneState,
    pairingPaused: Boolean,
    operatorProfile: OperatorProfile,
    busy: Boolean,
    onSaveConnection: (String, String) -> Unit,
    onDownloadPairingJson: () -> Unit,
    onPairNow: () -> Unit,
    onProfileChange: (OperatorProfile) -> Unit,
    onVoiceFeedbackChange: (Boolean) -> Unit,
    onLocalFirstChange: (Boolean) -> Unit,
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var jsonCopied by remember { mutableStateOf(false) }
    var brainUrl by remember { mutableStateOf(config.brainUrl) }
    var pairingToken by remember { mutableStateOf(config.pairingToken) }
    var showToken by remember { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var profileExpanded by rememberSaveable { mutableStateOf(false) }
    var assistantExpanded by rememberSaveable { mutableStateOf(false) }
    var voiceFeedback by remember { mutableStateOf(config.voiceFeedback) }
    var localFirst by remember { mutableStateOf(config.localFirst) }
    var profileDraft by remember(operatorProfile) { mutableStateOf(operatorProfile) }

    LaunchedEffect(config.brainUrl, config.pairingToken) {
        brainUrl = config.brainUrl
        pairingToken = config.pairingToken
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
        item { AgentPageTitle("Connections", "Brain pairing, preferences and phone permissions.") }
        item {
            MarcusCard {
                Text("Brain pairing", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                Text(
                    if (pairingPaused) "Pairing needs attention" else "Paired · Pair now verifies the link",
                    color = if (pairingPaused) MarcusColors.current.warning else MarcusColors.current.secondaryText,
                    fontSize = 12.sp
                )
                Text("Device ID", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
                Text(config.deviceId, color = MarcusColors.current.accentSoft, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MarcusButton(
                        "Download JSON",
                        onDownloadPairingJson,
                        modifier = Modifier.weight(1f),
                        enabled = !busy && config.pairingToken.isNotBlank()
                    )
                    MarcusButton(
                        "Pair now",
                        onPairNow,
                        modifier = Modifier.weight(1f),
                        primary = true,
                        enabled = !busy && config.pairingToken.isNotBlank()
                    )
                }
                MarcusButton(
                    if (jsonCopied) "Copied ✓ paste into Vercel JARVIS_DEVICE_TOKENS" else "Copy JSON for Vercel",
                    {
                        runCatching {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(config.pairingJson()))
                            jsonCopied = true
                            onStatus("Copied this phone's JSON (device-id and token). Paste it as the whole Vercel JARVIS_DEVICE_TOKENS value, Redeploy, then tap Pair now.", false)
                        }.getOrElse { onStatus("Copy failed: " + it.message, true) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy && config.pairingToken.isNotBlank()
                )
                Text(
                    "Uses the pairing token saved on this phone. Tap Pair now to verify the link with the Brain.",
                    color = MarcusColors.current.mutedText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
                TextButton(onClick = { advancedExpanded = !advancedExpanded }) {
                    Text(if (advancedExpanded) "Hide advanced" else "Advanced / self-hosted", color = MarcusColors.current.accent)
                }
                if (advancedExpanded) {
                    OutlinedTextField(
                        value = brainUrl,
                        onValueChange = { brainUrl = it },
                        enabled = !busy,
                        label = { Text("Brain URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = MarcusFieldColors()
                    )
                    OutlinedTextField(
                        value = pairingToken,
                        onValueChange = { pairingToken = it },
                        enabled = !busy,
                        label = { Text("Pairing token") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                        colors = MarcusFieldColors()
                    )
                    TextButton(onClick = { showToken = !showToken }) {
                        Text(if (showToken) "Hide token" else "Show token", color = MarcusColors.current.secondaryText)
                    }
                    MarcusButton(
                        if (brainUrl.isBlank() && pairingToken.isBlank()) "Remove pairing" else "Save connection",
                        {
                            val removing = brainUrl.isBlank() && pairingToken.isBlank()
                            if (!removing) {
                                val parsed = runCatching { java.net.URI(brainUrl.trim()) }.getOrNull()
                                val schemeOk = parsed?.scheme == "http" || parsed?.scheme == "https"
                                if (parsed == null || !schemeOk || parsed.host.isNullOrBlank()) {
                                    onStatus("Enter a valid Brain URL (https://your-brain.example) or clear both fields to remove pairing.", true)
                                    return@MarcusButton
                                }
                            }
                            onSaveConnection(brainUrl, pairingToken)
                            if (removing) brainUrl = MarcusConfig.DEFAULT_BRAIN_URL
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy
                    )
                    Text(
                        "Clear both fields and tap Remove pairing to reset.",
                        color = MarcusColors.current.mutedText,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        }
            item { DeviceAccessSection(phoneState, onRequestPermissions, onStatus, context) }
            item { HarnessCard(context, onStatus) }
            item { AgentAbilitiesCard() }
            item { ScreenRecallCard(context, onStatus) }
            item { AutoReplyCard(context, onRequestPermissions, onStatus) }
            item { ExpenseCard(context, onStatus) }
            item { GmailCard(context, onStatus) }
            item {
                MarcusCard {
                    Text("Preferences", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                    PreferenceRow("Voice feedback", "Speak replies aloud", voiceFeedback) {
                        voiceFeedback = it
                        onVoiceFeedbackChange(it)
                    }
                    PreferenceRow("Local-first safe commands", "Run safe commands on-device first", localFirst) {
                        localFirst = it
                        onLocalFirstChange(it)
                    }
                    var backgroundOn by remember { mutableStateOf(com.jarvis.agent.service.BackgroundAutopilot.enabled(context)) }
                    PreferenceRow("Background Autopilot", "Khud notifications, follow-ups, plan aur watchlist sambhale", backgroundOn) {
                        backgroundOn = it
                        com.jarvis.agent.service.BackgroundAutopilot.setEnabled(context, it)
                    }
                    var dryRun by remember { mutableStateOf(com.jarvis.agent.service.AutopilotLog.isDryRun(context)) }
                    PreferenceRow("Dry-run mode", "Sirf dekhe aur log likhe, koi action na kare", dryRun) {
                        dryRun = it
                        com.jarvis.agent.service.AutopilotLog.setDryRun(context, it)
                    }
                    Text("Alag-alag background modules:", color = MarcusColors.current.secondaryText, fontSize = 12.sp)
                    com.jarvis.agent.service.AutopilotLog.modules().forEach { module ->
                        var on by remember(module) { mutableStateOf(com.jarvis.agent.service.AutopilotLog.moduleEnabled(context, module)) }
                        PreferenceRow(module.replaceFirstChar { it.uppercase() }, "Background module: $module", on) {
                            on = it
                            com.jarvis.agent.service.AutopilotLog.setModuleEnabled(context, module, it)
                        }
                    }
                    TextButton(onClick = {
                        com.jarvis.agent.ExecutionStore.note(
                            com.jarvis.agent.service.AutopilotLog.summary(context),
                            "Marcus · background"
                        )
                    }) {
                        Text("Aaj background me kya hua", color = MarcusColors.current.accent, fontSize = 12.sp)
                    }
                    var voiceStyle by remember { mutableStateOf(config.voiceStyle) }
                    var voiceKind by remember { mutableStateOf(config.voiceEngineKind) }
                    var installedVoices by remember { mutableStateOf(emptyList<String>()) }
                    var neuralStatus by remember { mutableStateOf(MarcusNeuralVoiceEngine.status(context)) }
                    var neuralBusy by remember { mutableStateOf(false) }
                    var chosenVoice by remember { mutableStateOf(MarcusVoiceEngine.selectedVoiceName(context)) }
                    val voiceScope = rememberCoroutineScope()
                    LaunchedEffect(Unit) {
                        installedVoices = MarcusVoiceEngine.availableVoices(context)
                        neuralStatus = MarcusNeuralVoiceEngine.status(context)
                        chosenVoice = MarcusVoiceEngine.selectedVoiceName(context)
                    }
                    Text(
                        "Marcus ki awaaz (ladka)",
                        color = MarcusColors.current.text,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = voiceKind == MarcusVoiceEngineKind.NEURAL,
                            onClick = {
                                voiceKind = MarcusVoiceEngineKind.NEURAL
                                config.voiceEngineKind = MarcusVoiceEngineKind.NEURAL
                                chosenVoice = MarcusVoiceEngine.selectedVoiceName(context)
                                MarcusVoiceEngine.speak(context, "Haan sir, neural ladka voice set ho gaya. Bss abhi krta hu sir.", operatorProfile.language)
                            },
                            label = { Text("Neural male · HI + EN", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = voiceKind == MarcusVoiceEngineKind.PHONE,
                            onClick = {
                                voiceKind = MarcusVoiceEngineKind.PHONE
                                config.voiceEngineKind = MarcusVoiceEngineKind.PHONE
                                MarcusVoiceEngine.applyStyle(context)
                                chosenVoice = MarcusVoiceEngine.selectedVoiceName(context)
                                MarcusVoiceEngine.speak(context, "Done boss, phone ki awaaz chal rahi hai.", operatorProfile.language)
                            },
                            label = { Text("Phone TTS", fontSize = 12.sp) }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = voiceStyle == MarcusVoiceStyle.DOMINANT,
                            onClick = {
                                voiceStyle = MarcusVoiceStyle.DOMINANT
                                config.voiceStyle = MarcusVoiceStyle.DOMINANT
                                if (voiceKind == MarcusVoiceEngineKind.PHONE) {
                                    chosenVoice = MarcusVoiceEngine.applyMaleVoice(context) ?: chosenVoice
                                }
                                MarcusVoiceEngine.speak(context, "Haan sir, ladka voice set ho gaya. Bss abhi krta hu sir.", operatorProfile.language)
                            },
                            label = { Text("Ladka · Confident", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = voiceStyle == MarcusVoiceStyle.SOFT,
                            onClick = {
                                voiceStyle = MarcusVoiceStyle.SOFT
                                config.voiceStyle = MarcusVoiceStyle.SOFT
                                MarcusVoiceEngine.applyStyle(context)
                            },
                            label = { Text("Soft", fontSize = 12.sp) }
                        )
                    }
                    Text(
                        "Chuni hui awaaz: ${if (voiceKind == MarcusVoiceEngineKind.NEURAL) neuralStatus else chosenVoice}",
                        color = MarcusColors.current.secondaryText,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    if (voiceKind == MarcusVoiceEngineKind.NEURAL) {
                        Text(
                            "On-device neural male voices: Pratham (Hindi) + Ryan (English). Ek baar ~42 MB download, phir poora offline — koi API key nahi. Download ke dauran phone TTS chalega.",
                            color = MarcusColors.current.secondaryText,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                        TextButton(onClick = {
                            if (!neuralBusy) {
                                neuralBusy = true
                                voiceScope.launch {
                                    val ready = withContext(Dispatchers.IO) {
                                        MarcusNeuralVoiceEngine.ensureReady(context)
                                    }
                                    neuralBusy = false
                                    neuralStatus = MarcusNeuralVoiceEngine.status(context)
                                    if (ready) {
                                        MarcusVoiceEngine.speak(context, "Haan sir, neural ladka voice download ho gayi. Bss abhi krta hu sir.", operatorProfile.language)
                                    } else {
                                        MarcusVoiceEngine.speak(context, "Neural voice abhi download nahi ho payi, phone TTS chal rahi hai.", operatorProfile.language)
                                    }
                                }
                            }
                        }) {
                            Text(
                                if (neuralBusy) "Neural voice download ho raha hai…" else "Neural voice download + test karo",
                                color = MarcusColors.current.accent,
                                fontSize = 12.sp
                            )
                        }
                    } else {
                        if (installedVoices.isNotEmpty()) {
                            Text("Phone ki voice list (ladki voice bhi dikhti hai):", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
                            installedVoices.take(12).forEach { voiceName ->
                                FilterChip(
                                    selected = chosenVoice == voiceName,
                                    onClick = {
                                        chosenVoice = voiceName
                                        config.voiceName = voiceName
                                        MarcusVoiceEngine.applyStyle(context)
                                        MarcusVoiceEngine.speak(context, "Done boss, ye awaaz chal rahi hai.", operatorProfile.language)
                                    },
                                    label = { Text(voiceName.take(42), fontSize = 11.sp) }
                                )
                            }
                        }
                        TextButton(onClick = {
                            MarcusVoiceEngine.applyMaleVoice(context)
                            chosenVoice = MarcusVoiceEngine.selectedVoiceName(context)
                            MarcusVoiceEngine.speak(context, "Bss abhi krta hu sir. Done boss.", operatorProfile.language)
                        }) {
                            Text("Ladka phone voice lagao + test karo", color = MarcusColors.current.accent, fontSize = 12.sp)
                        }
                    }
                }
            }
            item {
                MarcusCard {
                    Text("Personal profile", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                    TextButton(onClick = { profileExpanded = !profileExpanded }) {
                        Text(if (profileExpanded) "Hide profile" else "Edit profile", color = MarcusColors.current.accent)
                    }
                    if (profileExpanded) ProfileFields(profileDraft, { profileDraft = it }, busy) { onProfileChange(profileDraft) }
                    TextButton(onClick = { assistantExpanded = !assistantExpanded }) {
                        Text(if (assistantExpanded) "Hide assistant setup" else "Default assistant setup", color = MarcusColors.current.accent)
                    }
                    if (assistantExpanded) AssistantSetup()
                }
            }
        }
    }
}

/** Springy gradient switch shared by every toggle in Settings. */
@Composable
private fun MarcusSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    LivingSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
}

@Composable
private fun PreferenceRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(title, color = MarcusColors.current.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = MarcusColors.current.secondaryText, fontSize = 12.sp, lineHeight = 17.sp)
        }
        MarcusSwitch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ProfileFields(
    profile: OperatorProfile,
    onChange: (OperatorProfile) -> Unit,
    busy: Boolean,
    onSave: () -> Unit
) {
    OutlinedTextField(
        value = profile.name,
        onValueChange = { onChange(profile.copy(name = it.take(40))) },
        enabled = !busy,
        label = { Text("Your name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = MarcusFieldColors()
    )
    OutlinedTextField(
        value = profile.callSign,
        onValueChange = { onChange(profile.copy(callSign = it.take(24))) },
        enabled = !busy,
        label = { Text("Short label / call sign (optional)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = MarcusFieldColors()
    )
    OutlinedTextField(
        value = profile.title,
        onValueChange = { onChange(profile.copy(title = it.take(60))) },
        enabled = !busy,
        label = { Text("Display title (optional)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = MarcusFieldColors()
    )
    Text("Voice locale", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("en-IN", "en-GB", "en-US", "hi-IN").forEach { locale ->
            MarcusButton(locale, { onChange(profile.copy(language = locale)) }, primary = profile.language == locale)
        }
    }
    MarcusButton("Save profile", onSave, enabled = !busy && profile.name.isNotBlank(), primary = true)
}

@Composable
private fun DeviceAccessSection(
    state: StarkPhoneState,
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String, Boolean) -> Unit,
    context: Context
) {
    var showMore by rememberSaveable { mutableStateOf(false) }
    MarcusCard {
        Text("Device access", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text("Tap a row to open system settings.", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
        DeviceAccessRow("Microphone", state.microphone) { onRequestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        DeviceAccessRow("Usage access (screen-time coach)", com.jarvis.agent.agentic.UsageCoach.hasAccess(context)) {
            runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                .onFailure { onStatus("Usage access settings are unavailable: ${it.message}", true) }
        }
        DeviceAccessRow("Location (where am I, nearby, share link)", com.jarvis.agent.agentic.LocationSkill.hasPermission(context)) {
            onRequestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
        DeviceAccessRow("Display over other apps (Dynamic Island)", state.overlay) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                )
            }.onFailure { onStatus("Overlay settings are unavailable: ${it.message}", true) }
        }
        DeviceAccessRow("Accessibility service", MarcusAccessibilityService.isReady()) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        DeviceAccessRow("Notification access", MarcusNotificationService.isReady()) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        DeviceAccessRow("Camera & flashlight", state.camera) { onRequestPermissions(arrayOf(Manifest.permission.CAMERA)) }
        DeviceAccessRow("SMS & phone call", state.sms && state.phone) {
            onRequestPermissions(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE))
        }
        TextButton(onClick = { showMore = !showMore }) {
            Text(
                if (showMore) "Hide more permissions" else "More permissions",
                color = MarcusColors.current.accent
            )
        }
        if (showMore) {
            DeviceAccessRow(
                "Contacts (for voice calling)",
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            ) {
                onRequestPermissions(arrayOf(Manifest.permission.READ_CONTACTS))
            }
            DeviceAccessRow("Posted notifications", state.notifications) {
                if (Build.VERSION.SDK_INT >= 33) onRequestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
            DeviceAccessRow("Unrestricted battery", state.batteryUnrestricted) {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
                }.onFailure { onStatus("Battery settings are unavailable on this device: ${it.message}", true) }
            }
            DeviceAccessRow("Do Not Disturb access", state.dndAccess) {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }
            DeviceAccessRow("Modify system settings", state.brightnessAccess) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
            }
        }
    }
}


/**
 * Dynamic Island diagnostics + calibration (Project Marcus 2.0, Parts 1 & 9).
 * Values are read live from the device (metrics, Display cutout, insets via the
 * position manager); nothing here is a hardcoded guess. The offset slider is
 * clamped to the permitted range enforced by DynamicIslandPositionManager.
 */
@Composable
internal fun IslandPage(
    config: MarcusConfig,
    phoneState: StarkPhoneState,
    overlayRunning: Boolean,
    onToggleOverlay: () -> Unit,
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String, Boolean) -> Unit,
    onStopVoice: () -> Unit
) {
    val context = LocalContext.current
    var refreshKey by remember { mutableIntStateOf(0) }
    val collected = remember(config, refreshKey) {
        DynamicIslandPositionManager.collectGeometry(context, config)
    }
    val permissions = remember(phoneState, refreshKey) {
        PermissionManager.state(context)
    }
    var offsetDp by remember { mutableFloatStateOf(config.dynamicIslandOffsetDp.toFloat()) }
    var wakeOn by remember { mutableStateOf(config.islandWakeListening) }
    var muted by remember { mutableStateOf(config.globalMicMuted) }
    var notifIntelOn by remember { mutableStateOf(config.notificationIntelligence) }

    val geo = collected.geometry
    val strategyLabel = when (geo.strategy) {
        DynamicIslandPositionManager.IslandStrategy.TOP_CUTOUT_OVERLAY ->
            "Centred on camera cutout"
        DynamicIslandPositionManager.IslandStrategy.TOP_OVERLAY_BELOW_STATUS_BAR ->
            "Centred on status-bar row"
        DynamicIslandPositionManager.IslandStrategy.LIVE_UPDATE_ELIGIBLE ->
            "System Live Updates eligible"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            AgentPageTitle(
                "Dynamic Island",
                "Top capsule status, position and voice."
            )
        }
        item {
            MarcusCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Dynamic Island", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                        Text(
                            when {
                                overlayRunning -> "Active · tap the top point to talk · swipe down to expand"
                                phoneState.overlay -> "Permission granted · island is off"
                                else -> "Needs Display over other apps permission (Connections → Device access)"
                            },
                            color = MarcusColors.current.secondaryText,
                            fontSize = 11.sp
                        )
                    }
                    MarcusSwitch(checked = overlayRunning, onCheckedChange = { onToggleOverlay() })
                }
                Text(
                    "Point = resting. Tap it (or say “Hey Marcus”) to form the capsule and talk. Right icon: mic = mute, square = stop speaking. Swipe down on the island to open the agent panel. 5s of silence folds back to the point.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
                Text(
                    "$strategyLabel · Offset ${offsetDp.roundToInt()}dp",
                    color = MarcusColors.current.mutedText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
        }
        item {
            MarcusCard {
                Text("Calibration offset", color = MarcusColors.current.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Range ${DynamicIslandPositionManager.MIN_CALIBRATION_DP}dp to +${DynamicIslandPositionManager.MAX_CALIBRATION_DP}dp. Current: ${offsetDp.roundToInt()}dp. Negative = up, positive = down.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Slider(
                    value = offsetDp,
                    onValueChange = { offsetDp = it },
                    valueRange = DynamicIslandPositionManager.MIN_CALIBRATION_DP.toFloat()..
                        DynamicIslandPositionManager.MAX_CALIBRATION_DP.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = MarcusBrand.magenta,
                        activeTrackColor = MarcusBrand.violet,
                        inactiveTrackColor = MarcusColors.current.surfaceVariant
                    )
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MarcusSecondaryButton(
                        text = "Reset",
                        onClick = {
                            offsetDp = 0f
                            config.dynamicIslandOffsetDp = 0
                            FloatingChatHeadService.recalibrate(context)
                            refreshKey++
                            onStatus("Island offset reset to 0dp.", false)
                        },
                        modifier = Modifier.weight(1f)
                    )
                    MarcusButton(
                        text = "Apply offset",
                        onClick = {
                            val value = offsetDp.roundToInt()
                            config.dynamicIslandOffsetDp = value
                            FloatingChatHeadService.recalibrate(context)
                            refreshKey++
                            onStatus("Offset saved (${value}dp).", false)
                        },
                        modifier = Modifier.weight(1f),
                        primary = true
                    )
                }
            }
        }
        item {
            MarcusCard {
                Text("Voice session", color = MarcusColors.current.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                PreferenceRow(
                    "Wake listening",
                    "Say “Hey Marcus” to open the capsule and talk.",
                    wakeOn
                ) { checked ->
                    if (checked && !Settings.canDrawOverlays(context)) {
                        onStatus("Grant Display over other apps first, then turn on wake listening.", true)
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                )
                            )
                        }
                    } else if (checked && !permissions.microphone) {
                        onRequestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO))
                        onStatus("Allow microphone access, then turn on wake listening.", true)
                    } else if (checked && muted) {
                        onStatus("Voice is muted. Turn off Global mute first.", true)
                    } else {
                        wakeOn = checked
                        config.islandWakeListening = checked
                        FloatingChatHeadService.setWakeListening(context, checked)
                        onStatus(
                            if (checked) "Wake listening on. Say Hey Marcus."
                            else "Wake listening off.",
                            false
                        )
                    }
                }
                PreferenceRow(
                    "Global mute (emergency)",
                    "Stops wake listening and voice capture immediately.",
                    muted
                ) { checked ->
                    muted = checked
                    config.globalMicMuted = checked
                    if (checked) {
                        FloatingChatHeadService.emergencyStop(context)
                        FloatingChatHeadService.showMuted(context)
                        onStopVoice()
                        // Wake preference is preserved; muting pauses it.
                        onStatus("Voice muted. Session stopped.", false)
                    } else {
                        if (overlayRunning && wakeOn && config.islandWakeListening) {
                            FloatingChatHeadService.setWakeListening(context, true)
                        }
                        onStatus("Voice on.", false)
                    }
                }
                MarcusSecondaryButton(
                    text = "Emergency stop voice session",
                    onClick = {
                        FloatingChatHeadService.emergencyStop(context)
                        onStopVoice()
                        onStatus("Voice session stopped.", false)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        item {
            MarcusCard {
                Text("Notifications", color = MarcusColors.current.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                PreferenceRow(
                    "Notification intelligence",
                    "Handles “What was that?”, read-aloud and quick replies. OTP and bank items stay hidden.",
                    notifIntelOn
                ) { checked ->
                    notifIntelOn = checked
                    config.notificationIntelligence = checked
                }
                Text(
                    "Try: “What was that?” or “Reply: …”. Sends only if the notification supports a reply.",
                    color = MarcusColors.current.mutedText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        }
    }
}



/** What the new agent abilities do and how to call them. */
@Composable
private fun AgentAbilitiesCard() {
    MarcusCard {
        Text("Agent abilities", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text(
            "Marcus can now work on your screen and on websites step by step. Anything that sends, pays, submits or deletes waits for your Allow on a notification. Passwords, OTPs and PINs are never typed.",
            color = MarcusColors.current.secondaryText, fontSize = 12.sp, lineHeight = 17.sp
        )
        listOf(
            "Screen agent" to "\"Agent: WhatsApp me Mom ko good morning bhejo\"",
            "Web agent" to "\"Web pe amazon.in pe 5000 ke under earbuds dhundo\"",
            "Location" to "\"Main kahan hoon\" · \"Location link share karo\" · \"Petrol pump paas me\"",
            "Gmail" to "\"Unread mails padho\" · \"rahul@gmail.com ko mail bhejo ki meeting 5 baje\"",
            "Screen explain" to "\"Ye screen samjhao\" · \"Is chat ka reply suggest karo\" · \"Ye page padh ke sunao\"",
            "Screen Recall" to "\"Recall: kal kaunsa hotel dekha tha\" · \"Maine Amazon pe kaunsa phone dekha tha\"",
            "Screen-time coach" to "\"Aaj kitna phone chalaya\" · \"Is hafte sabse zyada kaunsa app\"",
            "Auto-reply" to "\"Driving mode on\" · \"Busy mode 1 ghante\" · \"Driving mode off\"",
            "Scheduled messages" to "\"Raat 12 baje Rahul ko WhatsApp karo happy birthday\" · \"10 minute baad Mummy ko SMS bhejo ki aa raha hoon\"",
            "Kharcha" to "\"Aaj kitna kharcha hua\" · \"Is mahine paise kahan gaye\"",
            "Phone health" to "\"Phone ki health batao\" · \"Phone garam kyun hai\""
        ).forEach { (title, example) ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, color = MarcusColors.current.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(example, color = MarcusColors.current.mutedText, fontSize = 12.sp, lineHeight = 16.sp)
            }
        }
    }
}

/** Gmail via Google App Password, stored encrypted on this phone only. */
@Composable
private fun GmailCard(context: Context, onStatus: (String, Boolean) -> Unit) {
    var connected by remember { mutableStateOf(com.jarvis.agent.agentic.GmailSkill.isConfigured(context)) }
    var address by rememberSaveable { mutableStateOf(com.jarvis.agent.agentic.GmailSkill.address(context)) }
    var appPassword by remember { mutableStateOf("") }
    MarcusCard {
        Text("Gmail", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        if (connected) {
            Text("Connected as $address. Marcus reads mail here and only sends after you tap Allow.",
                color = MarcusColors.current.secondaryText, fontSize = 12.sp, lineHeight = 17.sp)
            MarcusButton("Disconnect Gmail", {
                com.jarvis.agent.agentic.GmailSkill.clear(context)
                connected = false
                appPassword = ""
                onStatus("Gmail disconnected and the app password was removed from this phone.", false)
            })
        } else {
            Text(
                "Use a Google App Password (Google Account → Security → 2-Step Verification → App passwords). It stays encrypted on this phone and is only sent to Gmail.",
                color = MarcusColors.current.secondaryText, fontSize = 12.sp, lineHeight = 17.sp
            )
            OutlinedTextField(
                value = address,
                onValueChange = { address = it.take(120) },
                label = { Text("Gmail address") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = MarcusFieldColors()
            )
            OutlinedTextField(
                value = appPassword,
                onValueChange = { appPassword = it.take(40) },
                label = { Text("16-letter app password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                colors = MarcusFieldColors()
            )
            MarcusButton("Connect Gmail", {
                com.jarvis.agent.agentic.GmailSkill.save(context, address, appPassword)
                appPassword = ""
                connected = true
                onStatus("Gmail saved. Try \"unread mails padho\".", false)
            }, enabled = address.contains("@") && appPassword.replace(" ", "").length >= 16, primary = true)
        }
    }
}


/** Opt-in private memory of on-screen text, kept 7 days on this phone. */
@Composable
private fun ScreenRecallCard(context: Context, onStatus: (String, Boolean) -> Unit) {
    var on by remember { mutableStateOf(com.jarvis.agent.agentic.ScreenRecall.enabled(context)) }
    var count by remember { mutableStateOf(com.jarvis.agent.agentic.ScreenRecall.count(context)) }
    MarcusCard {
        PreferenceRow(
            "Screen Recall",
            "Marcus remembers text you saw on screen for 7 days, only on this phone. Banking, payment, password apps, password fields and OTPs are never saved.",
            on
        ) {
            on = it
            com.jarvis.agent.agentic.ScreenRecall.setEnabled(context, it)
            onStatus(if (it) "Screen Recall on. Needs Accessibility service." else "Screen Recall off. Nothing new will be saved.", false)
        }
        Text("$count moments saved", color = MarcusColors.current.mutedText, fontSize = 11.sp)
        MarcusButton("Delete everything Recall saved", {
            com.jarvis.agent.agentic.ScreenRecall.clear(context)
            count = 0
            onStatus("Screen Recall memory deleted from this phone.", false)
        }, enabled = count > 0)
    }
}


/** Driving / busy / sleep auto-reply. */
@Composable
private fun AutoReplyCard(
    context: Context,
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String, Boolean) -> Unit
) {
    var on by remember { mutableStateOf(com.jarvis.agent.agentic.AutoReplyMode.isActive(context)) }
    var custom by remember { mutableStateOf(com.jarvis.agent.agentic.AutoReplyMode.customText(context)) }
    var placeName by remember { mutableStateOf("") }
    var memoryText by remember { mutableStateOf(com.jarvis.agent.agentic.OnDeviceMemory.summary(context)) }
    fun refreshMemory() { memoryText = com.jarvis.agent.agentic.OnDeviceMemory.summary(context) }
    MarcusCard {
        PreferenceRow(
            "Auto-reply flow (WhatsApp / Messages)",
            "Har 1:1 personal message padh kar alag human Hinglish reply. Maa/papa ko live saved place name, dost ko on-device schedule check karke. Zudio jaise ads/sponsors, brands, groups, OTP/bank/payment ko kabhi reply nahi. Sab sirf isi phone me — personal chats cloud par nahi jaati.",
            on
        ) {
            on = it
            if (it) com.jarvis.agent.agentic.AutoReplyMode.start(context, "busy", null)
            else com.jarvis.agent.agentic.AutoReplyMode.stop(context)
            onStatus(if (it) "Auto-reply flow on (ads/sponsors skipped)." else "Auto-reply off.", false)
        }
        androidx.compose.material3.OutlinedTextField(
            value = custom,
            onValueChange = { custom = it.take(200); com.jarvis.agent.agentic.AutoReplyMode.setCustomText(context, custom) },
            label = { Text("Apna reply message (khaali = Marcus ka default)") },
            modifier = Modifier.fillMaxWidth(),
            maxLines = 3
        )
        var allowName by remember { mutableStateOf("") }
        var blockName by remember { mutableStateOf("") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.OutlinedTextField(
                value = allowName, onValueChange = { allowName = it.take(60) },
                label = { Text("Allow naam") }, modifier = Modifier.weight(1f), singleLine = true
            )
            MarcusSecondaryButton("Allow", {
                com.jarvis.agent.agentic.AutoReplyMode.allow(context, allowName)
                allowName = ""
                onStatus("Allow list update ho gaya.", false)
            }, enabled = allowName.isNotBlank(), modifier = Modifier.weight(0.7f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.OutlinedTextField(
                value = blockName, onValueChange = { blockName = it.take(60) },
                label = { Text("Block naam") }, modifier = Modifier.weight(1f), singleLine = true
            )
            MarcusSecondaryButton("Block", {
                com.jarvis.agent.agentic.AutoReplyMode.block(context, blockName)
                blockName = ""
                onStatus("Block list update ho gaya.", false)
            }, enabled = blockName.isNotBlank(), modifier = Modifier.weight(0.7f))
        }
        Text(
            com.jarvis.agent.agentic.AutoReplyMode.rulesText(context),
            color = MarcusColors.current.secondaryText, fontSize = 11.sp, lineHeight = 16.sp
        )
        androidx.compose.material3.HorizontalDivider()
        Text("On-device personal memory", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text(
            "Marcus aapka naam, rishte, saved places aur facts sirf isi phone me seekhta hai. " +
                "Bolo \"mera naam Saif hai\", \"meri maa ko Ji Maa bolna\", \"Ravi mera dost hai\", \"yaad rakh blood group = O+\".",
            color = MarcusColors.current.secondaryText, fontSize = 11.sp, lineHeight = 16.sp
        )
        Text(memoryText, color = MarcusColors.current.secondaryText, fontSize = 11.sp, lineHeight = 16.sp)
        if (!com.jarvis.agent.agentic.LocationSkill.hasPermission(context)) {
            MarcusSecondaryButton("Location permission do (live place ke liye)", {
                onRequestPermissions(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.OutlinedTextField(
                value = placeName, onValueChange = { placeName = it.take(40) },
                label = { Text("Abhi ka place naam (Home / Office)") },
                modifier = Modifier.weight(1f), singleLine = true
            )
            MarcusSecondaryButton("Yahan save", {
                if (placeName.isBlank()) {
                    onStatus("Pehle place ka naam likho (jaise Home).", false)
                } else {
                    val loc = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                        com.jarvis.agent.agentic.LocationSkill.current(context)
                    }
                    onStatus(
                        if (loc == null) "Sir, abhi location fix nahi mila. GPS/location permission check karo."
                        else com.jarvis.agent.agentic.OnDeviceMemory.savePlace(
                            context, placeName, loc.latitude, loc.longitude
                        ),
                        false
                    )
                    placeName = ""
                    refreshMemory()
                }
            }, enabled = placeName.isNotBlank(), modifier = Modifier.weight(0.7f))
        }
        Text(
            com.jarvis.agent.agentic.OnDeviceMemory.placesText(context),
            color = MarcusColors.current.secondaryText, fontSize = 11.sp, lineHeight = 16.sp
        )
        var sharePolicy by remember {
            mutableStateOf(com.jarvis.agent.agentic.OnDeviceMemory.locationPolicy(context))
        }
        MarcusSecondaryButton("Live location share: $sharePolicy (tap to change)", {
            sharePolicy = when (sharePolicy) {
                "FAMILY" -> "ALL"
                "ALL" -> "OFF"
                else -> "FAMILY"
            }
            com.jarvis.agent.agentic.OnDeviceMemory.observeFounderCommand(context, "location share ${sharePolicy.lowercase()}")
            refreshMemory()
            onStatus("Sir, live location sharing: $sharePolicy (sirf isi phone me set hai).", false)
        })
        var geocodeOn by remember {
            mutableStateOf(com.jarvis.agent.agentic.OnDeviceMemory.systemGeocodeEnabled(context))
        }
        PreferenceRow(
            "System reverse-geocode (default band)",
            "Band hone par sirf aapke phone me saved place names use hote hain — koi network lookup nahi. On karne par Android ka system geocoder coordinates dekh sakta hai.",
            geocodeOn
        ) { v ->
            geocodeOn = v
            com.jarvis.agent.agentic.OnDeviceMemory.observeFounderCommand(
                context, "system geocode ${if (v) "on" else "off"}"
            )
            refreshMemory()
            onStatus("Sir, system reverse-geocode ${if (v) "on" else "band"}.", false)
        }
    }
}

/** Opt-in spending tracker from payment notifications. */
@Composable
private fun ExpenseCard(context: Context, onStatus: (String, Boolean) -> Unit) {
    var on by remember { mutableStateOf(com.jarvis.agent.agentic.ExpenseTracker.enabled(context)) }
    var count by remember { mutableStateOf(com.jarvis.agent.agentic.ExpenseTracker.count(context)) }
    MarcusCard {
        PreferenceRow(
            "Kharcha tracker",
            "Bank/UPI payment notifications se sirf amount, dukaan ka naam aur time is phone par save hota hai — poora message, account number, balance ya OTP kabhi nahi. Poocho: \"is mahine kitna kharcha hua?\"",
            on
        ) {
            on = it
            com.jarvis.agent.agentic.ExpenseTracker.setEnabled(context, it)
            onStatus(if (it) "Kharcha tracker on. Needs Notification access." else "Kharcha tracker off.", false)
        }
        Text("$count payments saved", color = MarcusColors.current.mutedText, fontSize = 11.sp)
        MarcusButton("Delete kharcha history", {
            com.jarvis.agent.agentic.ExpenseTracker.clear(context)
            count = 0
            onStatus("Kharcha history deleted.", false)
        }, enabled = count > 0)
    }
}


/** Marcus Harness: the full tool-calling agent on the Brain. */
@Composable
private fun HarnessCard(context: Context, onStatus: (String, Boolean) -> Unit) {
    var on by remember { mutableStateOf(com.jarvis.agent.agentic.HarnessAgent.enabled(context)) }
    var status by remember { mutableStateOf("Checking Brain…") }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        status = runCatching {
            val r = com.jarvis.agent.data.MarcusApiClient(com.jarvis.agent.data.MarcusConfig(context)).harnessStatus()
            val list = r.optJSONArray("providers")
            ready = r.optBoolean("configured")
            if (list == null || list.length() == 0) "Brain par koi agent model set nahi hai — Vercel me ANTHROPIC_API_KEY + ANTHROPIC_MODEL (ya OpenAI) daalo."
            else "Models: " + (0 until list.length()).joinToString(" → ") { i -> list.getJSONObject(i).let { "${it.optString("provider")} (${it.optString("model")})" } }
        }.getOrElse { "Brain se status nahi mila (Brain update/pairing check karo)." }
    }
    MarcusCard {
        PreferenceRow(
            "Marcus Harness (full agent)",
            "Har baat Marcus ke agent loop se jaati hai: plan banata hai, web search, memory, 40 tools, phone pe khud tap/type karke verify karta hai, fail ho to doosra raasta. Bhejna/call/pay se pehle Allow maangta hai.",
            on
        ) {
            on = it
            com.jarvis.agent.agentic.HarnessAgent.setEnabled(context, it)
            if (!it) com.jarvis.agent.agentic.HarnessAgent.reset()
            onStatus(if (it) "Harness on." else "Harness off — classic chat.", false)
        }
        Text(status, color = if (ready) MarcusColors.current.text else MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp)
        Text("Try: \"Kal Patna me baarish hogi? Agar haan to mummy ko WhatsApp karo chhata le jaayein\" · \"YouTube pe aaj ka top tech video dhundo aur summary do\" · \"Mere unread mails padh ke important wale ka reply draft karo\"", color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp)
    }
}


/** Who Marcus belongs to — shaped from Saif's own introduction. */
@Composable
private fun OwnerIdentityCard() {
    val id = com.jarvis.agent.persona.OwnerIdentity
    MarcusCard {
        Text("I AM ${id.OWNER.uppercase()}.", color = MarcusColors.current.text, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        Text(id.TAGLINE, color = MarcusBrand.magenta, fontSize = 12.sp, lineHeight = 16.sp)
        Spacer(Modifier.height(8.dp))
        Text("Marcus sirf ${id.OWNER} ka personal OS hai — life time.", color = MarcusColors.current.text, fontSize = 13.sp, lineHeight = 18.sp)
        Spacer(Modifier.height(6.dp))
        id.VALUES.forEach { Text("• $it", color = MarcusColors.current.mutedText, fontSize = 12.sp, lineHeight = 17.sp) }
        Spacer(Modifier.height(8.dp))
        Text("Marcus ke vaade", color = MarcusColors.current.text, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        id.MARCUS_PROMISES.forEach { Text("✓ $it", color = MarcusColors.current.mutedText, fontSize = 12.sp, lineHeight = 17.sp) }
        Spacer(Modifier.height(8.dp))
        Text("“${id.CLOSING}”", color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
    }
}

/** Export / import Marcus Core — the encrypted, portable phone-side Marcus. */
@Composable
private fun MarcusCoreCard() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var pass by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "" }.getOrDefault("") }

    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val r = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val text = com.jarvis.agent.persona.MarcusCore.export(context, pass, com.jarvis.agent.persona.OwnerIdentity.OWNER, version)
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
                }
            }
            error = r.isFailure
            note = r.fold({ "Marcus Core save ho gaya. Passphrase yaad rakhna — iske bina file nahi khulegi." }, { "Export fail: ${it.message?.take(120)}" })
            pass = ""; busy = false
        }
    }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val r = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                    com.jarvis.agent.persona.MarcusCore.import(context, text, pass)
                }
            }
            error = r.isFailure
            note = r.fold({ "${it.owner} ka Marcus wapas aa gaya (${it.stores} stores, ${it.from} se). App ko ek baar band karke kholo." }, { "Import fail: ${it.message?.take(120)}" })
            pass = ""; busy = false
        }
    }

    MarcusCard {
        Text("Marcus Core — naye phone pe le jao", color = MarcusColors.current.text, fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        Text(
            "Marcus ne is phone pe jo seekha (log, jagah, desk, focus, auto-reply style, watchlist, settings) ek encrypted file me. " +
                "Passwords, Gmail App Password, pairing token, browser cookies aur screen recall kabhi file me nahi jaate. " +
                "Long-term memory Brain me hai — naya phone usi Brain se pair karo, sab mil jayega.",
            color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = pass, onValueChange = { pass = it },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("Passphrase (sirf tumhe pata ho, 8+ characters)") },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            colors = MarcusFieldColors()
        )
        Spacer(Modifier.height(8.dp))
        val ok = !busy && pass.length >= com.jarvis.agent.persona.MarcusCore.MIN_PASSPHRASE
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            MarcusButton("Export Core", {
                val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
                exportLauncher.launch("marcus-core-$day.mcore")
            }, modifier = Modifier.weight(1f), primary = true, enabled = ok)
            MarcusButton("Import Core", { importLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f), enabled = ok)
        }
        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), color = MarcusBrand.magenta)
        if (note.isNotBlank()) Text(note, color = if (error) MarcusColors.current.error else MarcusColors.current.text, fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

/** On-device personal memory: everything Marcus learned about the founder, editable locally. */
@Composable
private fun PersonalMemoryCard(context: Context) {
    val mem = com.jarvis.agent.agentic.OnDeviceMemory
    var rev by remember { mutableStateOf(0) }
    var nameDraft by remember(rev) { mutableStateOf(mem.founderName(context)) }
    var confirmWipe by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    fun refresh() { rev++; note = "" }
    MarcusCard {
        Text("Personal memory (sirf isi phone me)", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text(
            "Marcus jo khud seekhta hai — naam, rishte, facts, places aur frequent jagahain. " +
                "Koi message body store nahi hoti, kuch cloud par nahi jata.",
            color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp
        )
        Text(mem.summary(context), color = MarcusColors.current.text, fontSize = 11.sp, lineHeight = 16.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = nameDraft, onValueChange = { nameDraft = it.take(30) },
            label = { Text("Mera naam") }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            colors = MarcusFieldColors()
        )
        MarcusSecondaryButton("Naam save karo", {
            mem.setFounderName(context, nameDraft)
            note = "Sir, naam update ho gaya."
            refresh()
        }, enabled = nameDraft.isNotBlank(), modifier = Modifier.fillMaxWidth())

        androidx.compose.material3.HorizontalDivider()
        Text("Saved places (exact live location ke liye)", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        val places = mem.snapshot(context).places
        if (places.isEmpty()) {
            Text("Abhi koi saved place nahi. Bolo \"yahan Home save karo\" ya upar AutoReply card se save karo.",
                color = MarcusColors.current.mutedText, fontSize = 11.sp)
        } else places.forEach { p ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("• ${p.name} (${"%.4f".format(p.lat)}, ${"%.4f".format(p.lng)})",
                    color = MarcusColors.current.text, fontSize = 11.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { mem.deletePlace(context, p.name); note = "'${p.name}' hata diya."; refresh() }) {
                    Text("Hatao", color = MarcusColors.current.error, fontSize = 11.sp)
                }
            }
        }
        Text("Offline frequent-place clusters (khud seekhe, naam nahi diya to exact place nahi bolega):",
            color = MarcusColors.current.mutedText, fontSize = 11.sp)
        Text(mem.anchorsText(context), color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp)

        androidx.compose.material3.HorizontalDivider()
        Text("Yaad rakhie gaye facts", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        val facts = mem.snapshot(context).facts
        if (facts.isEmpty()) {
            Text("Koi fact nahi. Bolo \"yaad rakh blood group = O+\".",
                color = MarcusColors.current.mutedText, fontSize = 11.sp)
        } else facts.entries.sortedBy { it.key }.forEach { (k, v) ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("• $k: ${v.value}", color = MarcusColors.current.text, fontSize = 11.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { mem.deleteFact(context, k); note = "'$k' bhool gaya."; refresh() }) {
                    Text("Bhool jao", color = MarcusColors.current.error, fontSize = 11.sp)
                }
            }
        }

        androidx.compose.material3.HorizontalDivider()
        Text("Logon ke rishte / bolne ka tareeqa", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        val styles = mem.snapshot(context).styles
        if (styles.isEmpty()) {
            Text("Abhi koi contact style nahi seekha.", color = MarcusColors.current.mutedText, fontSize = 11.sp)
        } else styles.entries.sortedBy { it.value.name }.forEach { (k, v) ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("• ${v.name}: ${v.address.ifBlank { "-" }} (${v.messages} messages)",
                    color = MarcusColors.current.text, fontSize = 11.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { mem.deleteStyle(context, k); note = "'${v.name}' ka style hata diya."; refresh() }) {
                    Text("Hatao", color = MarcusColors.current.error, fontSize = 11.sp)
                }
            }
        }

        if (note.isNotBlank()) Text(note, color = MarcusColors.current.text, fontSize = 11.sp)
        Spacer(Modifier.height(6.dp))
        MarcusSecondaryButton(
            if (confirmWipe) "Pakka: sab personal memory mitao" else "Sab personal memory mitao",
            {
                if (confirmWipe) {
                    mem.clearAll(context)
                    confirmWipe = false
                    note = "Sir, on-device personal memory bilkul mita di."
                    refresh()
                } else confirmWipe = true
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Saif's personal OS dashboard: one commitment, parked ideas, promises, shipped proof. */
@Composable
private fun SaifOSCard(context: Context) {
    val st = com.jarvis.agent.agentic.ExecutionEngine.state(context)
    val cards = com.jarvis.agent.agentic.LearningEngine.cards(context)
    val decisions = com.jarvis.agent.agentic.DecisionJournal.rows(context)
    val projects = com.jarvis.agent.agentic.ProjectRooms.rooms(context)
    MarcusCard {
        Text("Saif OS · execution guard", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text(
            "Ek commitment, naye ideas park, apne vaade, aur sirf asli shipping gina jata hai. " +
                "Sab isi phone me encrypted, 0 Brain tokens.",
            color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp
        )
        Text("Abhi ka EK kaam: ${st.commitment?.text?.take(100) ?: "koi nahi — bolo \"abhi ye karo: <kaam>\""}",
            color = MarcusColors.current.text, fontSize = 12.sp, lineHeight = 16.sp)
        Text("Parked ideas: ${st.parked.size} · Shipped: ${st.shipped.size} · Vaade: ${st.promises.count { !it.kept }} baaki / ${st.promises.count { it.kept }} nibhaye",
            color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 16.sp)
        if (st.parked.isNotEmpty()) {
            Text("Parked (aage badhne se pehle current khatam):", color = MarcusColors.current.text, fontSize = 11.sp)
            st.parked.take(3).forEach { Text("• ${it.text.take(90)} (${it.discipline})", color = MarcusColors.current.mutedText, fontSize = 11.sp) }
        }
        if (st.promises.isNotEmpty()) {
            Text("Vaade:", color = MarcusColors.current.text, fontSize = 11.sp)
            st.promises.take(3).forEach {
                Text("• ${if (it.kept) "✓" else "○"} ${it.text.take(90)}", color = MarcusColors.current.mutedText, fontSize = 11.sp)
            }
        }
        androidx.compose.material3.HorizontalDivider()
        Text("Learning + decisions + projects", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text("Learning queue: ${cards.size} cards (${com.jarvis.agent.agentic.LearningLogic.due(cards, System.currentTimeMillis()).take(120)})",
            color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp)
        Text("Decision journal: ${decisions.size} records (aapka final call, Marcus execute nahi karta)",
            color = MarcusColors.current.mutedText, fontSize = 11.sp)
        projects.forEach {
            Text("• ${it.name}: ${it.lastShipped.ifBlank { "abhi ship nahi hua" }.take(80)} → ${it.nextStep.take(80)}",
                color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Text(
            "Commands: park: <idea> · abhi ye karo: <kaam> · promise: <vaada> · ship: <kaam> · " +
                "promises · work report · learn: <topic> · revise · reviewed <topic> 4 · connections · " +
                "decide: <sawal> | A / B · choose <id> <option> · decision review · projects · " +
                "project Diemenu ship <kaam> · craft <text>",
            color = MarcusColors.current.mutedText, fontSize = 10.sp, lineHeight = 14.sp
        )
    }
}

/** Browser multi-task dashboard: parallel background tasks, sessions, briefs, handoffs. */
@Composable
private fun BrowserMultiTaskCard(context: Context) {
    val tasks = com.jarvis.agent.browser.BrowserTaskRunner.tasks(context)
    val sessions = com.jarvis.agent.browser.BrowserSessionStore.sessions(context)
    val handoff = com.jarvis.agent.browser.BrowserSessionStore.pendingHandoff(context)
    MarcusCard {
        Text("Marcus browser · multi-task", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text(
            "3 background browser tasks parallel, har task ka alag hidden tab + DOM index. " +
                "Screen aapki free, cookies Jarvis Browser ke saath shared, 0 Brain tokens.",
            color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp
        )
        Text(
            "Active: ${com.jarvis.agent.browser.BrowserTaskLogic.isActiveCount(tasks)} / " +
                "${com.jarvis.agent.browser.BrowserTaskLogic.MAX_CONCURRENT} · Tabs: " +
                "${com.jarvis.agent.browser.BrowserDomController.tabCount()} · Saved sessions: ${sessions.size}",
            color = MarcusColors.current.text, fontSize = 12.sp, lineHeight = 16.sp
        )
        TextButton(onClick = {
            com.jarvis.agent.browser.MultiScreenBridge.dispatch(context, com.jarvis.agent.browser.MultiWindowLogic.Command.OpenGrid())
        }) { Text("6 tak live screen ek saath kholo →", fontSize = 11.sp) }
        if (handoff != null) {
            Text("Handoff pending: ${handoff.label.take(60)}", color = MarcusColors.current.text, fontSize = 11.sp)
            Text(handoff.note.take(160), color = MarcusColors.current.mutedText, fontSize = 10.sp, lineHeight = 14.sp)
        }
        tasks.take(4).forEach { t ->
            Text("• ${t.id} [${t.status}/${t.kind}/${t.tabId}] ${t.label.take(70)}",
                color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp)
        }
        androidx.compose.material3.HorizontalDivider()
        Text(
            "Commands: browser task <goal> @https://... · browser tasks · browser results <id> · " +
                "browser task pause <id> · browser task resume <id> · browser research <goal> @url1 @url2 · " +
                "browser visual · browser sessions · browser resume · browser handoff · browser brief",
            color = MarcusColors.current.mutedText, fontSize = 10.sp, lineHeight = 14.sp
        )
    }
}

/** Cloud-backed screen elements: small cached JSON from the Brain, light phone load. */
@Composable
private fun CloudDeckCard(context: Context) {
    val cached = com.jarvis.agent.agentic.CloudDeckStore.cache(context)
    val now = System.currentTimeMillis()
    val custom = com.jarvis.agent.agentic.CloudDeckStore.cards(context)
    MarcusCard {
        Text("Cloud screen elements", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text(
            "Cloud par rakhe elements — phone par sirf chhota encrypted JSON cache, naya APK ya heavy on-device load nahi. " +
                "Voice se jodo: 'deck add <title> /api/founder/board'.",
            color = MarcusColors.current.mutedText, fontSize = 11.sp, lineHeight = 15.sp
        )
        Text("Custom elements: ${custom.size} · Cached: ${cached.size}",
            color = MarcusColors.current.text, fontSize = 12.sp)
        cached.take(6).forEach { r ->
            val mark = if (com.jarvis.agent.agentic.CloudDeckLogic.isStale(r, now)) "purana cache" else "fresh"
            Text("• ${r.card.title.take(48)} → ${r.card.endpoint} [$mark, ${r.payload.length} chars]",
                color = MarcusColors.current.mutedText, fontSize = 10.sp, lineHeight = 14.sp)
        }
        Text(
            "Commands: github status · github pe feature banao: <goal> · github prs · github merge <n> · " +
                "deck · deck add <title> /api/... · deck refresh · deck remove <id>",
            color = MarcusColors.current.mutedText, fontSize = 10.sp, lineHeight = 14.sp
        )
    }
}
