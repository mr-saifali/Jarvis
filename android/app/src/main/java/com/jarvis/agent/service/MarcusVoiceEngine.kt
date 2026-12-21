package com.jarvis.agent.service

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.jarvis.agent.data.MarcusLogStore
import java.util.Locale

/** Android TTS with initialization queuing, locale fallback and explicit interruption support. */
object MarcusVoiceEngine {
    private data class PendingSpeech(val text: String, val language: String)

    private val lock = Any()
    private val pending = mutableListOf<PendingSpeech>()
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var speaking = false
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
                    engine.setPitch(0.94f)
                    engine.setSpeechRate(1.0f)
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
                        queued.forEach { item -> speakNow(engine, item.text, item.language) }
                    }
                }
            } catch (e: Exception) {
                tts = null
                MarcusLogStore.append("TTS unavailable: ${e.message}")
            }
        }
    }

    @JvmOverloads
    fun speak(context: Context, text: String, languageTag: String = "en-IN") {
        val clean = speechText(text)
        if (clean.isEmpty()) return
        init(context)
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
            speakNow(engine, clean, languageTag)
        }
        notifySpeaking(true)
    }

    private fun speakNow(engine: TextToSpeech, text: String, languageTag: String) {
        val requested = Locale.forLanguageTag(languageTag)
        var result = engine.setLanguage(requested)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            result = engine.setLanguage(Locale.UK)
        }
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.US)
        }
        engine.setPitch(0.94f)
        engine.setSpeechRate(1.0f)
        val utteranceId = "marcus_${System.currentTimeMillis()}"
        activeUtterance = utteranceId
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        MarcusLogStore.append("MARCUS spoke: \"$text\"")
    }

    fun stop(context: Context) {
        synchronized(lock) {
            pending.clear()
            activeUtterance = null
            tts?.stop()
        }
        notifySpeaking(false)
        MarcusLogStore.append("MARCUS voice interrupted")
    }

    fun shutdown() {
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
        .replace(Regex("[*_`#{}\\[\\]<>]"), " ")
        .replace(Regex("[\\p{So}\\p{Sk}]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(1200)
}
