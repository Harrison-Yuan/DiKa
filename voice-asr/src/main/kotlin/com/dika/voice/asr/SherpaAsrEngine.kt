package com.dika.voice.asr

import android.util.Log
import com.dika.voice.input.CommandEndpointer
import com.dika.voice.input.NoiseEndpointer
import com.dika.voice.input.SpeechPreRoll
import com.dika.voice.models.ModelLoadGuard
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Isolates all sherpa-onnx JNI recognizer access behind primitive-only signatures so unit
 *  tests never load com.k2fsa.sherpa.onnx.* (its companion init calls System.loadLibrary and
 *  crashes the JVM, same reason SherpaTtsEngine isolates OfflineTts). */
interface RecognizerHandle {
    /** Runs one CTC decode pass over a full utterance and returns the transcript ("" if none). */
    fun decode(samples: FloatArray): String
    fun close()
}

/** Isolates all sherpa-onnx JNI VAD access behind primitive-only signatures. */
interface VadHandle {
    fun acceptWaveform(samples: FloatArray)
    fun isSpeechDetected(): Boolean
    fun empty(): Boolean
    /** Oldest queued speech segment's samples; caller must pop() after consuming it. */
    fun front(): FloatArray
    fun frontWithStart(): Pair<Long, FloatArray> = 0L to front()
    fun pop()
    /** Ends the speech segment in progress now, as if silence had followed (road noise, see
     *  NoiseEndpointer). Default no-op so test fakes need not implement it. */
    fun flush() {}
    /** Clears lingering triggered state and resets the native sample index to 0 after [flush].
     *  Default no-op so test fakes need not implement it. */
    fun reset() {}
    fun close()
}

// Minimum Kaldi fbank window: 25 ms at 16 kHz. Shorter inputs produce an empty feature tensor in JNI.
private const val MIN_FBANK_SAMPLES = 400

private const val DEFAULT_LANGUAGE = "zh"

/**
 * Which model families read the assistant language out of the request: Whisper serves ten languages
 * from one archive and SenseVoice five from one, so both must be rebuilt when the language changes.
 * The bilingual Paraformer takes no language at all, and rebuilding it would cost a model load for
 * nothing.
 */
internal fun languageSensitive(kind: AsrModelKind): Boolean =
    kind == AsrModelKind.WHISPER || kind == AsrModelKind.SENSE_VOICE

/**
 * SenseVoice's request language for the assistant's [code].
 *
 * Mandarin is the model's own default, and the library's docs read "leave it empty to use auto" — but
 * leaving it at "zh" was the bug: this archive is also the upgrade target for the English interface
 * ([AsrModelSpec.upgradeForLanguage]), so an English driver got his speech decoded on the Mandarin
 * branch. Anything the archive does not speak ('' lets the model decide, which is what the library
 * recommends for an unset language.
 */
internal fun senseVoiceLanguage(code: String): String = if (code == "zh" || code == "en") code else ""

