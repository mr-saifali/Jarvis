package com.jarvis.agent.data

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class BrainCommand(
    val id: String,
    val prompt: String,
    val actions: JSONArray,
    val summary: String = "",
    val resultMessage: String = "",
    val verification: String = ""
) {
    val ackMessage: String
        get() {
            val parts = mutableListOf<String>()
            if (summary.isNotBlank()) parts.add(summary.trim())
            if (verification.isNotBlank()) parts.add(verification.trim())
            if (resultMessage.isNotBlank() && resultMessage.trim() !in parts) parts.add(resultMessage.trim())
            return parts.joinToString(" · ").ifEmpty { "No result detail supplied" }
        }
}

/**
 * Brain ka verification object chhote text me — "Verified 2/2" ya
 * "Verify: 1/2 ok · failed: set_dnd (dnd)".
 */
internal fun verificationSummary(verification: JSONObject?): String {
    if (verification == null) return ""
    val checks = verification.optJSONArray("checks") ?: JSONArray()
    if (checks.length() == 0) return ""
    val verified = verification.optInt("verified", 0)
    val failed = verification.optInt("failed", 0)
    val unverifiable = verification.optInt("unverifiable", 0)
    val bad = mutableListOf<String>()
    for (i in 0 until checks.length()) {
        val c = checks.optJSONObject(i) ?: continue
        if (!c.optBoolean("ok", true)) {
            bad.add("${c.optString("type", "step")} (${c.optString("key", "state")})")
        }
    }
    val head = if (failed == 0) "Verified $verified/${checks.length()}"
    else "Verify: $verified/${checks.length()} ok"
    val tail = when {
        bad.isNotEmpty() -> " · failed: ${bad.joinToString(", ")}"
        unverifiable > 0 -> " · $unverifiable unverifiable"
        else -> ""
    }
    return head + tail
}

class PairingRequired(
    message: String = "Pairing was not accepted. In Marcus Settings, copy JSON, update Vercel JARVIS_DEVICE_TOKENS, redeploy, then tap Pair now.",
    val code: String = ""
) : Exception(message)

/** Turns a Brain device-auth failure code into an actionable, secret-free hint. */
internal fun pairingFailureHint(code: String, deviceId: String): String {
    val id = deviceId.take(28)
    return when (code) {
        "DEVICE_TOKENS_INVALID_JSON" ->
            "Vercel JARVIS_DEVICE_TOKENS is not valid JSON. Keystroke-level fix: paste exactly what Copy JSON gives you — {\"device-id\":\"64-hex-token\"} — with straight double quotes, no extra text around it. Save, then Redeploy."
        "DEVICE_TOKENS_NOT_OBJECT" ->
            "Vercel JARVIS_DEVICE_TOKENS must be a JSON object like {\"device-id\":\"token\"}, not a list or plain string."
        "DEVICE_TOKENS_EMPTY" ->
            "Vercel JARVIS_DEVICE_TOKENS is empty. Tap Copy JSON, paste the whole object into that env var, Redeploy, then Pair now."
        "TOKEN_NOT_IN_MAP" ->
            "This phone's token is not inside Vercel JARVIS_DEVICE_TOKENS. Copy JSON from this phone again (it already contains the right token), replace the env value with that object, Redeploy, then Pair now."
        "TOKEN_DUPLICATED_IN_MAP" ->
            "The same token appears under two Device IDs in Vercel JARVIS_DEVICE_TOKENS. Keep one entry per phone, Redeploy, then Pair now."
        "RESERVED_DEVICE_ID" ->
            "The JSON maps this token to a reserved simulator Device ID (sim-pixel-9/auto). Use this phone's real Device ID: $id."
        "DEVICE_ID_MISMATCH" ->
            "The token matched an entry in Vercel, but its Device ID is not this phone's ($id). Copy JSON from this phone and use that exact object (merge other phones separately)."
        "TOKEN_HEADER_MISSING" ->
            "Pairing token is missing on this phone. Open Advanced / self-hosted, paste the token or the copied JSON, and save."
        "NO_ENTRY_MATCH" ->
            "Vercel accepted the request path but no entry matched this phone. Redeploy after changing JARVIS_DEVICE_TOKENS — env edits only apply to new deployments."
        else -> "Pairing was not accepted. In Marcus Settings, Copy JSON, update Vercel JARVIS_DEVICE_TOKENS, Redeploy, then tap Pair now."
    }
}

