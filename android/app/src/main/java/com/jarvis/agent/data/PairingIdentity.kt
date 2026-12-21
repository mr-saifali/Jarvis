package com.jarvis.agent.data

import java.security.SecureRandom
import java.util.UUID

/** Creates and exports the private, per-install credential used by the existing Brain device auth. */
object PairingIdentity {
    private const val HEX = "0123456789abcdef"
    private val reservedDeviceIds = setOf("auto", "sim-pixel-9")

    internal data class ResolvedIdentity(
        val deviceId: String,
        val token: String,
        val generated: Boolean
    )

    fun newDeviceId(): String = "android-${UUID.randomUUID()}"

    internal fun resolveIdentity(
        existingId: String?,
        existingToken: String?,
        deviceIdGenerator: () -> String = { newDeviceId() },
        tokenGenerator: () -> String = { newToken() }
    ): ResolvedIdentity {
        var generated = false
        val deviceId = existingId?.trim()?.takeIf { it.isNotBlank() }
            ?: deviceIdGenerator().also { generated = true }
        val token = existingToken?.trim()?.takeIf { it.isNotBlank() }
            ?: tokenGenerator().also { generated = true }
        require(deviceId.isNotBlank() && token.isNotBlank()) { "Generated pairing identity is blank" }
        return ResolvedIdentity(deviceId, token, generated)
    }

    fun newToken(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return encodeTokenBytes(bytes)
    }

    internal fun encodeTokenBytes(bytes: ByteArray): String {
        require(bytes.size == 32) { "A pairing token requires exactly 32 random bytes" }
        val result = CharArray(bytes.size * 2)
        for (index in bytes.indices) {
            val value = bytes[index].toInt() and 0xff
            result[index * 2] = HEX[value ushr 4]
            result[index * 2 + 1] = HEX[value and 0x0f]
        }
        return String(result)
    }

    /**
     * Resolves what a person actually pastes into the "Pairing token" field.
     *
     * Accepts the raw 64-hex token, OR the whole copied JSON object
     * ({"android-…":"hex"}), OR the env line JARVIS_DEVICE_TOKENS={"…":"…"}.
     * Smart quotes, a UTF-8 BOM, surrounding whitespace and a JSON-string-wrapped
     * map are tolerated so copying from chat/Vercel never corrupts pairing.
     */
    internal data class PastedCredential(
        val token: String?,
        val jsonDeviceId: String?,
        val wasJson: Boolean
    )

    internal fun resolvePastedToken(raw: String, deviceId: String): PastedCredential {
        var text = raw.replace("\uFEFF", "").trim()
        text = text.replace(Regex("[\u201C\u201D\u201E\u201F\u2033]"), "\"")
            .replace(Regex("[\u2018\u2019]"), "'")
        // Allow "JARVIS_DEVICE_TOKENS=…" or "export JARVIS_DEVICE_TOKENS=…".
        text = text.replace(Regex("^\\s*(?:export\\s+)?(?:JARVIS_DEVICE_TOKENS|X-Jarvis-Token)\\s*=\\s*", RegexOption.IGNORE_CASE), "").trim()
        // A JSON-string-wrapped map: "{\"id\":\"token\"}".
        if (text.startsWith("\"") && text.endsWith("\"") && text.length > 1) {
            val unwrapped = unescapeJsonString(text.substring(1, text.length - 1)).trim()
            if (unwrapped.startsWith("{")) text = unwrapped
        }
        if (!text.startsWith("{")) return PastedCredential(text.takeIf { it.isNotBlank() }, null, false)
        val map = parseFlatStringMap(text) ?: return PastedCredential(null, null, true)
        val forThisPhone = map[deviceId]?.takeIf { it.isNotBlank() }
        val onlyKey = map.entries.singleOrNull()?.key
        return PastedCredential(forThisPhone, onlyKey, true)
    }

    /** Flat {"key":"value"} parser for the device-token map (no Android JSONObject in unit tests). */
    internal fun parseFlatStringMap(input: String): Map<String, String>? {
        val text = input.trim()
        if (!text.startsWith("{") || !text.endsWith("}")) return null
        val result = LinkedHashMap<String, String>()
        var i = 1
        val end = text.length - 1
        fun skipWs() { while (i < end && text[i].isWhitespace()) i++ }
        fun readString(): String? {
            if (i >= end || text[i] != '"') return null
            i += 1
            val sb = StringBuilder()
            while (i < end) {
                val c = text[i]
                when (c) {
                    '"' -> { i += 1; return sb.toString() }
                    '\\' -> {
                        i += 1
                        if (i >= end) return null
                        when (text[i]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 >= end) return null
                                val hex = text.substring(i + 1, i + 5)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> return null
                        }
                        i += 1
                    }
                    else -> { sb.append(c); i += 1 }
                }
            }
            return null
        }
        skipWs()
        if (i < end && text[i] == '}') return emptyMap()
        while (i < end) {
            skipWs()
            val key = readString() ?: return null
            skipWs()
            if (i >= end || text[i] != ':') return null
            i += 1
            skipWs()
            val value = readString() ?: return null
            if (result.containsKey(key)) return null
            result[key] = value
            skipWs()
            if (i >= end) break
            when (text[i]) {
                ',' -> i += 1
                else -> return null
            }
        }
        return result
    }

    private fun unescapeJsonString(body: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < body.length) {
            val c = body[i]
            if (c == '\\' && i + 1 < body.length) {
                when (val e = body[i + 1]) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    'u' -> {
                        if (i + 5 < body.length) {
                            val code = body.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) { sb.append(code.toChar()); i += 6 } else { sb.append(e); i += 2 }
                        } else { sb.append(e); i += 2 }
                    }
                    else -> { sb.append(e); i += 2 }
                }
            } else { sb.append(c); i += 1 }
        }
        return sb.toString()
    }

    /** The values are not trimmed: the exported strings must exactly match Android's auth headers/body. */
    fun deviceTokensJson(deviceId: String, token: String): String {
        require(deviceId.isNotBlank() && deviceId !in reservedDeviceIds) { "A valid Device ID is required" }
        require(token.isNotBlank()) { "A pairing token is required" }
        return "{${jsonString(deviceId)}:${jsonString(token)}}"
    }

    fun downloadName(deviceId: String): String {
        val safeId = deviceId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").take(64).ifBlank { "phone" }
        return "marcus-$safeId-pairing.json"
    }

    private fun jsonString(value: String): String = buildString {
        append('"')
        for (character in value) {
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    val code = character.code
                    if (code < 0x20) {
                        append("\\u")
                        append(HEX[(code ushr 12) and 0x0f])
                        append(HEX[(code ushr 8) and 0x0f])
                        append(HEX[(code ushr 4) and 0x0f])
                        append(HEX[code and 0x0f])
                    } else {
                        append(character)
                    }
                }
            }
        }
        append('"')
    }
}
