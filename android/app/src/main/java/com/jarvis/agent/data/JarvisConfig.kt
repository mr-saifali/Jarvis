package com.jarvis.agent.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

object JarvisLogStore {
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs

    fun append(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val line = "[$ts] $msg"
        _logs.value = (listOf(line) + _logs.value).take(80)
    }
}

class JarvisConfig(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_agent_prefs", Context.MODE_PRIVATE)

    init {
        // Pre-configure brain for single-user APK — no setup form needed
        if (prefs.getString("brain_url", "").isNullOrBlank()) {
            prefs.edit()
                .putString("brain_url", "https://jarvis-agent.vercel.app")
                .putString("pairing_token", "jarvis-hud-2026-saif")
                .apply()
        }
    }

    init {
        // Pre-configure brain for single-user APK — no setup form needed
        if (prefs.getString("brain_url", "").isNullOrBlank()) {
            prefs.edit()
                .putString("brain_url", "https://jarvis-agent.vercel.app")
                .putString("pairing_token", "jarvis-hud-2026-saif")
                .apply()
        }
    }

    init {
        // Pre-configure brain for single-user APK — no setup form needed
        if (prefs.getString("brain_url", "").isNullOrBlank()) {
            prefs.edit()
                .putString("brain_url", "https://jarvis-agent.vercel.app")
                .putString("pairing_token", "jarvis-hud-2026-saif")
                .apply()
        }
    }

    init {
        // Pre-configure brain for single-user APK — no setup form needed
        if (prefs.getString("brain_url", "").isNullOrBlank()) {
            prefs.edit()
                .putString("brain_url", "https://jarvis-agent.vercel.app")
                .putString("pairing_token", "jarvis-hud-2026-saif")
                .apply()
        }
    }

    companion object { private val pairingLock = Any() }
    val pairingPaused: Boolean get() = prefs.getBoolean("pairing_paused", false) || brainUrl.isBlank() || pairingToken.isBlank()
    val pairingGeneration: Long get() = prefs.getLong("pairing_generation", 0L)
    fun beginPairing(): Long = synchronized(pairingLock) {
        val generation = pairingGeneration + 1
        prefs.edit().putLong("pairing_generation", generation).putBoolean("pairing_paused", true).apply()
        generation
    }
    fun pairingResult(generation: Long, accepted: Boolean) = synchronized(pairingLock) {
        if (generation == pairingGeneration) {
            if (!accepted && !pairingPaused) JarvisLogStore.append("HTTP 401: background requests paused. Check device pairing in Setup.")
            prefs.edit().putBoolean("pairing_paused", !accepted).apply()
        }
    }

    private fun ackPrefix() = "ack:$brainUrl:$deviceId:"
    fun saveAck(id: String, json: String) {
        check(prefs.edit().putString(ackPrefix() + id, json).commit())
    }
    fun pendingAcks() = prefs.all.filterKeys { it.startsWith(ackPrefix()) }
    fun clearAck(key: String) { prefs.edit().remove(key).apply() }

    var brainUrl: String
        get() = prefs.getString("brain_url", "") ?: ""
        set(value) = prefs.edit().putString("brain_url", value.trim().trimEnd('/')).apply()

    var pairingToken: String
        get() = prefs.getString("pairing_token", "") ?: ""
        set(value) = prefs.edit().putString("pairing_token", value.trim()).apply()

    var voiceFeedback: Boolean
        get() = prefs.getBoolean("voice_feedback", true)
        set(value) = prefs.edit().putBoolean("voice_feedback", value).apply()

    var deviceId: String
        get() {
            val existing = prefs.getString("device_id", null)
            if (!existing.isNullOrBlank()) return existing
            val generated = "android-${UUID.randomUUID().toString().take(8)}"
            prefs.edit().putString("device_id", generated).apply()
            return generated
        }
        set(value) = prefs.edit().putString("device_id", value.trim()).apply()

    var deviceName: String
        get() = prefs.getString("device_name", "${Build.MANUFACTURER} ${Build.MODEL}") ?: "Android Phone"
        set(value) = prefs.edit().putString("device_name", value.trim()).apply()
}