class MarcusApiClient(private val config: MarcusConfig) {

    private fun postJson(
        path: String,
        body: JSONObject,
        registration: Long? = null,
        readTimeoutMs: Int = 15_000
    ): JSONObject {
        val generation = registration ?: config.pairingGeneration
        if (registration == null && config.pairingPaused) throw PairingRequired()
        val base = config.brainUrl.trimEnd('/')
        val conn = (URL("$base$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("X-Jarvis-Token", config.pairingToken)
        }

        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val code = conn.responseCode
            if (code == 401) {
                config.pairingResult(generation, false)
                val failureCode = runCatching {
                    conn.errorStream?.bufferedReader()?.use { JSONObject(it.readText()).optString("code") }
                }.getOrNull().orEmpty()
                if (registration != null) {
                    MarcusLogStore.append("Pair failed ($failureCode) at $base$path")
                    throw PairingRequired(pairingFailureHint(failureCode, config.deviceId), failureCode)
                }
                throw PairingRequired()
            }
            if (code !in 200..299) {
                val body = runCatching {
                    conn.errorStream?.bufferedReader()?.use { JSONObject(it.readText()) }
                }.getOrNull()
                val reason = body?.optString("reason", "")?.takeIf { it.isNotBlank() }
                val fix = body?.optString("fix", "")?.takeIf { it.isNotBlank() }
                val fallback = if (path == "/api/command") "Command not accepted" else "HTTP $code"
                val detail = when {
                    reason != null && fix != null -> "$reason. $fix"
                    reason != null -> reason
                    else -> body?.optString("error")?.take(240)?.takeIf { it.isNotBlank() } ?: fallback
                }
                throw IllegalArgumentException(detail.take(400))
            }
            val text = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val response = if (text.isBlank()) JSONObject() else JSONObject(text)
            if (registration != null) config.pairingResult(generation, true)
            return response
        } finally { conn.disconnect() }
    }

