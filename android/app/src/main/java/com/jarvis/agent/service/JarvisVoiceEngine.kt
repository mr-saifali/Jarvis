package com.jarvis.agent.service

import android.content.Context
import android.speech.tts.TextToSpeech
import com.jarvis.agent.data.JarvisLogStore
import java.util.Locale

/** Android TTS with initialization queuing, locale fallback and explicit interruption support. */
object JarvisVoiceEngine {
    private data class PendingSpeech(val text: String, val language: String)

    private val lock = Any()
    private val pending = mutableListOf<PendingSpeech>()
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false

    fun init(context: Context) {
        synchronized(lock) {
            if (tts != null) return
            val appContext = context.applicationContext
            try {
                tts = TextToSpeech(appContext) { status ->
                    if (status != TextToSpeech.SUCCESS) {
                        JarvisLogStore.append("TTS initialization failed with status $status")
                        return@TextToSpeech
                    }
                    val engine = synchronized(lock) { tts } ?: return@TextToSpeech
                    engine.setPitch(0.94f)
                    engine.setSpeechRate(1.0f)
                    synchronized(lock) {
                        ready = true
                        val queued = pending.toList()
                        pending.clear()
                        queued.forEach { item -> speakNow(engine, item.text, item.language) }
                    }
                }
            } catch (e: Exception) {
                tts = null
                JarvisLogStore.append("TTS unavailable: ${e.message}")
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
                JarvisLogStore.append("TTS queued while initializing: \"$clean\"")
                return
            }
            speakNow(engine, clean, languageTag)
        }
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
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_${System.currentTimeMillis()}")
        JarvisLogStore.append("JARVIS spoke: \"$text\"")
    }

    fun stop(context: Context) {
        synchronized(lock) {
            pending.clear()
            tts?.stop()
        }
        JarvisLogStore.append("JARVIS voice interrupted")
    }

    fun shutdown() {
        synchronized(lock) {
            pending.clear()
            ready = false
            tts?.stop()
            tts?.shutdown()
            tts = null
        }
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
