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
    private const val STEM_INT8 = "epoch-13-avg-2-chunk-16-left-64.int8.onnx"
    private const val STEM_FP32 = "epoch-13-avg-2-chunk-16-left-64.onnx"

    val ENCODER: String = "$DIR/encoder-$STEM_INT8"
    val DECODER: String = "$DIR/decoder-$STEM_FP32"
    val JOINER: String = "$DIR/joiner-$STEM_INT8"
    val TOKENS: String = "$DIR/tokens.txt"

    /** True when every file the spotter needs is actually in the APK. */
    fun isPresent(assets: AssetManager): Boolean =
        listOf(ENCODER, DECODER, JOINER, TOKENS).all { runCatching { assets.open(it).close() }.isSuccess }

    /**
     * The model's vocabulary: 263 tokens, none of them a Han character. [WakeWords.spellable] checks a
     * phrase against this instead of against the tables that generated it, so a mistake in either the
     * generated `assets/wake/` data or the hand-written presets costs a refused phrase, not the process.
     */
    fun loadTokens(assets: AssetManager): Set<String> = runCatching {
        parseTokens(assets.open(TOKENS).bufferedReader().use { it.readText() })
    }.getOrDefault(emptySet())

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
    private val assets: AssetManager,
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
            val spot = KeywordSpotter(assets, config())
            // No argument: the stream takes its keywords from the file in the config, which carries
            // the per-phrase score and threshold. Passing the phrase here would drop those.
            stream = spot.createStream()
            spotter = spot
            Log.i(TAG, "wake: started phrase=${word.id} threshold=$threshold")
            true
        }.getOrElse { e ->
            Log.w(TAG, "wake: start failed: ${e.javaClass.simpleName}")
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
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = KwsAssets.ENCODER,
                decoder = KwsAssets.DECODER,
                joiner = KwsAssets.JOINER,
            ),
            tokens = KwsAssets.TOKENS,
            numThreads = NUM_THREADS,
            provider = "cpu",
            modelType = "zipformer",
        ),
        keywordsFile = keywordsPath,
        keywordsScore = bonusScore,
        keywordsThreshold = threshold,
        numTrailingBlanks = TRAILING_BLANKS,
    )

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
