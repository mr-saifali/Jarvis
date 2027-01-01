package com.jarvis.agent.service

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import com.github.csukuangfj.piper.phonemize.piperPhonemizeInitialize
import com.github.csukuangfj.piper.phonemize.piperPhonemizeText
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/**
 * MARCUS — on-device neural male reply voice (Piper VITS via sherpa-onnx).
 *
 * Replaces the poor device TTS voice with two studio-grade int8 neural voices:
 * Pratham (hi_IN, male) for Devanagari/Hindi and Ryan (en_US, male) for Latin/
 * English. Mixed Hinglish is split by script so each run gets its own language
 * phonemizer and model, then the PCM pieces are joined with a short pause.
 *
 * Packs (~21 MB each) are downloaded once on first use from the sherpa-onnx
 * tts-models release and cached in filesDir/marcus-tts; synthesis and espeak-ng
 * phonemization are 100% on-device afterwards, with no API key or cloud call.
 * If the native runtime or download is unavailable, MarcusVoiceEngine falls
 * back to the phone's Android TTS voice.
 */
object MarcusNeuralVoiceEngine {
    private const val TAG = "MarcusNeuralTTS"
    private const val RELEASE_BASE =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models"
    private const val MAX_ENTRY_BYTES = 90_000_000L
    private const val GAP_MS = 160

    data class VoicePack(
        val lang: String,
        val archive: String,
        val modelFile: String,
        val espeakVoice: String,
        val label: String
    )

    data class VoiceSegment(val text: String, val lang: String)

    val PACKS: List<VoicePack> = listOf(
        VoicePack(
            lang = "hi",
            archive = "vits-piper-hi_IN-pratham-medium-int8",
            modelFile = "hi_IN-pratham-medium.onnx",
            espeakVoice = "hi",
            label = "Pratham (Hindi male)"
        ),
        VoicePack(
            lang = "en",
            archive = "vits-piper-en_US-ryan-medium-int8",
            modelFile = "en_US-ryan-medium.onnx",
            espeakVoice = "en-us",
            label = "Ryan (English male)"
        )
    )

