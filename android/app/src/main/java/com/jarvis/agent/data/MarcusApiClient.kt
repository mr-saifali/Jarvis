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

class PairingRequired : Exception("Pairing was not accepted. In Marcus Settings, download JSON, update Vercel JARVIS_DEVICE_TOKENS, redeploy, then tap Pair now.")

class MarcusApiClient(private val config: MarcusConfig) {

    private fun postJson(path: String, body: JSONObject, registration: Long? = null): JSONObject {
        val generation = registration ?: config.pairingGeneration
        if (registration == null && config.pairingPaused) throw PairingRequired()
        val base = config.brainUrl.trimEnd('/')
        val conn = (URL("$base$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("X-Jarvis-Token", config.pairingToken)
        }

        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val code = conn.responseCode
            if (code == 401) {
                config.pairingResult(generation, false)
                throw PairingRequired()
            }
            if (code == 400 && path == "/api/command") {
                val reason = runCatching { conn.errorStream?.bufferedReader()?.use { JSONObject(it.readText()).optString("error") } }.getOrNull()
                throw IllegalArgumentException(reason?.take(240)?.takeIf { it.isNotBlank() } ?: "Command not accepted")
            }
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            val text = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val response = if (text.isBlank()) JSONObject() else JSONObject(text)
            if (registration != null) config.pairingResult(generation, true)
            return response
        } finally { conn.disconnect() }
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

    suspend fun postNotification(app: String, sender: String, text: String) =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("deviceId", config.deviceId)
                put("app", app)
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

    suspend fun sendChatMessage(message: String, operator: OperatorProfile? = null): JSONObject =
        withContext(Dispatchers.IO) {
            val body = JSONObject().apply {
                put("message", message)
                put("sessionId", chatSessionId)
                put("deviceId", config.deviceId)
                operator?.let { put("operator", it.toJson()) }
            }
            val res = postJson("/api/chat/session", body)
            // Store session ID for multi-turn conversation
            res.optString("sessionId").let { if (it.isNotEmpty()) chatSessionId = it }
            res
        }

    private var chatSessionId: String? = null
}
