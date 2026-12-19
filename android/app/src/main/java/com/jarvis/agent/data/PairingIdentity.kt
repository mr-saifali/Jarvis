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
