package com.jarvis.agent.service

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.MarcusVoiceEngineKind
import com.jarvis.agent.data.MarcusVoiceStyle
import java.util.Locale

/**
 * Marcus reply voice facade: on-device neural male Piper voices (Hindi + English
 * via sherpa-onnx) by default, with the phone's Android TTS as automatic fallback
 * while the ~42 MB voice packs download or if native synthesis fails.
 */
object MarcusVoiceEngine {
    private data class PendingSpeech(val text: String, val language: String)

    private val lock = Any()
    private val pending = mutableListOf<PendingSpeech>()
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var speaking = false
    @Volatile private var speechGeneration = 0
    @Volatile private var activeUtterance: String? = null
    @Volatile private var speakingListener: ((Boolean) -> Unit)? = null

    /**
     * Observes start/end of every spoken line so the island can swap its mic icon
     * for a stop square while TTS is talking (and return to listening afterwards).
     * Callbacks may arrive on a binder thread — callers post to the main thread.
     */
    fun setSpeakingListener(listener: ((Boolean) -> Unit)?) {
        speakingListener = listener
    }

    fun isSpeaking(): Boolean = speaking

    private fun notifySpeaking(value: Boolean) {
        if (speaking == value) return
        speaking = value
        runCatching { speakingListener?.invoke(value) }
    }