    /** Authenticated, non-registration requests used by the simplified agent pages. */
    private fun requestWithoutBody(method: String, path: String): JSONObject {
        if (config.pairingPaused) throw PairingRequired()
        val conn = (URL("${config.brainUrl.trimEnd('/')}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("X-Jarvis-Token", config.pairingToken)
        }
        try {
            val code = conn.responseCode
            if (code == 401) {
                config.pairingResult(config.pairingGeneration, false)
                throw PairingRequired()
            }
            if (code !in 200..299) {
                val reason = runCatching {
                    conn.errorStream?.bufferedReader()?.use {
                        JSONObject(it.readText()).optString("error")
                    }
                }.getOrNull()
                throw IllegalArgumentException(reason?.take(240)?.takeIf { it.isNotBlank() } ?: "HTTP $code")
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun encodedId(id: String): String {
        require(id.isNotBlank() && id.length <= 160) { "A valid item ID is required" }
        return URLEncoder.encode(id, "UTF-8").replace("+", "%20")
    }

    suspend fun listMemories(): JSONObject = withContext(Dispatchers.IO) {
        requestWithoutBody("GET", "/api/memory")
    }

    suspend fun saveMemory(text: String): JSONObject = withContext(Dispatchers.IO) {
        val clean = text.trim()
        require(clean.isNotEmpty() && clean.length <= 2000) { "Enter a memory between 1 and 2000 characters." }
        postJson("/api/memory", JSONObject().put("text", clean).put("explicit", true))
    }

    suspend fun deleteMemory(id: String): JSONObject = withContext(Dispatchers.IO) {
        requestWithoutBody("DELETE", "/api/memory?id=${encodedId(id)}")
    }

    /** Vision describe via Brain perception (explicit vision route required server-side). */
    suspend fun describeImage(imageBase64: String, prompt: String): JSONObject =
        withContext(Dispatchers.IO) {
            postJson(
                "/api/perception/describe",
                JSONObject()
                    .put("imageBase64", imageBase64)
                    .put("prompt", prompt),
                readTimeoutMs = 90_000
            )
        }

    /** One step of the screen/web agent: brain picks the next action from a screen snapshot. */
    suspend fun uiAgentStep(goal: String, mode: String, snapshot: String, history: List<String>, app: String): JSONObject =
        withContext(Dispatchers.IO) {
            postJson(
                "/api/agent/ui-step",
                JSONObject()
                    .put("goal", goal.take(600))
                    .put("mode", mode)
                    .put("snapshot", snapshot.take(12_000))
                    .put("history", org.json.JSONArray(history.takeLast(12)))
                    .put("app", app.take(120)),
                readTimeoutMs = 45_000
            )
        }

    suspend fun summarizeMail(emails: org.json.JSONArray, question: String): JSONObject = withContext(Dispatchers.IO) {
        postJson("/api/agent/mail/summarize", JSONObject().put("emails", emails).put("question", question.take(300)), readTimeoutMs = 45_000)
    }

    suspend fun askWithContext(question: String, context: String, kind: String): JSONObject = withContext(Dispatchers.IO) {
        postJson(
            "/api/agent/ask-context",
            JSONObject().put("question", question.take(500)).put("context", context.take(14_000)).put("kind", kind),
            readTimeoutMs = 45_000
        )
    }

    /** One step of the Marcus Harness agent loop (may run tools on the Brain for up to ~45s). */
    suspend fun agentRun(body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        postJson("/api/agent/run", body, readTimeoutMs = 70_000)
    }

    suspend fun harnessStatus(): JSONObject = withContext(Dispatchers.IO) {
        requestWithoutBody("GET", "/api/agent/harness/status")
    }

    /** Persistent long-horizon Marcus Genius runs (checkpointed on the Brain). */
    suspend fun agentRunRequest(
        method: String,
        path: String,
        body: JSONObject? = null,
        readTimeoutMs: Int = 70_000
    ): JSONObject = withContext(Dispatchers.IO) {
        if (method.equals("GET", ignoreCase = true)) requestWithoutBody("GET", path)
        else postJson(path, body ?: JSONObject(), readTimeoutMs = readTimeoutMs)
    }

    /** Voice-driven GitHub dev agent (writes are Allow-gated on the phone + CI-gated on the Brain). */
    suspend fun githubStatus(): JSONObject = withContext(Dispatchers.IO) {
        requestWithoutBody("GET", "/api/github/status")
    }

    suspend fun githubPullRequests(): JSONObject = withContext(Dispatchers.IO) {
        requestWithoutBody("GET", "/api/github/prs")
    }

    suspend fun githubCommit(branch: String, message: String, files: org.json.JSONArray, base: String = ""): JSONObject =
        withContext(Dispatchers.IO) {
            postJson("/api/github/commit", JSONObject()
                .put("confirm", "GITHUB_PUSH").put("approval", true)
                .put("branch", branch).put("message", message).put("files", files)
                .put("base", base).put("deviceId", config.deviceId), readTimeoutMs = 60_000)
        }

    suspend fun githubPr(branch: String, title: String, body: String = "", base: String = ""): JSONObject =
        withContext(Dispatchers.IO) {
            postJson("/api/github/pr", JSONObject()
                .put("confirm", "GITHUB_PUSH").put("approval", true)
                .put("branch", branch).put("title", title).put("body", body)
                .put("base", base).put("deviceId", config.deviceId), readTimeoutMs = 45_000)
        }

    suspend fun githubMerge(number: Int, sha: String = ""): JSONObject = withContext(Dispatchers.IO) {
        postJson("/api/github/merge", JSONObject()
            .put("confirm", "GITHUB_MERGE").put("approval", true)
            .put("number", number).put("sha", sha).put("deviceId", config.deviceId), readTimeoutMs = 60_000)
    }

    /** Read-only code search on the Brain (explicit READ_CODE confirmation). */
    suspend fun codeSearch(query: String, path: String = ""): JSONObject = withContext(Dispatchers.IO) {
        postJson(
            "/api/code/search",
            JSONObject().put("confirm", "READ_CODE").put("query", query.take(300)).put("path", path.take(200)),
            readTimeoutMs = 45_000
        )
    }

    suspend fun draftMail(instruction: String): JSONObject = withContext(Dispatchers.IO) {
        postJson("/api/agent/mail/draft", JSONObject().put("instruction", instruction.take(1000)), readTimeoutMs = 45_000)
    }

    suspend fun dailyBriefing(): JSONObject = withContext(Dispatchers.IO) {
        requestWithoutBody("GET", "/api/briefing")
    }

    suspend fun runSandboxTerminal(
        command: String,
        timeoutMs: Int = 20_000,
        pipPackages: List<String> = emptyList(),
        npmPackages: List<String> = emptyList()
    ): JSONObject =
        withContext(Dispatchers.IO) {
            val clean = command.trim()
            require(clean.isNotEmpty() && clean.length <= 20_000) {
                "Enter a terminal command between 1 and 20000 characters."
            }
            val hasInstall = pipPackages.isNotEmpty() || npmPackages.isNotEmpty()
            val maxTimeoutMs = if (hasInstall) 120_000 else 30_000
            require(timeoutMs in 1_000..maxTimeoutMs) {
                "Terminal timeout must be between 1 and ${if (hasInstall) 120 else 30} seconds."
            }
            require(pipPackages.size <= 10 && npmPackages.size <= 10) {
                "At most 10 pip and 10 npm packages per sandbox run."
            }
            val body = JSONObject()
                .put("command", clean)
                .put("timeoutMs", timeoutMs)
                .put("confirm", "RUN_SANDBOX")
                .put("deviceId", config.deviceId)
            if (pipPackages.isNotEmpty()) {
                body.put("pipPackages", JSONArray(pipPackages))
            }
            if (npmPackages.isNotEmpty()) {
                body.put("npmPackages", JSONArray(npmPackages))
            }
            postJson(
                "/api/sandbox/terminal",
                body,
                readTimeoutMs = if (hasInstall) 150_000 else 60_000
            )
        }

    suspend fun listAutomations(): JSONObject = withContext(Dispatchers.IO) {
        requestWithoutBody("GET", "/api/agent/automations")
    }

    suspend fun createAutomation(prompt: String): JSONObject = withContext(Dispatchers.IO) {
        val clean = prompt.trim()
        require(clean.isNotEmpty() && clean.length <= 1000) { "Describe an automation in 1–1000 characters." }
        postJson("/api/agent/automations", JSONObject().put("prompt", clean))
    }

    suspend fun setAutomationEnabled(id: String, kind: String, enabled: Boolean): JSONObject =
        withContext(Dispatchers.IO) {
            require(kind == "task" || kind == "rule") { "Unknown automation type" }
            postJson(
                "/api/agent/automations/${encodedId(id)}/toggle?kind=$kind",
                JSONObject().put("enabled", enabled)
            )
        }

    suspend fun deleteAutomation(id: String, kind: String): JSONObject = withContext(Dispatchers.IO) {
        require(kind == "task" || kind == "rule") { "Unknown automation type" }
        requestWithoutBody("DELETE", "/api/agent/automations/${encodedId(id)}?kind=$kind")
    }

    suspend fun registerDevice(
        telemetry: JSONObject,
        capabilities: JSONObject,
        operator: OperatorProfile? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("deviceId", config.deviceId)
            put("name", config.deviceName)
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("capabilities", capabilities)
            put("telemetry", telemetry)
            operator?.let { put("operator", it.toJson()) }
        }
        postJson("/api/devices/register", body, config.beginPairing())
    }

    suspend fun sendHeartbeat(
        telemetry: JSONObject,
        capabilities: JSONObject,
        operator: OperatorProfile? = null
    ): List<BrainCommand> = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("deviceId", config.deviceId)
            put("name", config.deviceName)
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("capabilities", capabilities)
            put("telemetry", telemetry)
            operator?.let { put("operator", it.toJson()) }
        }
        flushAcks()
        val res = postJson("/api/devices/heartbeat", body)
        val arr = res.optJSONArray("commands") ?: JSONArray()
        val list = mutableListOf<BrainCommand>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            list.add(
                BrainCommand(
                    id = obj.getString("id"),
                    prompt = obj.optString("prompt", ""),
                    actions = obj.optJSONArray("actions") ?: JSONArray(),
                    summary = obj.optString("summary", ""),
                    resultMessage = obj.optString("result_message", ""),
                    verification = verificationSummary(obj.optJSONObject("verification"))
                )
            )
        }
        list
    }

