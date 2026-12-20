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
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = MarcusColors.current.text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = MarcusColors.current.secondaryText, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

@Composable
private fun AgentStatus(text: String, error: Boolean = false) {
    if (text.isBlank()) return
    Text(
        text,
        color = if (error) MarcusColors.current.error else MarcusColors.current.secondaryText,
        fontSize = 12.sp,
        lineHeight = 18.sp
    )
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
                HudGlassCard {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(2000) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = enabled && !busy,
                        minLines = 3,
                        maxLines = 5,
                        placeholder = { Text("For example: I prefer Hinglish and work from Patna.") },
                        colors = MarcusFieldColors()
                    )
                    HudButton(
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
                HudGlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            memory.source.ifBlank { "user" },
                            color = MarcusColors.current.accent,
                            fontFamily = MarcusFonts.Mono,
                            fontSize = 10.sp
                        )
                        TextButton(
                            onClick = { pendingDelete = memory },
                            enabled = !busy
                        ) { Text("Delete", color = MarcusColors.current.error, fontSize = 12.sp) }
                    }
                    Text(memory.text, color = MarcusColors.current.text, fontSize = 14.sp, lineHeight = 21.sp)
                    if (memory.createdAt.isNotBlank()) {
                        Text(memory.createdAt.take(10), color = MarcusColors.current.mutedText, fontSize = 10.sp)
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
                HudGlassCard {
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
                        "Examples: ‘In 30 minutes notify me to stretch’ · ‘Every day at 08:00 turn on DND’ · ‘Kal subah 8 baje yaad dilana: dawa leni hai’",
                        color = MarcusColors.current.mutedText,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                    HudButton(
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
                HudGlassCard {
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
                            fontSize = 10.sp,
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
            HudGlassCard {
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
                    fontFamily = MarcusFonts.Mono,
                    fontSize = 10.sp
                )
                HudButton(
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
            HudGlassCard {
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
                    fontSize = 10.sp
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
            HudGlassCard {
                Text("Optional daily nudge", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                Text(
                    "Set an 08:00 notification reminder, then open Brief yourself for a fresh report. The reminder does not generate or deliver an AI brief in the background.",
                    color = MarcusColors.current.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
                HudButton(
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
            HudGlassCard {
                Text("Brain pairing", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                Text(
                    if (pairingPaused) "Pairing needs attention" else "Credentials configured · Pair now verifies registration",
                    color = if (pairingPaused) MarcusColors.current.warning else MarcusColors.current.secondaryText,
                    fontSize = 12.sp
                )
                Text("Device ID", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
                Text(config.deviceId, color = MarcusColors.current.accentSoft, fontFamily = MarcusFonts.Mono, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HudButton(
                        "Download JSON",
                        onDownloadPairingJson,
                        modifier = Modifier.weight(1f),
                        enabled = !busy && config.pairingToken.isNotBlank()
                    )
                    HudButton(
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
                    HudButton(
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
            HudGlassCard {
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
                            Text("Shortcut only · not connected", color = MarcusColors.current.mutedText, fontSize = 10.sp)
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
            HudGlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Marcus nudge", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
                        Text(
                            when {
                                overlayRunning -> "Companion orb active · tap for quick actions"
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
                    "Real reminders, command results and approvals appear as compact nudges. Tap the orb for quick actions or drag vertically for bounded visual-offset calibration. Voice feedback is optional and tap-to-talk is never always-listening. Other-app notification titles and messages are not copied into the overlay by default. Screen text is captured only after an explicit tap, with passwords excluded. Android may stop the foreground service, occlude it behind the status bar, or move it on some devices.",
                    color = MarcusColors.current.mutedText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
                HudButton(
                    "Dynamic Island diagnostics",
                    {
                        context.startActivity(
                            Intent(context, DynamicIslandDiagnosticActivity::class.java)
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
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
                HudGlassCard {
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
                HudGlassCard {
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
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
            Text(detail, color = MarcusColors.current.secondaryText, fontSize = 11.sp)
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
            HudButton(locale, { onChange(profile.copy(language = locale)) }, primary = profile.language == locale)
        }
    }
    HudButton("Save profile", onSave, enabled = !busy && profile.name.isNotBlank(), primary = true)
}

@Composable
private fun DeviceAccessSection(
    state: StarkPhoneState,
    onRequestPermissions: (Array<String>) -> Unit,
    onStatus: (String) -> Unit,
    context: Context
) {
    HudGlassCard {
        Text("Device access", color = MarcusColors.current.text, fontWeight = FontWeight.Medium)
        Text("Granted rows open the relevant system settings for review", color = MarcusColors.current.secondaryText, fontSize = 11.sp)
        HudPermRow("SMS & phone call", state.sms && state.phone) {
            onRequestPermissions(arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE))
        }
        HudPermRow("Camera & flashlight", state.camera) { onRequestPermissions(arrayOf(Manifest.permission.CAMERA)) }
        HudPermRow("Microphone", state.microphone) { onRequestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO)) }
        HudPermRow("Posted notifications", state.notifications) {
            if (Build.VERSION.SDK_INT >= 33) onRequestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        HudPermRow("Accessibility service", MarcusAccessibilityService.isReady()) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        HudPermRow("Notification access", MarcusNotificationService.isReady()) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        HudPermRow("Unrestricted battery", state.batteryUnrestricted) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
            }.onFailure { onStatus("Battery settings are unavailable on this device: ${it.message}") }
        }
        HudPermRow("Do Not Disturb access", state.dndAccess) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        HudPermRow("Modify system settings", state.brightnessAccess) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
        }
    }
}
