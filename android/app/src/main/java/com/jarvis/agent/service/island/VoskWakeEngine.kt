package com.jarvis.agent.service.island

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Silent wake-word engine.
 *
 * The platform SpeechRecognizer beeps on every session start — that beep is the
 * Google app, not Marcus, and it cannot be muted. So the wake word is detected
 * here instead: we read the microphone ourselves and run a small offline Vosk
 * model restricted to the wake phrases. No recognizer session is created, so
 * there is nothing to beep.
 *
 * The model lives in assets (downloaded by CI, not committed) under
 * [MODEL_ASSET]. If it is missing the engine reports itself unavailable and the
 * service falls back to the old recognizer path.
 */
class VoskWakeEngine(
    private val context: Context,
    private val onWake: () -> Unit
) {
    companion object {
        const val MODEL_ASSET = "vosk-model-small-en-us"
        private const val TAG = "VoskWake"
        private const val SAMPLE_RATE = 16_000
        /** Restrict decoding to the wake phrases so background speech is ignored. */
        private const val GRAMMAR = """["marcus", "hey marcus", "markus", "[unk]"]"""
    }

    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var lastWakeAt = 0L

    /** Cheap asset check, so the service can decide who owns the microphone. */
    fun isAvailable(): Boolean = runCatching {
        context.assets.list(MODEL_ASSET)?.isNotEmpty() == true
    }.getOrDefault(false)

    fun start(): Boolean {
        if (running.get()) return true
        if (!isAvailable()) {
            Log.i(TAG, "model asset $MODEL_ASSET missing")
            return false
        }
        return runCatching {
            stopInternal()
            val loaded = Model(context.assets, MODEL_ASSET)
            model = loaded
            recognizer = Recognizer(loaded, SAMPLE_RATE.toFloat(), GRAMMAR)
            running.set(true)
            worker = Thread({ loop() }, "vosk-wake").apply { isDaemon = true; start() }
            Log.i(TAG, "wake engine started")
            true
        }.getOrElse {
            Log.w(TAG, "could not start: ${it.message}")
            stopInternal()
            false
        }
    }

    fun stop() {
        running.set(false)
        worker?.join(600)
        worker = null
    }

    private fun stopInternal() {
        running.set(false)
        runCatching { recognizer?.close() }
        runCatching { model?.close() }
        recognizer = null
        model = null
    }

    private fun loop() {
        val bufferSize = maxOf(
            AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
            SAMPLE_RATE / 2 * 2
        )
        val record = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize * 2
            )
        }.getOrNull()
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "microphone unavailable")
            runCatching { record?.release() }
            return
        }
        val chunk = ByteArray(bufferSize)
        runCatching {
            record.startRecording()
            while (running.get()) {
                val read = record.read(chunk, 0, chunk.size)
                if (read <= 0) continue
                val local = recognizer ?: break
                if (local.acceptWaveForm(chunk, read)) {
                    check(local.result)
                } else {
                    check(local.partialResult)
                }
            }
        }.onFailure { Log.w(TAG, "loop stopped: ${it.message}") }
        runCatching { record.stop() }
        runCatching { record.release() }
    }

    /** The grammar keeps results tiny; any mention of the name is a hit. */
    private fun check(json: String?) {
        if (json.isNullOrEmpty()) return
        val lower = json.lowercase()
        if (!lower.contains("marcus") && !lower.contains("markus")) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastWakeAt < 2_000) return
        lastWakeAt = now
        // Reset so the same utterance cannot fire twice.
        runCatching { recognizer?.reset() }
        android.os.Handler(context.mainLooper).post { onWake() }
    }
}