    suspend fun ackCommand(
        commandId: String,
        status: String,
        resultMessage: String,
        actions: JSONArray
    ) = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("commandId", commandId)
            put("status", status)
            put("resultMessage", resultMessage)
            put("actions", actions)
        }
        config.saveAck(commandId, body.toString())
        flushAcks()
    }

    private fun flushAcks() {
        for ((key, json) in config.pendingAcks()) {
            postJson("/api/commands/ack", JSONObject(json as String))
            config.clearAck(key)
        }
    }

    suspend fun modelStatus(): JSONObject = withContext(Dispatchers.IO) {
        if (config.pairingPaused) throw PairingRequired()
        val base = config.brainUrl.trimEnd('/')
        val conn = (URL("$base/api/models/status").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("X-Jarvis-Token", config.pairingToken)
        }
        try {
            val code = conn.responseCode
            if (code == 401) {
                config.pairingResult(config.pairingGeneration, false)
                throw PairingRequired()
            }
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            val text = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    suspend fun approveCommand(commandId: String): JSONObject = withContext(Dispatchers.IO) {
        postJson("/api/commands/${commandPathId(commandId)}/approve", JSONObject())
    }

    suspend fun cancelCommand(commandId: String): JSONObject = withContext(Dispatchers.IO) {
        postJson("/api/commands/${commandPathId(commandId)}/cancel", JSONObject())
    }

    private fun commandPathId(commandId: String): String {
        require(commandId.isNotBlank() && commandId.length <= 160) { "A valid command ID is required" }
        return URLEncoder.encode(commandId, "UTF-8").replace("+", "%20")
    }

    suspend fun postNotification(app: String, sender: String, text: String, packageName: String) =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("deviceId", config.deviceId)
                put("app", app)
                put("packageName", packageName)
                put("sender", sender)
                put("text", text)
            }
            postJson("/api/notifications", body)
        }

    suspend fun sendCommand(prompt: String, operator: OperatorProfile? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("prompt", prompt)
                put("deviceId", config.deviceId)
                put("source", "android-app")
                operator?.let { put("operator", it.toJson()) }
            }
            postJson("/api/command", body)
        }

    /**
     * Optional read-only URL resolution through the Brain's existing
     * /api/agent/browser/resolve route. Never opens or dispatches anything;
     * failures return null so the embedded browser uses its on-device resolver.
     */
    suspend fun resolveBrowserUrl(query: String): String? = withContext(Dispatchers.IO) {
        if (config.pairingPaused || config.pairingToken.isBlank()) return@withContext null
        runCatching {
            val res = postJson("/api/agent/browser/resolve", JSONObject().put("query", query), readTimeoutMs = 3_000)
            if (!res.optBoolean("ok", false)) return@runCatching null
            val url = res.optString("url", "")
            when {
                url.startsWith("https://") -> url
                url.startsWith("http://") -> "https://" + url.substringAfter("://")
                else -> null
            }
        }.getOrNull()
    }

    suspend fun sendChatMessage(message: String, operator: OperatorProfile? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("message", message)
                put("sessionId", chatSessionId)
                put("deviceId", config.deviceId)
                operator?.let { put("operator", it.toJson()) }
            }
            // Outlast the Brain's 30 s model timeout: hanging up earlier loses a
            // slow answer that has already used one of the day's model requests.
            val res = postJson("/api/chat/session", body, readTimeoutMs = 45_000)
            // Store session ID for multi-turn conversation
            res.optString("sessionId").let { if (it.isNotEmpty()) chatSessionId = it }
            res
        }

    private var chatSessionId: String? = null
}
