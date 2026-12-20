package com.jarvis.agent

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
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
import com.jarvis.agent.quick.AssistantSetup
import com.jarvis.agent.service.MarcusAccessibilityService
import com.jarvis.agent.service.MarcusNotificationService
import com.jarvis.agent.service.StarkPhoneState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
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

internal data class AgentActivityItem(
    val id: String,
    val title: String,
    val status: String,
    val detail: String,
    val source: String,
    val createdAt: String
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

private fun parseActivity(response: JSONObject): List<AgentActivityItem> {
    val json = response.optJSONArray("activity") ?: JSONArray()
    return (0 until json.length()).mapNotNull { index ->
        val item = json.optJSONObject(index) ?: return@mapNotNull null
        AgentActivityItem(
            id = item.optString("id", "activity-$index"),
            title = item.optString("title", "Marcus request"),
            status = item.optString("status", "not reported"),
            detail = item.optString("detail", ""),
            source = item.optString("source", "chat"),
            createdAt = item.optString("createdAt", "")
        )
    }
}

@Composable
internal fun AgentPageTitle(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            title,
            color = MarcusColors.current.text,
            fontSize = 22.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            subtitle,
            color = MarcusColors.current.secondaryText,
            fontSize = 13.sp,
            lineHeight = 19.sp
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
                    status = "No new fact was saved. Write a clear fact or preference and try again."
                    statusError = true
                } else {
                    draft = ""
                    try {
                        fetch()
                        status = "Memory saved."
                        statusError = false
                    } catch (e: Exception) {
                        status = "Memory saved, but the list could not refresh. Reopen Memory to verify."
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
            item { AgentPageTitle("Memory", "Tell Marcus about yourself. Explicit saves and agent-created memories appear here.") }
            item {
                MarcusCard {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(2000) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = enabled && !busy,
                        minLines = 3,
                        maxLines = 5,
                        placeholder = { Text("For example: I work from Patna and prefer short morning briefs.") },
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
                        "This form and explicit Remember requests are stored as written for this phone. Ordinary chat/session messages are not automatically saved.",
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
            if (statusError) {
                item {
                    TextButton(onClick = onOpenConnections) {
                        Text("Open Connections", color = MarcusColors.current.accent)
                    }
                }
            }
            if (busy) item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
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
                            append("\n\nThis permanently removes it from this device's Marcus memory.")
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
    operatorProfile: OperatorProfile,
    enabled: Boolean,
    onOpenConnections: () -> Unit
) {
    val client = remember(config) { MarcusApiClient(config) }
    val scope = rememberCoroutineScope()
    var automations by remember { mutableStateOf<List<AgentAutomationItem>>(emptyList()) }
    var prompt by rememberSaveable { mutableStateOf("") }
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
                    status = "No automation was created. ${response.optString("summary", "Use a time-based reminder or notification request.")}"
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
                        status = "Brain accepted the change, but the list could not refresh. Reopen Automation to verify."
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

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { AgentPageTitle("Automation", "Describe the work and time. Marcus will only create a validated schedule or rule it can actually store.") }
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
                        "Phone access is limited to this device's validated safe actions. Messaging, calls, arbitrary UI and sensitive steps keep the existing approval/operator controls.",
                        color = MarcusColors.current.secondaryText,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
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
            if (busy) item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            items(items = automations, key = { "${it.kind}:${it.id}" }) { automation ->
                MarcusCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(automation.name, color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                            Text(automation.detail, color = MarcusColors.current.secondaryText, fontSize = 11.sp)
                        }
                        Switch(
                            checked = automation.enabled,
                            onCheckedChange = { toggle(automation, it) },
                            enabled = !busy
                        )
                    }
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            if (automation.enabled) "Enabled · next run is not execution proof" else "Disabled",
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
            if (automations.isEmpty() && !busy) {
                item {
                    Text(
                        "No automations on this phone yet. Create one above.",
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
    var activity by remember { mutableStateOf<List<AgentActivityItem>>(emptyList()) }
    var activityError by remember { mutableStateOf(false) }
    var modelUsed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf("") }
    var statusError by remember { mutableStateOf(false) }

    suspend fun fetch() {
        val response = client.dailyBriefing()
        val text = response.optString("text", response.optString("summary", "")).trim()
        if (text.isEmpty()) throw IllegalStateException("Brain returned an empty brief.")
        brief = text
        activity = parseActivity(response)
        activityError = response.optBoolean("activityError", false)
        modelUsed = response.optBoolean("modelUsed", false)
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
                    status = "The daily reminder was not created. No schedule is assumed."
                    statusError = true
                } else {
                    status = "Daily 08:00 reminder saved. Open Brief for a fresh report; the reminder itself is not an AI brief."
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
        item { AgentPageTitle("Daily brief", "A short report from this phone's reported battery, unread notifications and today's tasks.") }
        item {
            MarcusCard {
                if (busy && brief.isBlank()) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(
                    brief.ifBlank { "No brief loaded yet. Tap Refresh to request one." },
                    color = MarcusColors.current.text,
                    fontSize = 15.sp,
                    lineHeight = 23.sp
                )
                Text(
                    if (modelUsed) "AI-polished from reported facts" else "Deterministic facts · no model used",
                    color = MarcusColors.current.accent,
                                        fontSize = 11.sp
                )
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
            AgentPageTitle(
                "Recent agent activity",
                "Real command records for this phone. Queued or awaiting approval is not shown as completed work."
            )
        }
        if (activityError) {
            item {
                Text(
                    "Activity history is temporarily unavailable. The phone report above is still shown; no activity is assumed.",
                    color = MarcusColors.current.warning,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            }
        }
        items(items = activity, key = { it.id }) { item ->
            MarcusCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.title,
                        modifier = Modifier.weight(1f),
                        color = MarcusColors.current.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        item.status.replace('_', ' '),
                        color = when (item.status) {
                            "completed" -> MarcusColors.current.accent
                            "failed", "cancelled" -> MarcusColors.current.error
                            else -> MarcusColors.current.warning
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (item.detail.isNotBlank()) {
                    Text(
                        item.detail,
                        color = MarcusColors.current.secondaryText,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
                Text(
                    "${item.source.replace('_', ' ')} · ${item.createdAt}",
                    color = MarcusColors.current.mutedText,
                    fontSize = 11.sp
                )
            }
        }
        if (activity.isEmpty() && !activityError && !busy) {
            item {
                Text(
                    "No command activity is recorded for this phone yet.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 13.sp
                )
            }
        }
        item {
            MarcusCard {
                Text("Optional daily nudge", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                Text(
                    "Set an 08:00 notification reminder, then open Brief yourself for a fresh report. The reminder does not generate or deliver an AI brief in the background.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                MarcusButton(
                    "Remind me daily at 08:00",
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

private data class AppShortcut(val name: String, val packageName: String)

private val marcusAppShortcuts = listOf(
    AppShortcut("WhatsApp", "com.whatsapp"),
    AppShortcut("Telegram", "org.telegram.messenger"),
    AppShortcut("Gmail", "com.google.android.gm"),
    AppShortcut("Google Calendar", "com.google.android.calendar"),
    AppShortcut("Notion", "notion.id"),
    AppShortcut("Slack", "com.Slack"),
    AppShortcut("Spotify", "com.spotify.music"),
    AppShortcut("YouTube", "com.google.android.youtube"),
    AppShortcut("Google Maps", "com.google.android.apps.maps")
)

@Composable
internal fun ConnectionsPage(
    config: MarcusConfig,
    phoneState: StarkPhoneState,
    pairingPaused: Boolean,
    overlayRunning: Boolean,
    operatorProfile: OperatorProfile,
    busy: Boolean,
    onSaveConnection: (String, String) -> Unit,
    onDownloadPairingJson: () -> Unit,
    onPairNow: () -> Unit,
    onProfileChange: (OperatorProfile) -> Unit,
    onVoiceFeedbackChange: (Boolean) -> Unit,
    onLocalFirstChange: (Boolean) -> Unit,
    onToggleOverlay: () -> Unit,
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String) -> Unit,
    onStopVoice: () -> Unit
) {
    val context = LocalContext.current
    var brainUrl by remember { mutableStateOf(config.brainUrl) }
    var pairingToken by remember { mutableStateOf(config.pairingToken) }
    var showToken by remember { mutableStateOf(false) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var accessExpanded by rememberSaveable { mutableStateOf(false) }
    var profileExpanded by rememberSaveable { mutableStateOf(false) }
    var assistantExpanded by rememberSaveable { mutableStateOf(false) }
    var selectedShortcut by remember { mutableStateOf<AppShortcut?>(null) }
    var voiceFeedback by remember { mutableStateOf(config.voiceFeedback) }
    var localFirst by remember { mutableStateOf(config.localFirst) }
    var profileDraft by remember(operatorProfile) { mutableStateOf(operatorProfile) }

    LaunchedEffect(config.brainUrl, config.pairingToken) {
        brainUrl = config.brainUrl
        pairingToken = config.pairingToken
    }

    fun openShortcut(shortcut: AppShortcut) {
        val intent = context.packageManager.getLaunchIntentForPackage(shortcut.packageName)
        if (intent != null) {
            runCatching { context.startActivity(intent) }
                .onSuccess { onStatus("${shortcut.name} opened. No Marcus authorization was granted.") }
                .onFailure { onStatus("${shortcut.name} could not open. No connection was made.") }
        } else {
            onStatus("${shortcut.name} is not available to this app. Open it manually; no connection was made.")
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
        item { AgentPageTitle("Connections", "Brain pairing, real phone permissions and clearly labelled app shortcuts.") }
        item {
            MarcusCard {
                Text("Brain pairing", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                Text(
                    if (pairingPaused) "Pairing needs attention" else "Credentials configured · Pair now verifies registration",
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
                Text(
                    "Download JSON, merge this phone's entry into Vercel JARVIS_DEVICE_TOKENS without replacing other phones, redeploy, then tap Pair now.",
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
                            onSaveConnection(brainUrl, pairingToken)
                            if (removing) brainUrl = MarcusConfig.DEFAULT_BRAIN_URL
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy
                    )
                    Text(
                        "Save connection checks registration. Clear both fields and tap Remove pairing to clear the token and restore the default URL.",
                        color = MarcusColors.current.mutedText,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        }
        item {
            MarcusCard {
                Text("App shortcuts", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                Text(
                    "Setup explains each app's availability and can open the installed app. It does not OAuth-connect an account or mark an app as connected. Real connectors appear here only after a server-side auth/API flow is configured.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                marcusAppShortcuts.forEach { shortcut ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(shortcut.name, color = MarcusColors.current.text, fontSize = 13.sp)
                            Text("Shortcut only · not connected", color = MarcusColors.current.mutedText, fontSize = 11.sp)
                        }
                        TextButton(onClick = { selectedShortcut = shortcut }) {
                            Text("Setup", color = MarcusColors.current.accent, fontSize = 12.sp)
                        }
                    }
                    HorizontalDivider(color = MarcusColors.current.outline)
                }
            }
        }
        item {
            MarcusCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Marcus nudge", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                        Text(
                            when {
                                overlayRunning -> "Camera-circle nudge active · tap to talk"
                                phoneState.overlay -> "Permission granted · nudge stopped"
                                else -> "Display-over-apps permission needed"
                            },
                            color = MarcusColors.current.secondaryText,
                            fontSize = 11.sp
                        )
                    }
                    Switch(checked = overlayRunning, onCheckedChange = { onToggleOverlay() }, enabled = !busy)
                }
                Text(
                    "Tap the circle to expand and talk; replies use your Voice feedback setting. Cutout alignment and touch vary by OEM/status bar. This is tap-to-talk, not always-listening, and Android may stop the foreground service.",
                    color = MarcusColors.current.mutedText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
            }
        }
        item {
            TextButton(onClick = { accessExpanded = !accessExpanded }) {
                Text(
                    if (accessExpanded) "Hide device access & preferences" else "Device access & preferences",
                    color = MarcusColors.current.accent
                )
            }
        }
        if (accessExpanded) {
            item { DeviceAccessSection(phoneState, onRequestPermissions, onStatus, context) }
            item {
                MarcusCard {
                    Text("Preferences", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                    PreferenceRow("Voice feedback", "Speak responses with Android text-to-speech", voiceFeedback) {
                        voiceFeedback = it
                        onVoiceFeedbackChange(it)
                    }
                    PreferenceRow("Local-first safe commands", "Keep recognized safe commands on this phone", localFirst) {
                        localFirst = it
                        onLocalFirstChange(it)
                    }
                    TextButton(onClick = onStopVoice) { Text("Stop current voice", color = MarcusColors.current.secondaryText) }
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
        selectedShortcut?.let { shortcut ->
            AlertDialog(
                onDismissRequest = { selectedShortcut = null },
                title = { Text("${shortcut.name} connection") },
                text = {
                    Text(
                        "Status: not connected. Marcus does not yet have a configured authentication/API connector for this app. " +
                            "You can open the app and sign in there, but returning to Marcus will not grant account access. " +
                            "Never enter your app password into Marcus. A Connected status will appear only after a real connector is configured and authorized.",
                        color = MarcusColors.current.secondaryText,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        selectedShortcut = null
                        openShortcut(shortcut)
                    }) { Text("Open app") }
                },
                dismissButton = {
                    TextButton(onClick = { selectedShortcut = null }) { Text("Close") }
                }
            )
        }
    }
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
        Switch(checked = checked, onCheckedChange = onChange)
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
        label = { Text("Name") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = MarcusFieldColors()
    )
    OutlinedTextField(
        value = profile.callSign,
        onValueChange = { onChange(profile.copy(callSign = it.take(24))) },
        enabled = !busy,
        label = { Text("Short label (optional)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        colors = MarcusFieldColors()
    )
    OutlinedTextField(
        value = profile.title,
        onValueChange = { onChange(profile.copy(title = it.take(60))) },
        enabled = !busy,
        label = { Text("Interface title") },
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
    onStatus: (String) -> Unit,
    context: Context
) {
    MarcusCard {
        Text("Device access", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text("Granted rows open the relevant system settings for review", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
        DeviceAccessRow("SMS & phone call", state.sms && state.phone) {
            onRequestPermissions(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE))
        }
        DeviceAccessRow("Camera & flashlight", state.camera) { onRequestPermissions(arrayOf(Manifest.permission.CAMERA)) }
        DeviceAccessRow("Microphone", state.microphone) { onRequestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        DeviceAccessRow("Posted notifications", state.notifications) {
            if (Build.VERSION.SDK_INT >= 33) onRequestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        DeviceAccessRow("Accessibility service", MarcusAccessibilityService.isReady()) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        DeviceAccessRow("Notification access", MarcusNotificationService.isReady()) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        DeviceAccessRow("Unrestricted battery", state.batteryUnrestricted) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
            }.onFailure { onStatus("Battery settings are unavailable on this device: ${it.message}") }
        }
        DeviceAccessRow("Do Not Disturb access", state.dndAccess) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        DeviceAccessRow("Modify system settings", state.brightnessAccess) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
        }
    }
}


@Composable
private fun IslandDiagnosticRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = MarcusColors.current.mutedText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(value, color = MarcusColors.current.text, fontSize = 13.sp, lineHeight = 18.sp)
    }
    HorizontalDivider(color = MarcusColors.current.outline)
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
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String) -> Unit,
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
    var proactiveOn by remember { mutableStateOf(config.proactiveVoice) }
    var quietOn by remember { mutableStateOf(config.proactiveQuietHours) }
    var muted by remember { mutableStateOf(config.globalMicMuted) }
    var notifIntelOn by remember { mutableStateOf(config.notificationIntelligence) }

    val geo = collected.geometry
    val strategyLabel = when (geo.strategy) {
        DynamicIslandPositionManager.IslandStrategy.TOP_CUTOUT_OVERLAY ->
            "Top overlay centred on the camera cutout (best effort)"
        DynamicIslandPositionManager.IslandStrategy.TOP_OVERLAY_BELOW_STATUS_BAR ->
            "Fallback: flush below the status bar"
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
                "Top-centre capsule around the camera area, positioned from real device geometry. Android system limits apply — see strategy below."
            )
        }
        item {
            MarcusCard {
                Text("Live diagnostics", color = MarcusColors.current.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                IslandDiagnosticRow("Device", "${collected.deviceModel} · Android API ${collected.sdkInt}")
                IslandDiagnosticRow(
                    "Screen",
                    "${collected.displayWidthPx} × ${collected.displayHeightPx}px · density ${collected.density}x"
                )
                IslandDiagnosticRow("Status-bar inset (top)", "${collected.statusTopInsetPx}px")
                IslandDiagnosticRow(
                    "Camera cutout",
                    collected.cutoutRect?.let { r ->
                        "${r.left},${r.top} → ${r.right},${r.bottom}px (centred: ${geo.isCutoutCentered})"
                    } ?: "None detected"
                )
                IslandDiagnosticRow("Pill top / compact width", "${geo.pillTopPx}px from top · ${geo.compactWidthPx}px wide")
                IslandDiagnosticRow("Rendering strategy", strategyLabel)
                MarcusSecondaryButton(
                    text = "Refresh diagnostics",
                    onClick = { refreshKey++ },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Rotate the phone, then Refresh: the pill position must stay anchored to the same top centre (no random downward drift).",
                    color = MarcusColors.current.mutedText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        }
        item {
            MarcusCard {
                Text("Calibration offset", color = MarcusColors.current.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Nudge the capsule within the permitted range (${DynamicIslandPositionManager.MIN_CALIBRATION_DP}dp to +${DynamicIslandPositionManager.MAX_CALIBRATION_DP}dp). Current: ${offsetDp.roundToInt()}dp. Negative tucks it closer to the camera; positive moves it down.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Slider(
                    value = offsetDp,
                    onValueChange = { offsetDp = it },
                    valueRange = DynamicIslandPositionManager.MIN_CALIBRATION_DP.toFloat()..
                        DynamicIslandPositionManager.MAX_CALIBRATION_DP.toFloat()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MarcusSecondaryButton(
                        text = "Reset",
                        onClick = {
                            offsetDp = 0f
                            config.dynamicIslandOffsetDp = 0
                            FloatingChatHeadService.recalibrate(context)
                            refreshKey++
                            onStatus("Island offset reset to 0dp.")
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
                            onStatus("Island offset saved (${value}dp). Start the Marcus nudge if it is not running.")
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
                    "Say “Hey Marcus” in a user-started session. Visible pill + mic indicator — not always-on background hotword detection.",
                    wakeOn
                ) { checked ->
                    if (checked && !Settings.canDrawOverlays(context)) {
                        onStatus("Grant Display over other apps first, then turn on wake listening.")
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
                        onStatus("Allow microphone access, then turn on wake listening.")
                    } else if (checked && muted) {
                        onStatus("Voice is muted. Turn off Global mute first, my lord.")
                    } else {
                        wakeOn = checked
                        config.islandWakeListening = checked
                        FloatingChatHeadService.setWakeListening(context, checked)
                        onStatus(
                            if (checked) "Wake listening on. Say Hey Marcus to the pill."
                            else "Wake listening off."
                        )
                    }
                }
                PreferenceRow(
                    "Proactive voice",
                    "After 10 seconds of silence in a session you started, Marcus speaks one contextual follow-up. Never repeated, never ambient.",
                    proactiveOn
                ) { checked ->
                    proactiveOn = checked
                    config.proactiveVoice = checked
                }
                PreferenceRow(
                    "Quiet hours (10pm–7am)",
                    "No proactive follow-ups at night.",
                    quietOn
                ) { checked ->
                    quietOn = checked
                    config.proactiveQuietHours = checked
                }
                PreferenceRow(
                    "Global mute (emergency)",
                    "Stops wake listening, voice capture and proactive speech immediately.",
                    muted
                ) { checked ->
                    muted = checked
                    config.globalMicMuted = checked
                    if (checked) {
                        FloatingChatHeadService.emergencyStop(context)
                        onStopVoice()
                        wakeOn = false
                        onStatus("Voice muted. Session stopped, my lord.")
                    } else {
                        onStatus("Voice on, my lord.")
                    }
                }
                MarcusSecondaryButton(
                    text = "Emergency stop voice session",
                    onClick = {
                        FloatingChatHeadService.emergencyStop(context)
                        onStopVoice()
                        onStatus("Voice session stopped, my lord.")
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
                    "Answers “What was that?”, reads notifications aloud and replies via supported quick-reply actions only. OTP/bank items are redacted, never stored or forwarded.",
                    notifIntelOn
                ) { checked ->
                    notifIntelOn = checked
                    config.notificationIntelligence = checked
                }
                Text(
                    "Try: “What was that?” · “Reply: I will reach in 20 minutes.” Replies are sent only when the target notification has a compatible reply action.",
                    color = MarcusColors.current.mutedText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        }
        item {
            MarcusCard {
                Text("Permissions", color = MarcusColors.current.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Granted rows open the relevant Android settings for review.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 12.sp
                )
                DeviceAccessRow("Display over other apps (island)", permissions.overlay) {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }.onFailure { onStatus("Overlay settings are unavailable: ${it.message}") }
                }
                DeviceAccessRow("Microphone", permissions.microphone) {
                    onRequestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO))
                }
                DeviceAccessRow("Contacts (for “call Mom”)", permissions.contacts) {
                    onRequestPermissions(arrayOf(Manifest.permission.READ_CONTACTS))
                }
                DeviceAccessRow("Phone call (direct calling)", permissions.callPhone) {
                    onRequestPermissions(arrayOf(Manifest.permission.CALL_PHONE))
                }
                DeviceAccessRow("Notification access", permissions.notificationAccess) {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
                DeviceAccessRow("Posted notifications", permissions.notificationsPosted) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        onRequestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                    } else {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        )
                    }
                }
            }
        }
        item {
            MarcusCard {
                Text("How positioning works", color = MarcusColors.current.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Android puts app overlays below critical system windows, so no overlay can truly sit above the status bar. " +
                        "Strategy A centres the capsule on the real camera cutout and draws into that region where the OEM allows it. " +
                        "Strategy B (Android 16 Live Updates) needs compile/target SDK 36 and is not claimed by this build. " +
                        "Strategy C sits flush below the status-bar inset. The diagnostics above show which strategy your device actually gets.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