private class RealRecognizerHandle(
    private val modelManager: AsrModelManager,
    private val language: () -> String = { "zh" },
    private val threads: Int = SherpaAsrEngine.RECOGNIZER_THREADS,
) : RecognizerHandle {
    // A model that reads the language out of the request has to be rebuilt when it changes; the
    // language-free ones (paraformer zh+en) never do, and rebuilding them would only cost a load.
    private var activeLanguage: String =
        if (languageSensitive(modelManager.modelKind())) language() else DEFAULT_LANGUAGE
    private var recognizer: OfflineRecognizer = build(activeLanguage)

    private fun build(lang: String): OfflineRecognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SherpaAsrEngine.SAMPLE_RATE, featureDim = 80),
            modelConfig = when (modelManager.modelKind()) {
                // Inverse text normalization is what makes the offline command table usable in
                // Chinese: the transcript of «二十二度» comes out as "22 度" instead of 二十二度.
                AsrModelKind.SENSE_VOICE -> OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = modelManager.modelPath(),
                        // The archive is zh/en/ja/ko/yue and the assistant's own language is the only
                        // thing that says which: forcing "zh" here decoded English speech with the
                        // Mandarin branch on every install that had upgraded to SenseVoice.
                        language = senseVoiceLanguage(lang),
                        useInverseTextNormalization = true,
                    ),
                    tokens = modelManager.tokensPath(),
                    numThreads = threads,
                    provider = "cpu",
                )
                AsrModelKind.PARAFORMER -> OfflineModelConfig(
                    paraformer = OfflineParaformerModelConfig(model = modelManager.modelPath()),
                    tokens = modelManager.tokensPath(),
                    numThreads = threads,
                    provider = "cpu",
                )
                AsrModelKind.WHISPER -> OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = modelManager.modelPath(),
                        decoder = modelManager.decoderPath(),
                        language = lang,
                        task = "transcribe",
                    ),
                    tokens = modelManager.tokensPath(),
                    numThreads = threads,
                    provider = "cpu",
                )
            },
            decodingMethod = "greedy_search",
        ),
    )

    /** Archives that take the language in the request: one Whisper archive serves ten languages,
     *  and SenseVoice covers five of them with a branch per language. The cached engine is keyed by
     *  model spec, not by language, so both have to be rebuilt when the assistant language changes. */
    private fun ensureLanguage() {
        if (!languageSensitive(modelManager.modelKind())) return
        val want = language()
        if (want == activeLanguage) return
        runCatching { recognizer.release() }
        activeLanguage = want
        recognizer = build(want)
    }

    @Synchronized
    override fun decode(samples: FloatArray): String {
        if (samples.size < MIN_FBANK_SAMPLES) return ""
        ensureLanguage()
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, SherpaAsrEngine.SAMPLE_RATE)
            recognizer.decode(stream)
            recognizer.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    @Synchronized
    override fun close() = recognizer.release()
}

private class RealVadHandle(modelManager: AsrModelManager) : VadHandle {
    // Trade-off: minSilenceDuration=0.8s finalizes an utterance ~0.55s later than the sherpa-onnx
    // default (0.25s), a deliberate cost to stop mid-sentence splits (field defect APK 335).
    private val vad = Vad(
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = modelManager.vadPath(),
                threshold = SherpaAsrEngine.VAD_THRESHOLD,
                minSilenceDuration = SherpaAsrEngine.VAD_MIN_SILENCE_SEC,
                minSpeechDuration = SherpaAsrEngine.VAD_MIN_SPEECH_SEC,
                maxSpeechDuration = SherpaAsrEngine.VAD_MAX_SPEECH_SEC,
            ),
            sampleRate = SherpaAsrEngine.SAMPLE_RATE,
        ),
    )

    override fun acceptWaveform(samples: FloatArray) = vad.acceptWaveform(samples)
    override fun isSpeechDetected(): Boolean = vad.isSpeechDetected()
    override fun empty(): Boolean = vad.empty()
    override fun front(): FloatArray = vad.front().samples
    override fun frontWithStart(): Pair<Long, FloatArray> = vad.front().let { it.start.toLong() to it.samples }
    override fun pop() = vad.pop()
    override fun flush() = vad.flush()
    override fun reset() = vad.reset()
    override fun close() = vad.release()
}

/**
 * Road noise can hold the VAD in "speech" past the end of a phrase ([NoiseEndpointer]); this ends
 * it by loudness against the cabin's own noise floor (quiet cabin: no change) and keeps the
 * counters of one collection for its `vad-summary` line: whether the VAD heard speech, how much,
 * and whether the noise floor had to end phrases. Speech and no segment is the road-noise case.
 *
 * The same frames also decide the second, quieter question: a phrase that is already a complete
 * command should not wait out the VAD's full trailing silence ([CommandEndpointer]). The caller owns
 * the grammar, so this class only ever asks it about a string.
 */
