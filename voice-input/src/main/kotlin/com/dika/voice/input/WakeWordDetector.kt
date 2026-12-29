package com.dika.voice.input

import android.content.res.AssetManager
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/**
 * The bundled keyword spotter: the always-on half of the wake path.
 *
 * The spotter files are fetched into the APK at build time (the `download<Variant>KwsAssets` task
 * unpacks them from the `sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20` archive), so a fresh install
 * wakes with no runtime download and works on a head unit that has no network — the reason to run our
 * own wake word at all. Upstream ships the encoder and joiner quantized to int8 but the decoder only
 * in fp32 ("the decoder does not benefit much from quantization"), so DECODER points at the fp32 file.
 */
object KwsAssets {
    const val DIR = "kws"
    private const val TAG = "WakeWord"

    /** `filesDir` subdirectory holding [FILES] as plain files; see [stage]. */
    const val STAGED_DIR = "kws-models"
    private const val STEM_INT8 = "epoch-13-avg-2-chunk-16-left-64.int8.onnx"
    private const val STEM_FP32 = "epoch-13-avg-2-chunk-16-left-64.onnx"

    val ENCODER: String = "$DIR/encoder-$STEM_INT8"
    val DECODER: String = "$DIR/decoder-$STEM_FP32"
    val JOINER: String = "$DIR/joiner-$STEM_INT8"
    val TOKENS: String = "$DIR/tokens.txt"

    /** Everything the spotter opens, as asset paths. */
    val FILES: List<String> = listOf(ENCODER, DECODER, JOINER, TOKENS)

    /** True when every file the spotter needs is actually in the APK. */
    fun isPresent(assets: AssetManager): Boolean = FILES.all { runCatching { assets.open(it).close() }.isSuccess }