    private fun utteranceFinished(utteranceId: String?) {
        val active = activeUtterance
        if (utteranceId != null && active != null && utteranceId != active) return
        val still = runCatching { tts?.isSpeaking == true }.getOrDefault(false)
        if (!still) activeUtterance = null
        notifySpeaking(still)
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (tts != null) return
            val appContext = context.applicationContext
            try {
                tts = TextToSpeech(appContext) { status ->
                    if (status != TextToSpeech.SUCCESS) {
                        MarcusLogStore.append("TTS initialization failed with status $status")
                        return@TextToSpeech
                    }
                    val engine = synchronized(lock) { tts } ?: return@TextToSpeech
                    runCatching {
                        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) { notifySpeaking(true) }
                            override fun onDone(utteranceId: String?) { utteranceFinished(utteranceId) }
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) { utteranceFinished(utteranceId) }
                            override fun onError(utteranceId: String?, errorCode: Int) { utteranceFinished(utteranceId) }
                            override fun onStop(utteranceId: String?, interrupted: Boolean) { utteranceFinished(utteranceId) }
                        })
                    }
                    synchronized(lock) {
                        ready = true
                        val queued = pending.toList()
                        pending.clear()
                        queued.forEach { item -> speakNow(appContext, engine, item.text, item.language) }
                    }
                }
            } catch (e: Exception) {
                tts = null
                MarcusLogStore.append("TTS unavailable: ${e.message}")
            }
        }
    }

    /** Applies a new style/voice immediately after a Settings change. */
    fun applyStyle(context: Context) {
        val engine = synchronized(lock) { tts?.takeIf { ready } } ?: return
        applyVoice(context, engine, "en-IN")
    }

    /** Naam se ladka voice pehchanna (Android API 34 se pehle Voice.gender nahi hota). */
    @JvmStatic fun isLikelyMaleVoice(name: String): Boolean = MarcusVoiceNames.isLikelyMaleVoice(name)

    /** Installed TTS voices, best (deep male Indian) first, for the Settings picker. */
    fun availableVoices(context: Context): List<String> {
        init(context)
        val engine = synchronized(lock) { tts } ?: return emptyList()
        return runCatching { engine.voices.orEmpty().map { it.name }.sorted() }.getOrDefault(emptyList())
    }

    /** Best installed ladka voice dhoondh kar pakka set karta hai; baad me wahi chalega. */
    fun applyMaleVoice(context: Context): String? {
        init(context)
        val engine = synchronized(lock) { tts } ?: return null
        val config = MarcusConfig(context)
        val voices = runCatching { engine.voices.orEmpty().toList() }.getOrDefault(emptyList())
        val maleVoices = voices.filter { isLikelyMaleVoice(it.name) }
        val best = (maleVoices.ifEmpty { voices })
            .filter { it.locale != null && !it.name.isNullOrBlank() }
            .maxByOrNull { voiceScore(it, dominant = true, languageTag = "en-IN") } ?: return null
        config.voiceName = best.name
        engine.setPitch(0.76f)
        engine.setSpeechRate(0.96f)
        val ok = runCatching { engine.setVoice(best) }.getOrDefault(TextToSpeech.ERROR) == TextToSpeech.SUCCESS
        MarcusLogStore.append(if (ok) "Marcus ladka voice: ${best.name}" else "Ladka voice select nahi ho paya: ${best.name}")
        return best.name.takeIf { ok }
    }

    fun selectedVoiceName(context: Context): String {
        val config = MarcusConfig(context)
        return if (config.voiceEngineKind == MarcusVoiceEngineKind.NEURAL) {
            MarcusNeuralVoiceEngine.status(context)
        } else {
            config.voiceName.ifBlank { "Phone TTS · Auto (best ladka voice)" }
        }
    }

    @JvmOverloads
    fun speak(context: Context, text: String, languageTag: String = "en-IN") {
        val clean = speechText(text)
        if (clean.isEmpty()) return
        init(context)
        val config = MarcusConfig(context)
        val gen = synchronized(lock) { ++speechGeneration }
        if (config.voiceEngineKind == MarcusVoiceEngineKind.NEURAL) {
            val dominant = config.voiceStyle != MarcusVoiceStyle.SOFT
            val speed = if (dominant) 1.0f else 1.08f
            notifySpeaking(true)
            val accepted = MarcusNeuralVoiceEngine.speak(context.applicationContext, clean, speed) { played ->
                synchronized(lock) {
                    if (gen != speechGeneration) return@synchronized
                    if (!played) {
                        val engine = tts
                        if (ready && engine != null) {
                            speakNow(context, engine, clean, languageTag)
                        } else {
                            notifySpeaking(false)
                        }
                    } else {
                        activeUtterance = null
                        notifySpeaking(false)
                    }
                }
            }
            if (accepted) {
                MarcusLogStore.append("MARCUS neural spoke: \"$clean\"")
                return
            }
        }
        synchronized(lock) {
            val engine = tts
            if (!ready || engine == null) {
                if (pending.none { it.text == clean && it.language == languageTag }) {
                    pending.add(PendingSpeech(clean, languageTag))
                    if (pending.size > 3) pending.removeAt(0)
                }
                MarcusLogStore.append("TTS queued while initializing: \"$clean\"")
                notifySpeaking(true)
                return
            }
            speakNow(context, engine, clean, languageTag)
        }
        notifySpeaking(true)
    }

    private fun speakNow(context: Context, engine: TextToSpeech, text: String, languageTag: String) {
        applyVoice(context, engine, languageTag)
        val utteranceId = "marcus_${System.currentTimeMillis()}"
        activeUtterance = utteranceId
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        MarcusLogStore.append("MARCUS spoke: \"$text\"")
    }

    private fun applyVoice(context: Context, engine: TextToSpeech, languageTag: String) {
        val config = MarcusConfig(context)
        val dominant = config.voiceStyle != MarcusVoiceStyle.SOFT
        engine.setPitch(if (dominant) 0.76f else 0.96f)
        engine.setSpeechRate(if (dominant) 0.96f else 1.02f)

        val voices = runCatching { engine.voices.orEmpty().toList() }.getOrDefault(emptyList())
        val usable = voices.filter { it.locale != null && !it.name.isNullOrBlank() }
        val malePool = usable.filter { isLikelyMaleVoice(it.name) }
        val chosen = voices.firstOrNull { it.name == config.voiceName }
            ?: (if (dominant && malePool.isNotEmpty()) malePool else usable)
                .maxByOrNull { voiceScore(it, dominant, languageTag) }
        if (dominant && chosen != null && config.voiceName.isBlank() && isLikelyMaleVoice(chosen.name)) {
            config.voiceName = chosen.name
        }

        if (chosen != null && runCatching { engine.setVoice(chosen) }.getOrDefault(TextToSpeech.ERROR) == TextToSpeech.SUCCESS) {
            return
        }
        var result = engine.setLanguage(Locale.forLanguageTag(languageTag))
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            result = engine.setLanguage(Locale.UK)
        }
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.US)
        }
    }

    /** Prefers a deep male Indian/English voice on the installed TTS engine. */
    private fun voiceScore(voice: Voice, dominant: Boolean, languageTag: String): Double {
        val lang = voice.locale?.language?.lowercase() ?: ""
        val country = voice.locale?.country?.uppercase() ?: ""
        val name = voice.name.lowercase()
        var score = 0.0
        if (lang == "en") score += 6.0
        else if (lang == "hi") score += 4.0
        if (country == "IN") score += 8.0
        else if (country == "GB") score += 4.0
        else if (country == "US") score += 2.0
        if (languageTag.equals(voice.locale?.toLanguageTag(), ignoreCase = true)) score += 2.0
        if (dominant) {
            if (isLikelyMaleVoice(name)) score += 30.0
            if (MarcusVoiceNames.isLikelyFemaleVoice(name)) score -= 40.0
            if (name.contains("neural") || name.contains("natural") || name.contains("google")) score += 2.0
            if (name.contains("deep") || name.contains("command") || name.contains("indian")) score += 1.5
        }
        score += (voice.quality / 2.0)
        if (voice.isNetworkConnectionRequired) score -= 1.0
        return score
    }

    fun stop(context: Context) {
        synchronized(lock) { speechGeneration++ }
        MarcusNeuralVoiceEngine.stop()
        synchronized(lock) {
            pending.clear()
            activeUtterance = null
            tts?.stop()
        }
        notifySpeaking(false)
        MarcusLogStore.append("MARCUS voice interrupted")
    }

    fun shutdown() {
        synchronized(lock) { speechGeneration++ }
        MarcusNeuralVoiceEngine.shutdown()
        synchronized(lock) {
            pending.clear()
            activeUtterance = null
            ready = false
            tts?.stop()
            tts?.shutdown()
            tts = null
        }
        notifySpeaking(false)
    }

    /** Keep speech readable; links and long status dumps are not read character-by-character. */
    fun speechText(raw: String): String = raw
        .replace(Regex("https?://\\S+"), "link")
        .replace(Regex("[*_`#{}\\[\\]<>\\u2014\\u2026]"), " ")
        .replace(Regex("[\\p{So}\\p{Sk}]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(1200)
}
