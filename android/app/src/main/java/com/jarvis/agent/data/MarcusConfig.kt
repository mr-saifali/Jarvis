package com.jarvis.agent.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class MarcusVoiceStyle { DOMINANT, SOFT }

/** NEURAL = on-device Piper male Hindi+English voice; PHONE = installed Android TTS voice. */
enum class MarcusVoiceEngineKind { NEURAL, PHONE }

object MarcusLogStore {
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs

    fun append(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val line = "[$ts] $msg"
        _logs.value = (listOf(line) + _logs.value).take(80)
    }
}

class MarcusConfig(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_agent_prefs", Context.MODE_PRIVATE)
    val themeModeFlow: StateFlow<MarcusThemeMode> = sharedThemeMode

    companion object {
        private val sharedThemeMode = MutableStateFlow(MarcusThemeMode.SYSTEM)
        /** Non-secret cloud default; each phone still needs its own private device token. */
        const val DEFAULT_BRAIN_URL = "https://marcuss.vercel.app"
        private const val IDENTITY_INITIALIZED = "pairing_identity_initialized"
        private val pairingLock = Any()
        private val identityLock = Any()
    }

    init {
        ensurePairingIdentity()
        sharedThemeMode.value = MarcusThemeMode.fromValue(prefs.getString("theme_mode", null))
    }

    /** Creates missing credentials once per install without replacing an existing phone's saved identity. */
    fun ensurePairingIdentity() {
        if (prefs.getBoolean(IDENTITY_INITIALIZED, false)) return
        synchronized(identityLock) {
            if (prefs.getBoolean(IDENTITY_INITIALIZED, false)) return@synchronized
            val existingId = prefs.getString("device_id", null)
            val existingToken = prefs.getString("pairing_token", null)
            val identity = PairingIdentity.resolveIdentity(existingId, existingToken)
            val editor = prefs.edit()
            editor.putString("device_id", identity.deviceId)
            editor.putString("pairing_token", identity.token)
            editor.putBoolean(IDENTITY_INITIALIZED, true)
            if (identity.generated) editor.putBoolean("pairing_paused", true)
            check(editor.commit()) { "Could not save this phone's pairing identity" }
        }
    }

    val pairingPaused: Boolean get() = prefs.getBoolean("pairing_paused", false) || brainUrl.isBlank() || pairingToken.isBlank()
    val pairingGeneration: Long get() = prefs.getLong("pairing_generation", 0L)
    fun beginPairing(): Long = synchronized(pairingLock) {
        val generation = pairingGeneration + 1
        prefs.edit().putLong("pairing_generation", generation).putBoolean("pairing_paused", true).apply()
        generation
    }
    fun pairingResult(generation: Long, accepted: Boolean) = synchronized(pairingLock) {
        if (generation == pairingGeneration) {
            if (!accepted && !pairingPaused) MarcusLogStore.append("HTTP 401: background requests paused. Check device pairing in Marcus Settings.")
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
        get() = prefs.getString("brain_url", null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_BRAIN_URL
        set(value) = prefs.edit().putString("brain_url", value.trim().trimEnd('/')).apply()

    var pairingToken: String
        get() = prefs.getString("pairing_token", "")?.trim().orEmpty()
        set(value) = prefs.edit().putString("pairing_token", value.trim()).apply()

    fun pairingJson(): String = PairingIdentity.deviceTokensJson(deviceId, pairingToken)

    var themeMode: MarcusThemeMode
        get() = sharedThemeMode.value
        set(value) {
            prefs.edit().putString("theme_mode", value.name).apply()
            sharedThemeMode.value = value
        }

    var voiceFeedback: Boolean
        get() = prefs.getBoolean("voice_feedback", true)
        set(value) = prefs.edit().putBoolean("voice_feedback", value).apply()

    /** Confident, deep and commanding by default; user can switch to Soft. */
    var voiceStyle: MarcusVoiceStyle
        get() = runCatching {
            MarcusVoiceStyle.valueOf(prefs.getString("voice_style", null) ?: "DOMINANT")
        }.getOrDefault(MarcusVoiceStyle.DOMINANT)
        set(value) { prefs.edit().putString("voice_style", value.name).apply() }

    /** On-device neural male voice by default; phone TTS remains selectable as fallback. */
    var voiceEngineKind: MarcusVoiceEngineKind
        get() = runCatching {
            MarcusVoiceEngineKind.valueOf(prefs.getString("voice_engine_kind", null) ?: "NEURAL")
        }.getOrDefault(MarcusVoiceEngineKind.NEURAL)
        set(value) { prefs.edit().putString("voice_engine_kind", value.name).apply() }

    /** Optional exact Android TTS voice name; blank = best available for the style. */
    var voiceName: String
        get() = prefs.getString("tts_voice_name", "")?.trim().orEmpty()
        set(value) = prefs.edit().putString("tts_voice_name", value.trim()).apply()

    /** Background Autopilot: notifications, due nudges, daily brief, watchlist, goals. */
    var backgroundAutopilot: Boolean
        get() = prefs.getBoolean("background_autopilot", true)
        set(value) = prefs.edit().putBoolean("background_autopilot", value).apply()

    /** Safe, non-sensitive commands can execute directly on Android without a cloud round-trip. */
    var localFirst: Boolean
        get() = prefs.getBoolean("local_first", true)
        set(value) = prefs.edit().putBoolean("local_first", value).apply()

    var deviceId: String
        get() = synchronized(identityLock) {
            val existing = prefs.getString("device_id", null)?.trim()
            if (!existing.isNullOrBlank()) return@synchronized existing
            val generated = PairingIdentity.newDeviceId()
            prefs.edit().putString("device_id", generated).apply()
            generated
        }
        set(value) = synchronized(identityLock) {
            prefs.edit().putString("device_id", value.trim()).apply()
        }

    var deviceName: String
        get() = prefs.getString("device_name", "${Build.MANUFACTURER} ${Build.MODEL}") ?: "Android Phone"
        set(value) = prefs.edit().putString("device_name", value.trim()).apply()

    // --- Dynamic Island (Project Marcus 2.0) ---

    /** Visual calibration offset for the island capsule, clamped to permitted bounds. */
    var dynamicIslandOffsetDp: Int
        get() = prefs.getInt("dynamic_island_offset_dp", 0).coerceIn(-24, 64)
        set(value) = prefs.edit().putInt("dynamic_island_offset_dp", value.coerceIn(-24, 64)).apply()

    /** User-started wake-word listening session (partial-results SpeechRecognizer). */
    var islandWakeListening: Boolean
        get() = prefs.getBoolean("island_wake_listening", false)
        set(value) = prefs.edit().putBoolean("island_wake_listening", value).apply()

    /** Whether the Dynamic Island was left on — restored after reboot. */
    var islandEnabled: Boolean
        get() = prefs.getBoolean("island_enabled", false)
        set(value) = prefs.edit().putBoolean("island_enabled", value).apply()

    /** One contextual spoken follow-up after silence in a deliberate voice session. */
    var proactiveVoice: Boolean
        get() = prefs.getBoolean("proactive_voice", true)
        set(value) = prefs.edit().putBoolean("proactive_voice", value).apply()

    /** Suppress proactive follow-ups during quiet hours (22:00-07:00). */
    var proactiveQuietHours: Boolean
        get() = prefs.getBoolean("proactive_quiet_hours", true)
        set(value) = prefs.edit().putBoolean("proactive_quiet_hours", value).apply()

    /** Global microphone mute: blocks wake listening, capture and proactive voice. */
    var globalMicMuted: Boolean
        get() = prefs.getBoolean("global_mic_muted", false)
        set(value) = prefs.edit().putBoolean("global_mic_muted", value).apply()

    /** Master switch for locally answering/reading/replying to notifications. */
    var notificationIntelligence: Boolean
        get() = prefs.getBoolean("notification_intelligence", true)
        set(value) = prefs.edit().putBoolean("notification_intelligence", value).apply()

    /**
     * Packages the user allowed notification intelligence for.
     * Empty means all packages (after notification access is granted).
     */
    var notificationAllowedPackages: Set<String>
        get() = prefs.getStringSet("notification_allowed_packages", emptySet()).orEmpty()
        set(value) = prefs.edit().putStringSet("notification_allowed_packages", value).apply()
}