    /**
     * Copies [FILES] into [dir] and returns it, or null when any of them could not be staged.
     *
     * Because the wake loop must survive a refusal, the spotter is built from these copies rather than
     * from the AssetManager: sherpa's asset wrapper answers a config it does not like by returning a null
     * pointer instead of throwing (the JNI wrapper logs on its own `sherpa-onnx` tag and returns), and the
     * next native call dereferences that pointer — the process ends with no Java stack and no tombstone.
     * The Song Pro round of 2026-12-23 shows that shape: three starts in a row ended 1.5-2 s after
     * "spotter build start", with no Java stack, no tombstone line in the recorded log and no
     * "wake: start failed" either, because nothing on the JVM side ever came back.
     * ASR and TTS have always loaded by absolute path and never had that failure mode, so the wake path
     * now does the same; staging 5.4 MB once per install is what makes it possible.
     */
    fun stage(assets: AssetManager, dir: File): File? = runCatching {
        dir.mkdirs()
        FILES.forEach { path ->
            val name = path.substringAfterLast('/')
            val target = File(dir, name)
            // Uncompressed in the APK (noCompress in app/build.gradle.kts), so available() is the length.
            val expected = runCatching { assets.open(path).use { it.available().toLong() } }.getOrDefault(-1L)
            if (target.isFile && target.length() > 0L && (expected < 0L || target.length() == expected)) return@forEach
            val tmp = File(dir, "$name.part")
            assets.open(path).use { input -> tmp.outputStream().use { output -> input.copyTo(output) } }
            check(tmp.length() > 0L) { "$name staged empty" }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
        dir
    }.getOrElse { e ->
        Log.w(TAG, "wake: could not stage $DIR for the spotter: ${e.javaClass.simpleName}")
        null
    }

    /**
     * The model's vocabulary: 263 tokens, none of them a Han character. [WakeWords.spellable] checks a
     * phrase against this instead of against the tables that generated it, so a mistake in either the
     * generated `assets/wake/` data or the hand-written presets costs a refused phrase, not the process.
     */
    fun loadTokens(assets: AssetManager): Set<String> = runCatching {
        parseTokens(assets.open(TOKENS).bufferedReader().use { it.readText() })
    }.getOrDefault(emptySet())

    /** What [stage] left in [dir], one short field for reports: `files=4/4 bytes=...`, or `none`. */
    fun stagedSummary(dir: File?): String {
        if (dir == null || !dir.isDirectory) return "none"
        val files = FILES.map { File(dir, it.substringAfterLast('/')) }
        val present = files.count { it.isFile && it.length() > 0L }
        return "files=$present/${FILES.size} bytes=${files.sumOf { it.length() }}"
    }

    /** `tokens.txt` is one token per line, the id after a space; the order is the model's own. */
    fun parseTokens(text: String): Set<String> =
        text.lineSequence().mapNotNull { it.trim().split(' ').firstOrNull() }.filter(String::isNotBlank).toSet()

    /**
     * The keywords file for [word], rewritten only when the choice changed. It is a file on disk and
     * not an asset because the phrase is the driver's choice, and the spotter reads this path with
     * a plain file read.
     */
    fun writeKeywords(dir: File, word: WakeWord): File {
        dir.mkdirs()
        val file = File(dir, "keywords-${word.id.filter { it.isLetterOrDigit() || it == '-' }}.txt")
        val text = WakeWords.keywordsFile(word)
        if (!file.isFile || file.readText() != text) file.writeText(text)
        return file
    }
}

/**
 * Feeds microphone frames to the keyword spotter and reports a wake only on a decision to trust.
 *
 * Three gates, all in [accept]: the decode must name the phrase we asked for, hits must be at least
 * [cooldownMs] apart (one call of «嗨迪卡» decodes to the keyword several times in a row), and a hit
 * while the agent's own voice is on the speakers is dropped — hearing our own wake phrase back would
 * restart the session that just started. The spotter is not thread safe: one owner (the wake loop)
 * calls [start], [feed] and [release].
 */
class WakeWordDetector @Suppress("LongParameterList") constructor( // tuning seams the wake loop and tests set
    private val assets: AssetManager?,
    // The directory [KwsAssets.stage] produced; non-null builds the spotter from those paths, the way ASR
    // and TTS do, instead of through the AssetManager route every wake death in the field has sat on.
    private val stagedDir: File? = null,
    private val keywordsPath: String,
    private val word: WakeWord,
    private val threshold: Float = WakeWords.DEFAULT_THRESHOLD,
    private val bonusScore: Float = WakeWords.DEFAULT_SCORE,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var lastHitAt = 0L
    private var suppressedUntil = 0L

    /** Wakes the loop reported, and decodes its gates threw away — both for the dump. */
    var wakeCount = 0
        private set
    var blockedCount = 0
        private set

    /** Builds the spotter. False on any failure: the caller then keeps the key and PTT paths only. */
    fun start(): Boolean {
        if (spotter != null) return true
        return runCatching {
            // A staged directory means file mode: pass no AssetManager at all, which is what the Kotlin
            // wrapper reads as "load these paths from disk" — the route ASR and TTS use on every car.
            val spot = KeywordSpotter(assets.takeIf { stagedDir == null }, config())
            // The boundary between the model load and the stream. Neither wrapper reports a refusal as a
            // throwable (the JNI side logs on its own tag and returns a null pointer, and the next call
            // dereferences it), so a field log that carries this line but not "started" says the stream
            // refused, and a log that stops above it says the model load did.
            Log.i(TAG, "wake: spotter ctor returned phrase=${word.id} mode=${mode()}")
            // No argument: the stream takes its keywords from the file in the config, which carries
            // the per-phrase score and threshold. Passing the phrase here would drop those.
            stream = spot.createStream()
            spotter = spot
            Log.i(TAG, "wake: started phrase=${word.id} threshold=$threshold")
            true
        }.getOrElse { e ->
            Log.w(TAG, "wake: start failed: ${e.javaClass.simpleName} mode=${mode()}")
            release()
            false
        }
    }

    /** One mic frame (16 kHz mono, PCM-16). True when this frame completed a wake we act on. */
    fun feed(pcm: ShortArray): Boolean {
        val spot = spotter ?: return false
        val current = stream ?: return false
        val now = clock()
        current.acceptWaveform(toFloats(pcm), SAMPLE_RATE)
        var woke = false
        while (spot.isReady(current)) {
            spot.decode(current)
            val keyword = spot.getResult(current).keyword
            if (accept(keyword, word.display, now, lastHitAt, suppressedUntil, cooldownMs)) {
                lastHitAt = now
                wakeCount++
                woke = true
                Log.i(TAG, "wake: hit '$keyword' blocked=$blockedCount")
            } else if (keyword.isNotBlank()) {
                blockedCount++
            }
            // Reset after every decode, accepted or not: without it the same utterance keeps
            // decoding and only inflates blockedCount.
            spot.reset(current)
        }
        return woke
    }

    /** Drops every hit until [untilMs]: call it while the agent itself is speaking. */
    fun suppressUntil(untilMs: Long) {
        suppressedUntil = maxOf(suppressedUntil, untilMs)
    }

    fun release() {
        runCatching { stream?.release() }
        runCatching { spotter?.release() }
        stream = null
        spotter = null
    }

    private fun config() = KeywordSpotterConfig(
        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = FEATURE_DIM),
        modelConfig = onlineModelConfig(),
        keywordsFile = keywordsPath,
        keywordsScore = bonusScore,
        keywordsThreshold = threshold,
        numTrailingBlanks = TRAILING_BLANKS,
    )

