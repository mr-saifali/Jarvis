package com.jarvis.agent.service

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import kotlin.math.max

/**
 * MARCUS — on-device speech-to-text using Telegram's TinyASR (Apache-2.0).
 *
 * TinyASR is ~32 MB per language pack, CPU-only, with streaming + full-context
 * second pass and punctuation. For Saif's Hindi/Hinglish voice we ship the
 * hi-mr-ur pack (Hindi, Marathi, Urdu), downloaded once on first use (~34 MB
 * total with Silero VAD) and cached in app filesDir; after that it is offline.
 *
 * The native libraries (libtinyasr.so + libtinyasr_jni.so, arm64-v8a) are built
 * by scripts/build-tinyasr-android.sh in CI and never committed. When they or
 * the model download are unavailable, callers keep the system RecognizerIntent
 * path — voice input never hard-fails because of TinyASR.
 */
object TinyAsrEngine {
    private const val TAG = "TinyAsr"
    private const val BASE_URL = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models"
    private const val ASR_FILE = "hi-mr-ur.tzf"       // 31.8 MB gzipped
    private const val VAD_FILE = "silero_vad.onnx"    // 1.94 MB gzipped
    private const val SAMPLE_RATE = 16_000
    private const val MAX_RECORD_MS = 12_000
    private const val SILENCE_MS = 1_300L
    private const val SILENCE_PEAK = 0.012

    private var nativeReady = false

    init {
        runCatching {
            System.loadLibrary("tinyasr")
            System.loadLibrary("tinyasr_jni")
            nativeReady = nativeAvailable()
        }.onFailure {
            nativeReady = false
            Log.i(TAG, "TinyASR native library unavailable, using system speech: ${it.message}")
        }
    }

    @JvmStatic external fun nativeAvailable(): Boolean
    private external fun nativeLoad(asrPath: String, vadPath: String): String
    private external fun nativeTranscribe(lang: String, pcm: FloatArray): String
    private external fun nativeRelease()

    fun isNativeReady(): Boolean = nativeReady

    fun modelDir(context: Context): File = File(context.filesDir, "tinyasr")

    fun isModelReady(context: Context): Boolean {
        val dir = modelDir(context)
        return File(dir, ASR_FILE).length() > 1_000_000L &&
            File(dir, VAD_FILE).length() > 100_000L
    }

    /** Downloads and decompresses the packs once; returns true when files are valid. */
    fun ensureModel(context: Context): Boolean {
        if (!nativeReady) return false
        if (isModelReady(context)) return true
        val dir = modelDir(context)
        if (!dir.exists() && !dir.mkdirs()) return false
        return runCatching {
            downloadGunzip("$BASE_URL/$ASR_FILE.gz", File(dir, ASR_FILE), 60_000_000L)
            downloadGunzip("$BASE_URL/$VAD_FILE.gz", File(dir, VAD_FILE), 10_000_000L)
            isModelReady(context)
        }.getOrElse {
            Log.w(TAG, "TinyASR model download failed: ${it.message}")
            false
        }
    }

    private fun downloadGunzip(url: String, dest: File, maxBytes: Long) {
        if (dest.exists() && dest.length() > 100_000L) return
        val tmp = File(dest.parentFile, "${dest.name}.tmp")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.connect()
        check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
        var written = 0L
        BufferedInputStream(conn.inputStream).use { input ->
            GZIPInputStream(input).use { gz ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = gz.read(buf)
                        if (n < 0) break
                        written += n
                        check(written <= maxBytes) { "Model exceeds size limit" }
                        out.write(buf, 0, n)
                    }
                }
            }
        }
        check(tmp.renameTo(dest) || (dest.exists() && tmp.delete())) { "Model rename failed" }
    }

    /** Converts 16-bit signed PCM from AudioRecord to TinyASR's float [-1, 1] input. */
    @JvmStatic
    fun pcm16ToFloat(shorts: ShortArray): FloatArray {
        val out = FloatArray(shorts.size)
        for (i in shorts.indices) out[i] = shorts[i].toFloat() / 32768f
        return out
    }

    /** Joins TinyASR's JSON piece arrays into one readable transcript. */
    @JvmStatic
    fun parsePieces(json: String): String {
        if (json.isBlank()) return ""
        val outer = JSONArray(json)
        val sb = StringBuilder()
        for (i in 0 until outer.length()) {
            val pieces = outer.optJSONArray(i) ?: continue
            for (j in 0 until pieces.length()) {
                val text = pieces.optJSONObject(j)?.optString("text", "") ?: ""
                if (text.isNotBlank()) {
                    if (sb.isNotEmpty() && !sb.endsWith(" ") && !text.startsWith(" ")) sb.append(' ')
                    sb.append(text.trim())
                }
            }
        }
        return sb.toString().trim()
    }

    /** Records until silence or MAX_RECORD_MS, then transcribes on-device. */
    fun recordAndTranscribe(context: Context, lang: String = "hi"): Result<String> {
        if (!nativeReady || !ensureModel(context)) {
            return Result.failure(IllegalStateException("TinyASR not ready"))
        }
        val dir = modelDir(context)
        val loadErr = nativeLoad(File(dir, ASR_FILE).absolutePath, File(dir, VAD_FILE).absolutePath)
        if (loadErr.isNotEmpty()) return Result.failure(IllegalStateException(loadErr))

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return Result.failure(IllegalStateException("AudioRecord unavailable"))
        val bufferSize = max(minBuf, SAMPLE_RATE / 10 * 2)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )
        return runCatching {
            record.startRecording()
            val samples = ArrayList<Short>(SAMPLE_RATE * 4)
            val chunk = ShortArray(bufferSize / 2)
            val start = System.currentTimeMillis()
            var lastVoice = start
            while (System.currentTimeMillis() - start < MAX_RECORD_MS) {
                val read = record.read(chunk, 0, chunk.size)
                if (read <= 0) break
                var peak = 0.0
                for (i in 0 until read) {
                    val s = chunk[i]
                    samples.add(s)
                    peak = max(peak, kotlin.math.abs(s.toDouble()) / 32768.0)
                }
                val now = System.currentTimeMillis()
                if (peak >= SILENCE_PEAK) lastVoice = now
                else if (samples.size > SAMPLE_RATE / 2 && now - lastVoice >= SILENCE_MS) break
            }
            record.stop()
            if (samples.size < SAMPLE_RATE / 3) {
                return@runCatching ""
            }
            val pcm = pcm16ToFloat(samples.toShortArray())
            val json = nativeTranscribe(lang, pcm)
            parsePieces(json)
        }.also {
            runCatching { record.stop() }
            record.release()
        }
    }

    fun release() = runCatching { nativeRelease() }
}