private class NoiseGate(
    private val telemetry: AsrTelemetry = AsrTelemetry.NONE,
    private val early: CommandEndpointer? = null,
) {
    private val endpointer = NoiseEndpointer()
    private var heardMs = 0L
    private var speechMs = 0L
    private var segments = 0
    private var flushes = 0
    private var earlyEnds = 0

    /** The newest partial text of the phrase in progress, for the early end-of-phrase decision. */
    fun onPartial(text: String) {
        early?.onPartial(text)
    }

    /** A phrase closed by any route: the early gate starts from nothing on the next one. */
    fun onPhraseEnd() {
        early?.reset()
    }

    /** True when the phrase must be ended now: the caller flushes the VAD. */
    fun endsPhrase(frame: ShortArray, inSpeech: Boolean): Boolean {
        val frameMs = frame.size * 1000L / SherpaAsrEngine.SAMPLE_RATE
        heardMs += frameMs
        if (inSpeech) speechMs += frameMs
        val rms = NoiseEndpointer.rms(frame)
        if (endpointer.onFrame(rms, frameMs, inSpeech) == NoiseEndpointer.Decision.FLUSH) {
            flushes++
            Log.i("VoiceController", "vad end by noise floor: floor=${endpointer.floor.toInt()} loud_ms=${endpointer.lastLoudMs}")
            telemetry.event("vad-endpoint", listOf("floor" to endpointer.floor.toInt(), "loud_ms" to endpointer.lastLoudMs))
            return true
        }
        // The noise gate has already had its chance at this frame: a phrase it decided to end must not
        // be ended twice, and a quiet-cabin frame is exactly the case the early gate exists for.
        if (inSpeech && early?.onFrame(rms, frameMs, endpointer.floor) == true) {
            earlyEnds++
            telemetry.event("vad-endpoint", listOf("kind" to "command", "floor" to endpointer.floor.toInt()))
            return true
        }
        return false
    }

    fun onSegment() {
        segments++
    }

    fun summary() {
        telemetry.event("vad-summary", listOf(
            "heard_ms" to heardMs,
            "speech_ms" to speechMs,
            "segments" to segments,
            "noise_flushes" to flushes,
            // How often a phrase that was already a command was cut short of the VAD's own tail: the
            // number that says whether the early gate is earning its risk on this car.
            "early_ends" to earlyEnds,
            "floor" to endpointer.floor.toInt(),
            "noisy" to endpointer.noisy,
        ))
    }
}

/**
 * On-device sherpa-onnx recognizer (SenseVoice or Paraformer) segmented by a silero VAD, for the
 * continuous voice session. The recognizer is cached across sessions (see cachedRecognizer below) since
 *  constructing it loads the model from disk; the VAD stays per-collection, created and
 *  released in transcribe()'s finally block, so neither cancellation nor a second collect can
 *  leak or clobber a VAD handle. With [warmVad] (Android 10 head units) that per-collection VAD
 *  is built ahead of the session instead of on its path, see spareVad. */