    /**
     * The transducer config for the shipped KWS model. [OnlineModelConfig.modelType] is deliberately
     * left empty (the default): the 2025-12-20 archive records its own `model_type=zipformer2`
     * metadata and upstream's kws invocation for this model prints `model_type=""`. Hard-coding
     * `zipformer` selects sherpa-onnx's v1 loader, which looks for `attention_dims` in the metadata,
     * logs `'attention_dims' does not exist in the metadata` and ends the process inside the native
     * constructor (2026-12 field, all eight owner cars). Do not pin a model type here.
     */
    internal fun onlineModelConfig() = OnlineModelConfig(
        transducer = OnlineTransducerModelConfig(
            encoder = model(KwsAssets.ENCODER),
            decoder = model(KwsAssets.DECODER),
            joiner = model(KwsAssets.JOINER),
        ),
        tokens = model(KwsAssets.TOKENS),
        numThreads = NUM_THREADS,
        provider = "cpu",
    )

    /** Asset paths in the asset route, absolute paths once the files are staged; the spotter reads the
     *  one that matches how it is constructed. */
    private fun model(assetPath: String): String =
        stagedDir?.let { File(it, assetPath.substringAfterLast('/')).path } ?: assetPath

    private fun mode(): String = if (stagedDir != null) "file" else "asset"

    private fun toFloats(pcm: ShortArray): FloatArray = FloatArray(pcm.size) { i -> pcm[i] / SHORT_SCALE }

    companion object {
        private const val TAG = "WakeWord"
        private const val SAMPLE_RATE = 16_000
        private const val FEATURE_DIM = 80

        /** One core: this loop runs the whole ignition, it must not compete with ASR and TTS. */
        private const val NUM_THREADS = 1
        private const val TRAILING_BLANKS = 1
        private const val SHORT_SCALE = 32768.0f

        /** One utterance decodes repeatedly; a second wake this soon after a hit is the same call. */
        const val DEFAULT_COOLDOWN_MS = 1_500L

        /**
         * True when a decode of [keyword] at [now] wakes the agent: it names [expected], [lastHitAt]
         * and [suppressedUntil] both let it through. Pure — the whole gate is testable without a
         * model or a microphone.
         */
        @Suppress("LongParameterList") // the gate's whole state, passed in so it stays pure
        internal fun accept(
            keyword: String,
            expected: String,
            now: Long,
            lastHitAt: Long,
            suppressedUntil: Long,
            cooldownMs: Long,
        ): Boolean = keyword.trim() == expected &&
            now >= suppressedUntil &&
            now - lastHitAt >= cooldownMs
    }
}
