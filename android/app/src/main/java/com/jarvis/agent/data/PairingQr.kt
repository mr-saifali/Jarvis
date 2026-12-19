package com.jarvis.agent.data

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** Credentials scanned from the offline generator. The token is deliberately redacted from toString. */
class PairingCredentials(
    val brainUrl: String,
    val deviceId: String,
    val token: String
) {
    override fun toString(): String =
        "PairingCredentials(brainUrl=$brainUrl, deviceId=$deviceId, token=[redacted])"
}

/** Strict parser for the versioned, HTTPS-only payload produced by tools/pairing/index.html. */
object PairingQr {
    private const val MAX_PAYLOAD_LENGTH = 2_048
    private const val MAX_BRAIN_URL_LENGTH = 512
    private val allowedKeys = setOf("brain", "device", "token")
    private val deviceIdPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    private val tokenPattern = Regex("[0-9a-f]{64}")
    private val blockedDeviceIds = setOf("auto", "sim-pixel-9", "__proto__", "prototype", "constructor")

    fun parse(raw: String?): PairingCredentials {
        try {
            val content = raw?.trim().orEmpty()
            require(content.isNotEmpty() && content.length <= MAX_PAYLOAD_LENGTH) { "Invalid pairing QR" }
            val uri = URI(content)
            require(
                uri.scheme == "marcus" &&
                    uri.host == "pair" &&
                    uri.path == "/v1" &&
                    uri.rawUserInfo == null &&
                    uri.port == -1 &&
                    uri.rawFragment == null
            ) { "Invalid pairing QR" }

            val values = parseQuery(uri.rawQuery)
            require(values.keys == allowedKeys) { "Invalid pairing QR" }
            val brainUrl = normalizeBrainUrl(values.getValue("brain"))
            val deviceId = normalizeDeviceId(values.getValue("device"))
            val token = values.getValue("token")
            require(tokenPattern.matches(token)) { "Invalid pairing token" }
            return PairingCredentials(brainUrl, deviceId, token)
        } catch (_: Exception) {
            // Do not echo decoder failures: a malformed field can contain credential material.
            throw IllegalArgumentException("Invalid pairing QR")
        }
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        require(!rawQuery.isNullOrBlank() && rawQuery.length <= MAX_PAYLOAD_LENGTH) { "Invalid pairing QR" }
        val values = mutableMapOf<String, String>()
        for (field in rawQuery.split('&')) {
            val parts = field.split('=', limit = 2)
            require(parts.size == 2) { "Invalid pairing QR" }
            val key = decode(parts[0])
            val value = decode(parts[1])
            require(key in allowedKeys && !values.containsKey(key)) { "Invalid pairing QR" }
            values[key] = value
        }
        return values
    }

    private fun decode(value: String): String =
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())

    internal fun normalizeBrainUrl(raw: String): String {
        val candidate = raw.trim().trimEnd('/')
        require(candidate.isNotEmpty() && candidate.length <= MAX_BRAIN_URL_LENGTH) { "Invalid Brain URL" }
        val uri = URI(candidate)
        require(
            uri.scheme == "https" &&
                !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null &&
                uri.rawQuery == null &&
                uri.rawFragment == null
        ) { "Pairing requires an HTTPS Brain URL without login, query or fragment" }
        return candidate
    }

    internal fun normalizeDeviceId(raw: String): String {
        val candidate = raw.trim()
        require(deviceIdPattern.matches(candidate) && candidate.lowercase() !in blockedDeviceIds) {
            "Invalid Device ID"
        }
        return candidate
    }
}