class SherpaAsrEngine @Suppress("LongParameterList") constructor(
    private val modelManager: AsrModelManager,
    recognizerFactory: (() -> RecognizerHandle)? = null,
    private val vadFactory: () -> VadHandle = { RealVadHandle(modelManager) },
    private val loadGuard: ModelLoadGuard? = null,
    private val warmVad: Boolean = false,
    // Test seam: where the next spare VAD gets built.
    private val prewarmExecutor: Executor = Executor { task ->
        thread(name = "gigaam-vad-prewarm", isDaemon = true) { task.run() }
    },
    private val preRollMs: Int = 0,
    // Test seam: where the known-good hashes of freshly loaded files are taken (~230 MB read).
    private val integrityExecutor: Executor = Executor { task ->
        thread(name = "gigaam-integrity", isDaemon = true) { task.run() }
    },
    /** Incremental partial-decode cadence while speech is in progress (ms). 0 disables partials,
     *  keeping the old decode-final-segment-only behavior for tests and low-end callers. */
    private val partialDecodeMs: Int = 0,
    /** Intra-op threads the recognizer may use; the app layer decides it per SoC, see [RECOGNIZER_THREADS]. */
    private val threads: Int = RECOGNIZER_THREADS,
    /**
     * The caller's grammar: true when a partial transcript is already a complete command. Given, a
     * phrase that is a command ends after [CommandEndpointer.QUIET_TAIL_MS] of quiet instead of the
     * VAD's 800 ms tail — the difference between the car answering and the driver wondering whether it
     * heard. Null (tests, and any caller with no command grammar) keeps the VAD's own end of phrase.
     */
    private val commandComplete: ((String) -> Boolean)? = null,
    private val telemetry: AsrTelemetry = AsrTelemetry.NONE,
    /** Active assistant language code, read by the multilingual Whisper recognizer. */
    private val language: () -> String = { "zh" },
) : ContinuousAsr {
    private val recognizerFactory: () -> RecognizerHandle =
        recognizerFactory ?: { RealRecognizerHandle(modelManager, language, threads) }

    // A tripped guard means the last loads aborted the whole process from native code
    // (corrupt .onnx): reporting not-ready blocks every load path (warmUp and transcribe
    // both gate on isReady) until TrackingService has checked the files (ModelGuardRecovery) and reset it.
    override fun isReady(): Boolean = modelManager.isReady() && loadGuard?.isTripped() != true

    // Cached across sessions: creating the recognizer loads the GigaAM model from disk (about a
    // second on the head unit; historically ~1.3 s for v3 on the 780G, field defect APK 337) —
    // paying that on every PTT press delayed both the music duck and the first listened words.
    // The VAD stays per-collection: it is cheap and stateful, so a fresh instance per session
    // is the safe reset.
    @Volatile private var cachedRecognizer: RecognizerHandle? = null

    // warmVad only: one VAD built ahead and not used yet (PR #261, DiLink 3.0 ATTO 3: building it
    // after the start cue swallowed the first words). A session takes it and owns it from then on
    // (closed in its finally), and the next one is built in the background. Written under this
    // engine's monitor; volatile so isWarm() reads it from the main thread without the monitor,
    // which a recognizer load can hold for seconds.
    @Volatile private var spareVad: VadHandle? = null
    private val spareInFlight = AtomicBoolean(false)

    override fun isWarm(): Boolean = when {
        !warmVad -> isReady()
        else -> isReady() && cachedRecognizer != null && spareVad != null
    }

    override fun requiresWarmBeforeListening(): Boolean = warmVad

    /** Pre-builds the cached recognizer (about a second cold load on the head unit; historically
     *  ~1.3 s for v3) so the first PTT's transcribe() starts the mic immediately instead of after
     *  model load (field defect: first words swallowed on the first session after app start).
     *  With [warmVad] also the spare VAD. */
    @Synchronized
    override fun warmUp() {
        if (!isReady()) return
        val recognizer = runCatching { obtainRecognizer() }
        if (warmVad && recognizer.isSuccess && spareVad == null) runCatching { spareVad = buildVad() }
    }

    @Synchronized
    override fun release() {
        cachedRecognizer?.let { runCatching { it.close() } }
        cachedRecognizer = null
        spareVad?.let { runCatching { it.close() } }
        spareVad = null
    }

    /** Single synchronized build point for the shared recognizer: warmUp() and transcribe()
     *  both funnel through here, so a background warm-up racing a PTT session can never each
     *  load the GigaAM model and orphan the loser's handle. */
    @Synchronized
    private fun obtainRecognizer(): RecognizerHandle =
        cachedRecognizer ?: run {
            // Bracket the native load with the crash-loop guard: a corrupt model aborts
            // the process inside recognizerFactory() (SIGABRT from JNI), so only the
            // begin mark survives — that asymmetry is how the next start detects it.
            loadGuard?.noteLoadBegin(
                ModelLoadGuard.ARTIFACT_RECOGNIZER,
                modelManager.spec.id.takeIf { it.isNotBlank() },
            )
            val handle = recognizerFactory()
            loadGuard?.noteLoadSuccess(ModelLoadGuard.ARTIFACT_RECOGNIZER)
            recordIntegrity(model = true)
            handle.also { cachedRecognizer = it }
        }

    // Same crash-loop bracket as the recognizer: the silero VAD is a native .onnx load
    // too, and a corrupt file aborts the process the same way. Separate artifact key so
    // a successful recognizer load can't wipe the VAD's crash evidence.
    private fun buildVad(): VadHandle {
        loadGuard?.noteLoadBegin(ModelLoadGuard.ARTIFACT_VAD)
        val vad = vadFactory()
        loadGuard?.noteLoadSuccess(ModelLoadGuard.ARTIFACT_VAD)
        recordIntegrity(model = false)
        return vad
    }

    private val modelIntegrityQueued = AtomicBoolean(false)
    private val vadIntegrityQueued = AtomicBoolean(false)

    /** Once per process and file kind, off the load path: files the native loader just accepted
     *  get their SHA-256 recorded when none is (installs older than the hashes), so a later
     *  tripped load guard can tell a process kill from a corrupt file instead of deleting. */
    private fun recordIntegrity(model: Boolean) {
        val queued = if (model) modelIntegrityQueued else vadIntegrityQueued
        if (!queued.compareAndSet(false, true)) return
        runCatching {
            integrityExecutor.execute {
                runCatching { runBlocking { modelManager.recordIntegrityIfMissing(model) } }
                    .onFailure { Log.w(TAG, "integrity record failed: ${it.message}") }
            }
        }
    }

    /** Builds the next spare off the session's path. One build at a time; a failure only leaves
     *  the next session building its own VAD, as on other cars. */
    private fun prewarmNextVad() {
        if (!spareInFlight.compareAndSet(false, true)) return
        prewarmExecutor.execute {
            try {
                synchronized(this@SherpaAsrEngine) {
                    if (spareVad == null && isReady()) {
                        runCatching { spareVad = buildVad() }
                            .onFailure { Log.w(TAG, "spare vad build failed", it) }
                    }
                }
            } finally {
                spareInFlight.set(false)
            }
        }
    }

    // VAD is a local of the flow builder, so each collection owns its own instance: a second
    // (even concurrent) collect can never clobber or double-release another collection's VAD.
    // The recognizer is shared (cachedRecognizer above) and deliberately outlives every
    // collection's finally block.
    override fun transcribe(pcm: Flow<ShortArray>): Flow<ContinuousAsrEvent> = flow {
        if (!isReady()) return@flow
        // All builds go through the synchronized obtainRecognizer(): warmUp() (fired from
        // TrackingService/SettingsViewModel outside VoiceController's busy gate) is a second
        // call site into this engine, so the old unsynchronized check-then-act could have
        // double-loaded the model and orphaned one handle.
        val recognizer = obtainRecognizer()
        val vadStartNs = System.nanoTime()
        val spare = if (warmVad) synchronized(this@SherpaAsrEngine) { spareVad.also { spareVad = null } } else null
        val vad = spare ?: buildVad()   // recognizer is cached -- no paired close needed on this throw path
        // Per collection like the VAD: a gate carrying the previous phrase's text would end this one
        // before it has heard a word.
        val noise = NoiseGate(telemetry, commandComplete?.let { CommandEndpointer(it) })
        try {
            // One line per session on every car: how long the session waited for its VAD, so a
            // normal drive shows whether newer head units need the spare too. Milliseconds only.
            val vadMs = (System.nanoTime() - vadStartNs) / NANOS_PER_MS
            Log.i(TAG, "vad ready: ms=$vadMs prebuilt=${spare != null}")
            telemetry.event("vad-ready", listOf("ms" to vadMs, "prebuilt" to (spare != null)))
            if (warmVad) prewarmNextVad()
            val preRoll = if (preRollMs > 0) SpeechPreRoll(preRollMs * SAMPLE_RATE / 1000) else null
            val partial = if (partialDecodeMs > 0) {
                IncrementalDecoder(partialDecodeMs * SAMPLE_RATE / 1000) { samples ->
                    recognizer.decode(samples)
                }
            } else null
            collectFrames(pcm, vad, preRoll, noise, partial) { segment ->
                decodeSegment(segment, recognizer)
            }
        } finally {
            noise.summary()
            vad.close()   // recognizer intentionally NOT closed: cached for the next session
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        // Recorded by LogRecorder: the VAD line belongs to the voice session's story.
        private const val TAG = "VoiceController"
        private const val NANOS_PER_MS = 1_000_000L

        // Silero VAD tuning against field defect APK 335: default threshold=0.5 clipped soft
        // speech onsets ("лышишь меня"); default minSilenceDuration=0.25s split phrases
        // mid-sentence ("в том это где").
        const val VAD_THRESHOLD = 0.4f
        const val VAD_MIN_SILENCE_SEC = 0.8f
        const val VAD_MIN_SPEECH_SEC = 0.25f
        const val VAD_MAX_SPEECH_SEC = 15.0f

        /**
         * Intra-op threads one recognizer gets when the caller has no device knowledge to offer.
         *
         * Four was the number a desktop measurement produced, and it is wrong on this fleet: the head
         * unit's eight cores are four big and four little, and the same process also carries the
         * always-on keyword spotter, the offline TTS and the CAN traffic, while the car's own assistant
         * runs beside us under another uid. Recognition is not the bottleneck — the 2026-12-23 Song Pro
         * log put a decode at 93 ms (p50 of 67) — so threads beyond the big cores buy scheduling
         * contention, which shows up as a missed wake, not as a faster transcript. The app layer owns
         * the real budget (it knows the SoC); this is the conservative default.
         */
        const val RECOGNIZER_THREADS = 2

        /** The first three seconds of a phrase keep the natural partial cadence: nearly every car
         *  command is spoken inside that window, and the early end-of-phrase gate can only cut the tail
         *  on text that is fresh. Past it the interval doubles per decode instead. */
        const val PARTIAL_DENSE_SPEECH_SAMPLES = 3 * SAMPLE_RATE

        /** Fifteen seconds is where the VAD ends a phrase on its own ([VAD_MAX_SPEECH_SEC]), so partials
         *  stand down exactly there: nothing new is left to learn, and the phrase is decoded once, at
         *  close. Without a bound a long monologue keeps re-reading everything heard so far on the cores
         *  the wake word and the media duck need while the driver is still talking. */
        const val PARTIAL_MAX_SPEECH_SAMPLES = 15 * SAMPLE_RATE
    }
}

/** Growable float buffer for the in-progress speech segment used by incremental partial decode. */
private class FloatAccumulator(capacity: Int = 16_384) {
    private var data = FloatArray(capacity)
    private var size = 0

    fun append(frame: FloatArray) {
        if (size + frame.size > data.size) {
            var next = data.size * 2
            while (next < size + frame.size) next *= 2
            data = data.copyOf(next)
        }
        frame.copyInto(data, size)
        size += frame.size
    }

    fun snapshot(): FloatArray = data.copyOf(size)

    /** Samples appended so far; what a bounded partial decoder compares against. */
    fun size(): Int = size

    fun clear() {
        size = 0
    }
}

/**
 * Incremental partial decoder for the phrase in progress: accumulates speech frames, decodes them and
 * suppresses duplicate text.
 *
 * Two bounds, both for the head unit. The offline model has no state to carry from one decode to the
 * next, so every partial re-decodes the whole phrase: at a fixed cadence the work grows with the square
 * of how long the driver talks, on the cores the wake word and the media duck need at the same moment.
 * The first [denseSamples] of a phrase therefore keep the plain cadence — a car command lives there, and
 * the caller's early end-of-phrase gate judges nothing but fresh text. Past it the interval doubles after
 * each decode ([MAX_STEP_FACTOR] at most), and past [maxSpeechSamples] partials stop entirely: the VAD
 * closes the phrase at that length anyway, and the final decode at segment close still sees the whole
 * phrase.
 *
 * The text is monotone by construction: whatever is shown is a full decode of everything heard so far.
 */
internal class IncrementalDecoder(
    private val stepSamples: Int,
    private val denseSamples: Int = SherpaAsrEngine.PARTIAL_DENSE_SPEECH_SAMPLES,
    private val maxSpeechSamples: Int = SherpaAsrEngine.PARTIAL_MAX_SPEECH_SAMPLES,
    private val decode: suspend (FloatArray) -> String,
) {
    private val buffer = FloatAccumulator()
    private var sinceDecode = 0
    private var step = stepSamples
    private var lastText = ""

    /** True once this phrase has outgrown partial decoding. */
    val exhausted: Boolean get() = buffer.size() > maxSpeechSamples

    fun reset() {
        buffer.clear()
        sinceDecode = 0
        step = stepSamples
        lastText = ""
    }

    suspend fun onFrame(frame: FloatArray): String? {
        buffer.append(frame)
        sinceDecode += frame.size
        val due = if (buffer.size() <= denseSamples) stepSamples else step
        if (sinceDecode < due || exhausted) return null
        sinceDecode = 0
        if (buffer.size() > denseSamples) step = (step * 2).coerceAtMost(stepSamples * MAX_STEP_FACTOR)
        val text = decode(buffer.snapshot()).takeIf { it.isNotBlank() } ?: return null
        if (text == lastText) return null
        lastText = text
        return text
    }

    companion object {
        /** 500 ms -> 1 s -> 2 s: a long phrase costs about what ten fixed decodes used to. */
        private const val MAX_STEP_FACTOR = 4
    }
}

/** Drives per-frame VAD segmentation, road-noise flushing, pre-roll alignment, and optional
 *  incremental partial decoding for one session. */
@Suppress("LongParameterList") // session pipeline inputs, passed straight through
private suspend fun FlowCollector<ContinuousAsrEvent>.collectFrames(
    pcm: Flow<ShortArray>,
    vad: VadHandle,
    preRoll: SpeechPreRoll?,
    noise: NoiseGate,
    partial: IncrementalDecoder?,
    decode: suspend (FloatArray) -> ContinuousAsrEvent?,
) {
    var speaking = false
    var silentMs = 0L
    pcm.collect { shorts ->
        val frame = FloatArray(shorts.size) { i -> shorts[i] / 32768f }
        vad.acceptWaveform(frame)
        preRoll?.append(frame)
        val inSpeech = vad.isSpeechDetected()
        val flushed = noise.endsPhrase(shorts, inSpeech)
        if (flushed) vad.flush()
        if (inSpeech) {
            if (!speaking) {
                preRoll?.speechStart()
                speaking = true
                silentMs = 0L
                partial?.reset()
                emit(ContinuousAsrEvent.SpeechStart)
            }
            // The partial is what the early end-of-phrase gate judges, so it reaches the noise gate
            // before it reaches the screen: a phrase already a command ends on the next quiet frame
            // instead of waiting out the VAD's tail.
            partial?.onFrame(frame)?.let { text ->
                noise.onPartial(text)
                emit(ContinuousAsrEvent.PartialTranscript(text))
            }
            // Past the partial cap the early gate would be judging words it stopped hearing: it stands
            // down, and the phrase ends the way it always did -- on the VAD's own tail.
            if (partial?.exhausted == true) noise.onPhraseEnd()
        } else {
            silentMs += (shorts.size * 1000L) / SherpaAsrEngine.SAMPLE_RATE
            emit(ContinuousAsrEvent.SilenceTick(silentMs))
        }
        while (!vad.empty()) {
            val segment = popSegment(vad, preRoll)
            speaking = false
            partial?.reset()
            noise.onPhraseEnd()
            if (segment.isEmpty()) continue
            val event = decode(segment)
            noise.onSegment()
            if (event != null) emit(event)
        }
        if (flushed) {
            vad.reset()
            preRoll?.reset()
            speaking = false
            partial?.reset()
            noise.onPhraseEnd()
        }
    }
}

/** Pops one queued VAD segment, skipping [SpeechPreRoll.finish] for empty native slices. */
private fun popSegment(vad: VadHandle, preRoll: SpeechPreRoll?): FloatArray {
    if (preRoll == null) {
        val raw = vad.front()
        vad.pop()
        return raw
    }
    val (start, raw) = vad.frontWithStart()
    vad.pop()
    if (raw.isEmpty()) return raw
    return preRoll.finish(start, raw)
}

private fun decodeSegment(
    segment: FloatArray,
    recognizer: RecognizerHandle,
): ContinuousAsrEvent? {
    val text = recognizer.decode(segment)
    return text.takeIf { it.isNotBlank() }?.let { ContinuousAsrEvent.Utterance(it) }
}
