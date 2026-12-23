package com.jarvis.agent.service.island

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Silent wake-word engine built on sherpa-onnx keyword spotting.
 *
 * Why this exists: the platform SpeechRecognizer beeps on every session start
 * and that beep comes from the Google app, not from Marcus — it cannot be
 * muted. So the wake word is detected here instead: we read the microphone
 * ourselves and run a small offline keyword spotter. No recognizer session is
 * created, so there is nothing to beep.
 *
 * The model (encoder/decoder/joiner + tokens + keyword list) is downloaded by
 * CI into assets/kws, not committed. It is copied to app storage on first run
 * and handed to the spotter as plain file paths.
 *
 * Recognised keywords: MARCUS, MARKUS, MARK US, HEY MARCUS, HI MARCUS,
 * HELLO MARCUS, MARCUSSS.
 */
class SherpaWakeEngine(
    private val context: Context,
    private val onWake: (String) -> Unit
) {
    companion object {
        private const val TAG = "SherpaWake"
        private const val ASSET_DIR = "kws"
        private const val SAMPLE_RATE = 16_000
        private const val MODEL_VERSION = "1"
        private const val CHUNK_SAMPLES = 1_600 // 100 ms
    }

    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    private var spotter: KeywordSpotter? = null
    private var lastWakeAt = 0L

    /** Cheap asset check so the service can decide who owns the microphone. */
    fun isAvailable(): Boolean = runCatching {
        context.assets.list(ASSET_DIR)?.contains("encoder.onnx") == true
    }.getOrDefault(false)

    fun start(): Boolean {
        if (running.get()) return true
        if (!isAvailable()) {
            Log.i(TAG, "model asset missing, falling back")
            return false
        }
        return runCatching {
            stopInternal()
            val dir = ensureModelDir()
            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = File(dir, "encoder.onnx").absolutePath,
                        decoder = File(dir, "decoder.onnx").absolutePath,
                        joiner = File(dir, "joiner.onnx").absolutePath
                    ),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = 1,
                    debug = false,
                    provider = "cpu",
                    modelType = "zipformer2"
                ),
                keywordsFile = File(dir, "keywords.txt").absolutePath,
                keywordsScore = 2.0f,
                keywordsThreshold = 0.35f,
                maxActivePaths = 4,
                numTrailingBlanks = 2
            )
            spotter = KeywordSpotter(config = config)
            running.set(true)
            worker = Thread({ loop(dir) }, "sherpa-wake").apply {
                isDaemon = true
                start()
            }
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
        runCatching { spotter?.release() }
        spotter = null
    }

    /** Copies the kws assets into app storage once per model version. */
    private fun ensureModelDir(): File {
        val dir = File(context.filesDir, "sherpa-kws")
        val stamp = File(dir, "version.txt")
        val fresh = stamp.exists() && stamp.readText().trim() == MODEL_VERSION &&
            File(dir, "encoder.onnx").exists()
        if (fresh) return dir

        dir.mkdirs()
        for (name in listOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt", "keywords.txt")) {
            context.assets.open("$ASSET_DIR/$name").use { input ->
                File(dir, name).outputStream().use { output -> input.copyTo(output) }
            }
        }
        stamp.writeText(MODEL_VERSION)
        return dir
    }

    private fun keywordsInline(dir: File): String = runCatching {
        File(dir, "keywords-inline.txt").readText().trim()
    }.getOrDefault("")

    private fun loop(dir: File) {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val record = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer * 2, SAMPLE_RATE)
            )
        }.getOrNull()
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "microphone unavailable")
            runCatching { record?.release() }
            return
        }

        val local = spotter
        if (local == null) {
            runCatching { record.release() }
            return
        }

        val buffer = ShortArray(CHUNK_SAMPLES)
        runCatching {
            record.startRecording()
            val stream = local.createStream(keywordsInline(dir))
            while (running.get()) {
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) continue
                val samples = FloatArray(read)
                for (i in 0 until read) samples[i] = buffer[i] / 32768.0f
                stream.acceptWaveform(samples, SAMPLE_RATE)
                while (local.isReady(stream)) local.decode(stream)
                val keyword = local.getResult(stream).keyword
                if (keyword.isNotEmpty()) {
                    local.reset(stream)
                    fire(keyword)
                }
            }
            stream.release()
        }.onFailure { Log.w(TAG, "loop stopped: ${it.message}") }
        runCatching { record.stop() }
        runCatching { record.release() }
    }

    private fun fire(keyword: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastWakeAt < 2_500) return
        lastWakeAt = now
        Handler(context.mainLooper).post { onWake(keyword) }
    }
}