    private interface TtsSession {
        fun synthesize(text: String, pack: VoicePack, speed: Float): Pair<FloatArray, Int>?
        fun close()
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "marcus-neural-tts").apply { isDaemon = true }
    }
    private val lock = Any()
    private val generation = AtomicInteger(0)
    private val stopped = AtomicBoolean(false)
    @Volatile private var preparing = false
    @Volatile private var activeTrack: AudioTrack? = null
    private var session: TtsSession? = null

    /** True when both sherpa-onnx and piper-phonemize AAR classes are present. */
    @JvmStatic
    fun isRuntimeAvailable(): Boolean = runCatching {
        Class.forName("com.k2fsa.sherpa.onnx.OfflineTts")
        Class.forName("com.github.csukuangfj.piper.phonemize.PiperPhonemize")
        true
    }.getOrDefault(false)

    fun modelDir(context: Context): File = File(context.filesDir, "marcus-tts")

    fun packDir(context: Context, pack: VoicePack): File = File(modelDir(context), pack.archive)

    fun isPackReady(context: Context, pack: VoicePack): Boolean {
        val dir = packDir(context, pack)
        return File(dir, pack.modelFile).length() > 1_000_000L &&
            File(dir, "tokens.txt").length() > 100L
    }

    fun isReady(context: Context): Boolean = PACKS.all { isPackReady(context, it) }

    fun status(context: Context): String {
        if (!isRuntimeAvailable()) return "Neural voice unavailable — phone TTS chal rahi hai"
        if (isReady(context)) return "Neural male voice ready · Pratham (HI) + Ryan (EN)"
        if (preparing) return "Neural voice download ho raha hai (ek baar, ~42 MB)…"
        return "Neural voice download nahi hua (~42 MB ek baar) — phone TTS fallback"
    }

    /**
     * Romanized Hindi words in Saif's Hinglish → Devanagari, so the Hindi neural
     * model speaks them properly while English/technical words stay with the
     * English model. English words that overlap ("me", "hi") are left alone.
     */
    @JvmStatic
    fun normalizeHinglish(text: String): String {
        val phrases = mapOf(
            "ho gaya" to "हो गया", "ho gayi" to "हो गई", "ho rahe" to "हो रहे",
            "ho raha" to "हो रहा", "ho rahi" to "हो रही", "chal raha" to "चल रहा",
            "chal rahi" to "चल रही", "kar diya" to "कर दिया", "kr diya" to "कर दिया",
            "bhej diya" to "भेज दिया", "bhej do" to "भेज दो", "kar do" to "कर दो",
            "kr do" to "कर दो", "karke" to "करके", "krke" to "करके",
            "batata hoon" to "बताता हूँ", "batata hu" to "बताता हूँ",
            "samajh gaya" to "समझ गया", "samajh aaya" to "समझ आया",
            "band karo" to "बंद करो", "band kr" to "बंद कर", "de do" to "दे दो",
            "le lo" to "ले लो", "ja raha" to "जा रहा", "aa raha" to "आ रहा"
        )
        var out = text
        for ((phrase, devanagari) in phrases) {
            out = out.replace(Regex("\\b$phrase\\b", RegexOption.IGNORE_CASE), devanagari)
        }
        val words = mapOf(
            "haan" to "हाँ", "han" to "हाँ", "sir" to "सर", "ji" to "जी",
            "bss" to "बस", "bas" to "बस", "abhi" to "अभी", "ab" to "अब",
            "aaj" to "आज", "kal" to "कल", "kr" to "कर", "kar" to "कर",
            "krta" to "करता", "karta" to "करता", "krte" to "करते", "karte" to "करते",
            "karo" to "करो", "kare" to "करे", "karen" to "करें", "karna" to "करना",
            "karne" to "करने", "hu" to "हूँ", "hoon" to "हूँ", "hun" to "हूँ",
            "hai" to "है", "hain" to "हैं", "ho" to "हो", "hoga" to "होगा",
            "hogi" to "होगी", "hua" to "हुआ", "hui" to "हुई", "gaya" to "गया",
            "gayi" to "गई", "gaye" to "गए", "raha" to "रहा", "rahi" to "रही",
            "rahe" to "रहे", "rahega" to "रहेगा", "aur" to "और", "or" to "और",
            "ka" to "का", "ki" to "की", "ke" to "के", "ko" to "को",
            "mein" to "में", "se" to "से", "pe" to "पे", "par" to "पर",
            "liye" to "लिए", "liya" to "लिया", "diya" to "दिया", "di" to "दी",
            "de" to "दे", "dena" to "देना", "bhej" to "भेज", "bheja" to "भेजा",
            "batao" to "बताओ", "bata" to "बता", "batata" to "बताता", "bataunga" to "बताऊँगा",
            "samajh" to "समझ", "chalo" to "चलो", "chalao" to "चलाओ", "chal" to "चल",
            "chala" to "चला", "chahiye" to "चाहिए", "chaiye" to "चाहिए",
            "thik" to "ठीक", "theek" to "ठीक", "nahi" to "नहीं", "nah" to "नहीं",
            "kuch" to "कुछ", "sab" to "सब", "sabhi" to "सभी", "kya" to "क्या",
            "kyu" to "क्यों", "kyun" to "क्यों", "kaise" to "कैसे", "kahan" to "कहाँ",
            "kab" to "कब", "kitna" to "कितना", "kitne" to "कितने", "kaun" to "कौन",
            "kon" to "कौन", "apna" to "अपना", "apne" to "अपने", "tum" to "तुम",
            "tumhare" to "तुम्हारे", "tumhara" to "तुम्हारा", "mere" to "मेरे",
            "mera" to "मेरा", "meri" to "मेरी", "mujhe" to "मुझे", "aap" to "आप",
            "aapka" to "आपका", "aapke" to "आपके", "ye" to "ये", "yeh" to "यह",
            "wo" to "वो", "woh" to "वह", "yahan" to "यहाँ", "wahan" to "वहाँ",
            "idhar" to "इधर", "udhar" to "उधर", "phir" to "फिर", "fir" to "फिर",
            "bhi" to "भी", "tak" to "तक", "jao" to "जाओ", "jata" to "जाता",
            "aaya" to "आया", "aayi" to "आई", "sakta" to "सकता", "sakti" to "सकती",
            "sakte" to "सकते", "padho" to "पढ़ो", "likho" to "लिखो", "khol" to "खोल",
            "kholo" to "खोलो", "band" to "बंद", "gaana" to "गाना", "gana" to "गाना",
            "gaane" to "गाने", "kaam" to "काम", "paisa" to "पैसा", "paise" to "पैसे",
            "javab" to "जवाब", "jawab" to "जवाब", "sawaal" to "सवाल", "bulao" to "बुलाओ",
            "milo" to "मिलो", "mila" to "मिला", "ghar" to "घर"
        )
        return out.replace(Regex("[A-Za-z]+")) { match ->
            words[match.value.lowercase()] ?: match.value
        }
    }

    /** Splits Hinglish by script so Hindi and English are each phonemized properly. */
    @JvmStatic
    fun splitForSpeech(text: String): List<VoiceSegment> {
        val out = ArrayList<VoiceSegment>()
        val buf = StringBuilder()
        var lang: String? = null
        fun flush() {
            val value = buf.toString().trim()
            if (value.isNotEmpty() && lang != null) out.add(VoiceSegment(value, lang!!))
            buf.clear()
        }
        for (ch in text) {
            val isDevanagari = Character.UnicodeBlock.of(ch) == Character.UnicodeBlock.DEVANAGARI
            val isWord = isDevanagari || ch.isLetterOrDigit()
            if (!isWord) {
                if (lang != null) buf.append(ch)
                continue
            }
            val nextLang = if (isDevanagari) "hi" else "en"
            if (lang != nextLang) {
                flush()
                lang = nextLang
            }
            if (buf.isNotEmpty() && !buf.endsWith(' ') && !buf.endsWith(',')) buf.append(' ')
            buf.append(ch)
        }
        flush()
        return out
    }

    /** Downloads both neural voice packs once; safe to call repeatedly. */
    fun ensureReady(context: Context): Boolean {
        if (!isRuntimeAvailable()) return false
        if (isReady(context)) return true
        synchronized(lock) {
            if (isReady(context)) return true
            if (preparing) return false
            preparing = true
        }
        try {
            for (pack in PACKS) {
                if (!isPackReady(context, pack)) downloadPack(context, pack)
            }
            return isReady(context)
        } catch (e: Exception) {
            Log.w(TAG, "Voice pack download failed: ${e.message}")
            return false
        } finally {
            synchronized(lock) { preparing = false }
        }
    }

    private fun downloadPack(context: Context, pack: VoicePack) {
        val finalDir = packDir(context, pack)
        val tmpDir = File(modelDir(context), "${pack.archive}.tmp")
        if (tmpDir.exists()) runCatching { tmpDir.deleteRecursively() }
        check(tmpDir.mkdirs()) { "Cannot create voice temp directory" }
        val url = "$RELEASE_BASE/${pack.archive}.tar.bz2"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        conn.connect()
        check(conn.responseCode == 200) { "HTTP ${conn.responseCode} for $url" }
        var foundModel = false
        var foundTokens = false
        BufferedInputStream(conn.inputStream).use { raw ->
            BZip2CompressorInputStream(raw).use { bz ->
                TarArchiveInputStream(bz).use { tar ->
                    var entry = tar.nextTarEntry
                    while (entry != null) {
                        if (entry.isFile) {
                            val name = File(entry.name).name
                            if (name == pack.modelFile || name == "tokens.txt") {
                                val dest = File(tmpDir, name)
                                var written = 0L
                                FileOutputStream(dest).use { out ->
                                    val buf = ByteArray(16 * 1024)
                                    while (true) {
                                        val n = tar.read(buf)
                                        if (n < 0) break
                                        written += n
                                        check(written <= MAX_ENTRY_BYTES) { "Voice file too large" }
                                        out.write(buf, 0, n)
                                    }
                                }
                                if (name == pack.modelFile) foundModel = written > 1_000_000L
                                else foundTokens = written > 100L
                            }
                        }
                        entry = tar.nextTarEntry
                    }
                }
            }
        }
        check(foundModel && foundTokens) { "Incomplete voice archive: ${pack.archive}" }
        synchronized(lock) {
            if (finalDir.exists()) runCatching { finalDir.deleteRecursively() }
            check(tmpDir.renameTo(finalDir)) { "Voice pack rename failed" }
        }
    }

    private fun ensureSession(context: Context): TtsSession? {
        synchronized(lock) {
            session?.let { return it }
            if (!isRuntimeAvailable() || !isReady(context)) return null
            val created = runCatching { SherpaSession.create(modelDir(context)) }.getOrElse {
                Log.w(TAG, "Neural TTS init failed: ${it.message}")
                return null
            }
            session = created
            return created
        }
    }

    /**
     * Queues neural synthesis + playback on a background thread.
     * Returns false when the native runtime is missing (caller uses phone TTS);
     * [onFinished] receives true only when neural audio actually played.
     */
    fun speak(
        context: Context,
        text: String,
        speed: Float,
        onFinished: (Boolean) -> Unit
    ): Boolean {
        if (!isRuntimeAvailable()) return false
        val segments = splitForSpeech(normalizeHinglish(text))
        if (segments.isEmpty()) return false
        val appContext = context.applicationContext
        executor.execute {
            val myGen = generation.incrementAndGet()
            stopped.set(false)
            val played = runCatching {
                if (!ensureReady(appContext)) {
                    false
                } else {
                    val engine = ensureSession(appContext)
                        ?: return@runCatching false
                    val chunks = ArrayList<Pair<FloatArray, Int>>()
                    for (segment in segments) {
                        if (myGen != generation.get() || stopped.get()) return@runCatching false
                        val audio = engine.synthesize(segment.text, segment.lang, speed)
                            ?: return@runCatching false
                        if (chunks.isNotEmpty()) {
                            val gap = FloatArray((audio.second * GAP_MS) / 1000)
                            chunks.add(gap to audio.second)
                        }
                        chunks.add(audio)
                    }
                    playChunks(chunks, myGen)
                }
            }.getOrElse {
                Log.w(TAG, "Neural speech failed: ${it.message}")
                false
            }
            onFinished(played && myGen == generation.get() && !stopped.get())
        }
        return true
    }

    /** Cancels queued synthesis and any in-flight playback immediately. */
    fun stop() {
        generation.incrementAndGet()
        stopped.set(true)
        runCatching { activeTrack?.stop() }
    }

    fun shutdown() {
        stop()
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
        }
    }

    private fun playChunks(chunks: List<Pair<FloatArray, Int>>, myGen: Int): Boolean {
        val sampleRate = chunks.firstOrNull()?.second ?: return false
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false
        val track = AudioTrack(
            AudioManager.STREAM_MUSIC,
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            max(minBuf, 4096),
            AudioTrack.MODE_STREAM
        )
        activeTrack = track
        return try {
            track.play()
            for ((samples, rate) in chunks) {
                if (myGen != generation.get() || stopped.get()) return false
                if (rate != sampleRate) continue
                var offset = 0
                while (offset < samples.size) {
                    if (myGen != generation.get() || stopped.get()) return false
                    val len = min(4096, samples.size - offset)
                    val pcm = ShortArray(len)
                    for (i in 0 until len) {
                        val v = samples[offset + i].coerceIn(-1f, 1f)
                        pcm[i] = (v * 32767f).toInt().toShort()
                    }
                    if (track.write(pcm, 0, len) <= 0) return false
                    offset += len
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack playback failed: ${e.message}")
            false
        } finally {
            runCatching { track.stop() }
            track.release()
            if (activeTrack === track) activeTrack = null
        }
    }

    /** Real sherpa-onnx + piper-phonemize session; loaded only on Android. */
    private class SherpaSession(
        private val engines: Map<String, OfflineTts>,
        private val packs: Map<String, VoicePack>
    ) : TtsSession {
        companion object {
            private var phonemizeInitialized = false

            fun create(dir: File): SherpaSession {
                if (!phonemizeInitialized) {
                    // piperPhonemizeInitialize extracts espeak-ng-data into
                    // <dataDir>/espeak-ng-data, so pass filesDir (parent of marcus-tts).
                    piperPhonemizeInitialize((dir.parentFile ?: dir).absolutePath)
                    phonemizeInitialized = true
                }
                val engines = HashMap<String, OfflineTts>()
                val packs = HashMap<String, VoicePack>()
                try {
                    for (pack in MarcusNeuralVoiceEngine.PACKS) {
                        val packDir = File(dir, pack.archive)
                        val vits = OfflineTtsVitsModelConfig.builder()
                            .setModel(File(packDir, pack.modelFile).absolutePath)
                            .setTokens(File(packDir, "tokens.txt").absolutePath)
                            .build()
                        val model = OfflineTtsModelConfig.builder()
                            .setVits(vits)
                            .setNumThreads(2)
                            .build()
                        val config = OfflineTtsConfig.builder().setModel(model).build()
                        engines[pack.lang] = OfflineTts(config)
                        packs[pack.lang] = pack
                    }
                } catch (e: Throwable) {
                    engines.values.forEach { runCatching { it.release() } }
                    throw e
                }
                return SherpaSession(engines, packs)
            }
        }

        override fun synthesize(text: String, lang: String, speed: Float): Pair<FloatArray, Int>? {
            val engine = engines[lang] ?: return null
            val pack = packs[lang] ?: return null
            val result = piperPhonemizeText(text, pack.espeakVoice) ?: return null
            return try {
                val codepoints = Array(result.numSentences) { i -> result.getPhonemes(i) }
                if (codepoints.isEmpty() || codepoints.all { it.isEmpty() }) return null
                val config = GenerationConfig().apply {
                    setSid(0)
                    setSpeed(speed)
                    setPhonemeCodepoints(codepoints)
                }
                val audio = engine.generateWithConfig("", config)
                if (audio.samples.isEmpty()) null else audio.samples to audio.sampleRate
            } finally {
                result.close()
            }
        }

        override fun close() {
            engines.values.forEach { runCatching { it.release() } }
        }
    }
}
