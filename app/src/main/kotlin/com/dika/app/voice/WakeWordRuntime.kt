package com.dika.app.voice
import com.dika.voice.session.VoiceController

import android.content.Context
import android.content.SharedPreferences
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.data.settings.voiceSettingsOf
import com.dika.app.data.vehicle.AssistantTakeover
import com.dika.app.diagnostics.BootScribe
import com.dika.app.diagnostics.CaptureWindow
import com.dika.app.diagnostics.FaultSnapshot
import com.dika.app.data.vehicle.HelperBootstrap
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.service.TrackingService
import com.dika.voice.core.VoiceConfig
import com.dika.voice.input.AudioCapture
import com.dika.voice.input.KwsAssets
import com.dika.voice.input.WakeCompile
import com.dika.voice.input.WakeLexicon
import com.dika.voice.input.WakePhraseCompiler
import com.dika.voice.input.WakeWord
import com.dika.voice.input.WakeWordDetector
import com.dika.voice.input.WakeWordLoop
import com.dika.voice.input.WakeWords
import com.dika.voice.models.ModelLoadGuard
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.dika.voice.tts.TtsEngine

/**
 * The always-on wake path: what "open the app and it listens, close it and the stock assistant comes
 * back" means in code. One component owns the whole chain — the microphone stream, the keyword spotter,
 * the stock assistant held down, and the daemon guard that hands it back if this process dies.
 *
 * Two clocks, deliberately. The long one is [start]'s loop: it evaluates the gates (suspend reads, the
 * takeover through the daemon) and then suspends inside one microphone stream. The short one is
 * [stillWanted], re-read for every 100 ms frame: it is what makes the driver flipping a switch in
 * Settings land at once instead of whenever the current stream happens to end. It reads only the
 * synchronous preferences mirror, exactly like [VoiceGate] does.
 *
 * A microphone stream is not permanent by design: [AudioCapture.wakeSession] ends itself the moment a
 * push-to-talk or steering-wheel session opens, because those own the mic and duck the media. The loop
 * notices and opens a new stream once the window closes.
 */
@Singleton
@Suppress("TooManyFunctions") // one lifecycle component: start/stop/gate/stream, splitting it moves state
class WakeWordRuntime @Inject @Suppress("LongParameterList") constructor(
    private val audioCapture: AudioCapture,
    private val voiceController: VoiceController,
    private val voiceGate: VoiceGate,
    private val ttsEngine: TtsEngine,
    private val helperClient: HelperClient,
    private val helperBootstrap: HelperBootstrap,
    private val settings: SettingsRepository,
    private val micProbe: WakeMicProbe,
    private val wakeLexicon: WakeLexicon,
    @Named("wakeLoadGuard") private val wakeLoadGuard: ModelLoadGuard,
    @ApplicationContext private val context: Context,
) {
    private val voicePrefs: SharedPreferences =
        context.getSharedPreferences("voice", Context.MODE_PRIVATE)
    private val voiceSettings = voiceSettingsOf(context)

    private var loopJob: Job? = null
    /** Owned by the stream coroutine only: the spotter is not thread safe, so nothing here besides that
     *  coroutine's own bookkeeping may start, feed or release it. */
    private var detector: WakeWordDetector? = null
    private var detectorWordId: String? = null
    /**
     * The phrase this process served on its previous gate pass, null before the first one. It is what tells
     * a driver's rename (a fresh attempt, guard marks cleared) from a process start (evidence kept) — see
     * [phraseSwitch].
     */
    @Volatile private var phraseSeen: String? = null

    @Volatile private var streamOpen = false
    /** We asked the car to hold the stock assistant down. An intent, not a daemon's state — see
     *  [guardArmed], which is the part that lives in another process and can be lost. */
    @Volatile private var takeoverHeld = false
    /**
     * Whether the handback guard is believed to be armed in the daemon currently serving us. The flag is
     * daemon memory, so a daemon restart loses it while our [takeoverHeld] survives — and an unwatched
     * takeover is the one outcome this feature must not leave behind: DiKa would be holding the car's own
     * voice down with nothing to restore it when DiKa dies. [rearm] clears it, and clearing it forces a
     * fresh engage on the next pass.
     */
    @Volatile private var guardArmed = false
    /**
     * The coexistence branch (wake breakthrough): this car's stock assistant shares the system uid, so a
     * takeover would kill DiKa with it and we listen beside it instead. Like [takeoverHeld] it is an
     * intent, not daemon state — nothing is armed, nothing needs handing back. [rearm] clears it so the
     * system-uid answer is re-read against the daemon that is answering today.
     */
    @Volatile private var coexistHeld = false
    @Volatile private var reason = REASON_IDLE
    /** How the last spotter build was fed: `file` (staged copies) or `asset` (AssetManager route). */
    @Volatile private var spotterMode = "-"
    /** What KwsAssets.stage left on disk for that build, as [KwsAssets.stagedSummary] renders it. */
    @Volatile private var spotterStaged = "-"
    /** The head unit's interactive state, polled at most every [SCREEN_POLL_MS] — see [screenInteractive]. */
    @Volatile private var screenOn = false
    @Volatile private var screenSeenAt = 0L
    // Opening four model files on every gate pass buys nothing: an APK's assets cannot change at runtime.
    @Volatile private var assetsSeen: Boolean? = null
    @Volatile private var tokenSet: Set<String>? = null

    /**
     * Wall-clock (elapsedRealtime) instant up to which the agent's own speech is still treated as audible
     * to the microphone, held [WAKE_SELF_ECHO_TAIL_MS] past the last frame on which [TtsEngine.audible]
     * read true. Lives on the singleton, not on a per-`stream()` [WakeWordLoop], so that a stream reopening
     * the instant a session ends still ignores the reply's tail: DiLink has no working AEC and a slow audio
     * HAL, so «…迪卡» keeps reaching the mic for a beat after the engine says it stopped, and that tail is
     * what re-wakes the spotter. Test seam [selfEchoClock] pins the timing without real waits.
     */
    @Volatile private var selfQuietUntilMs = 0L
    internal var selfEchoClock: () -> Long = SystemClock::elapsedRealtime

    /** The wake-side self-echo signal: the engine's own answer, extended by the tail above. */
    private fun selfSpeaking(): Boolean {
        val audible = runCatching { ttsEngine.audible() }.getOrDefault(false)
        val (stillEcho, quietUntil) = selfEchoGate(audible, selfEchoClock(), selfQuietUntilMs, WAKE_SELF_ECHO_TAIL_MS)
        selfQuietUntilMs = quietUntil
        return stillEcho
    }

    /** Wake hits the loop reported, for the settings row and the diagnostic dump. */
    internal var wakes = 0
        private set

    val listening: Boolean get() = streamOpen

    /** Why the loop is not listening right now, for the readiness panel. */
    val statusReason: String get() = reason

    /**
     * Runs the wake loop until [stop]. Idempotent: a service recreated inside a living process must not
     * end up with two spotters feeding on one microphone.
     */
    fun start(scope: CoroutineScope) {
        if (loopJob?.isActive == true) return
        // An APK update keeps this prefs file behind, and the wake guard now refuses to forget across
        // starts: marks the previous build's spotter died inside must not retire this one's before it has
        // had its own two attempts.
        runCatching { wakeLoadGuard.alignTo(buildEpoch(context)) }
        loopJob = scope.launch {
            while (isActive) {
                val streamed = runCatching { listenOnce() }.getOrElse {
                    if (it is CancellationException) throw it
                    Log.w(TAG, "wake: stream failed: ${it.javaClass.simpleName}")
                    false
                }
                // A stream that ended at once (a listen window holds the mic, or the takeover did not go
                // through) must not be retried in a tight loop.
                delay(if (streamed) RESTART_MS else RETRY_MS)
            }
        }
        Log.i(TAG, "wake: runtime started")
    }

    /**
     * The service is going away: stop listening and hand the car its assistant back.
     *
     * The handback is one binder call that asks the DAEMON to run the `pm` sequence, and it is fired on a
     * scope of its own, because [android.app.Service.onDestroy] is on the main thread and the process may
     * be gone before a three-spawn sequence finishes. Waiting here would not make it more reliable — an
     * awaited app-side release is precisely what a swiped-away app loses. A process killed outright never
     * gets here at all, which is what the daemon-side death guard is for.
     */
    fun stop() {
        val running = loopJob ?: return
        loopJob = null
        running.cancel()
        streamOpen = false
        val held = takeoverHeld
        val coexisting = coexistHeld
        takeoverHeld = false
        guardArmed = false
        coexistHeld = false
        reason = REASON_STOPPED
        // The spotter is deliberately left alone: only the stream coroutine may release a native
        // spotter, and cancelling that coroutine does not mean it already finished feeding. Keeping it
        // alive costs one model instance, and the next start re-uses it instead of building a second.
        if (held) {
            // No Room on this path: read the driver's own choice from the mirror, the one store a dying
            // service can still answer from. Absent means never chosen, which means restore.
            val restore = !nativeOffChosenNow()
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { AssistantTakeover.exitHandback(helperClient, restore) }
                    .onSuccess { Log.i(TAG, "wake: handback sent restore=$restore confirmed=$it") }
                    .onFailure { Log.w(TAG, "wake: handback failed: ${it.javaClass.simpleName}") }
            }
        }
        // The coexistence trip's answer, fired before the process may go: a no-op unless we were listening
        // beside a system-uid assistant (the probe re-checks its own flag and frame count).
        if (coexisting) runCatching { micProbe.flush(context) }
        Log.i(TAG, "wake: runtime stopped, assistant handback=$held coexist=$coexisting")
    }

    /**
     * The assistant channel came back. Its guard died with the old daemon, so end the current stream and
     * let the loop re-assert the takeover — the wake word itself is unaffected, only the safety net under
     * it is missing. Nothing else may touch the spotter: its only owner is the stream thread.
     */
    fun rearm() {
        guardArmed = false
        coexistHeld = false
        streamOpen = false
    }

    /** One gate pass. True when a frame stream actually ran, false when something is keeping us quiet. */
    private suspend fun listenOnce(): Boolean {
        val config = voiceSettings.read()
        val (word, gates) = wakeGates(config)
        val blocked = haltReason(
            enabled = config.wakeWordEnabled,
            voiceEnabled = voiceGate.isEnabled() && !BootScribe.voiceSkipped(context),
            assets = kwsPresent(),
            awake = awakeNow(),
            gates = gates,
        )
        if (blocked != null) {
            reason = blocked
            retireDetector()
            coexistHeld = false
            if (takeoverHeld) {
                // Wake off means the driver wants the stock voice back, in his own words.
                takeoverHeld = false
                guardArmed = false
                releaseAssistant(blocked)
            }
            return false
        }
        // A takeover whose guard was lost with the daemon is not a held takeover: re-engage, which is
        // idempotent on the car (disable-user of a disabled package, force-stop of a stopped one) and the
        // only way the death guard ends up armed in the process that is actually serving us.
        if (!guardArmed) takeoverHeld = false
        if (detectorWordId != word.id) retireDetector()
        if (phraseSwitch(phraseSeen, word.id)) {
            // A new phrase is a new attempt: the driver who just renamed the agent must not stay muted
            // because an earlier phrase tripped the guard.
            runCatching { wakeLoadGuard.reset() }
        }
        phraseSeen = word.id
        if (!takeoverHeld && !coexistHeld && !takeOverAssistant()) return false
        val det = detector ?: startDetector(word) ?: run {
            reason = REASON_SPOTTER
            return false
        }
        reason = REASON_LISTENING
        streamOpen = true
        try {
            stream(det, word)
        } finally {
            // [rearm] ends a live stream through this flag; the next pass then re-reads every gate,
            // including whether the guard still exists in the daemon that is answering today.
            streamOpen = false
        }
        return true
    }

    /** Streams microphone frames into the spotter until a listen window takes the mic. */
    private suspend fun stream(det: WakeWordDetector, word: WakeWord) {
        val loop = WakeWordLoop(
            feed = det::feed,
            preRoll = WakeWordLoop.newPreRoll(),
            onWake = { preRoll -> woke(preRoll) },
            allowed = { stillWanted(word) },
            // Our own reply on the speakers must not wake us again; the tail covers the HAL output
            // latency and cabin reverb that keep «…迪卡» at the mic after the engine says it stopped.
            selfSpeaking = { selfSpeaking() },
        )
        var firstFrame = true
        loop.run(
            audioCapture.wakeSession()
                // The energy probe rides the same frames the spotter eats: measurement only, it never
                // gates what reaches the detector. In coexistence it reports on its own throttle.
                .onEach { frame ->
                    if (firstFrame) {
                        firstFrame = false
                        // 554 breadcrumb: the microphone really streams; deaths after this point
                        // are mid-capture (probe/spotter/HAL), not the open itself.
                        BootScribe.noteStage(context, BootScribe.Stage.FRAME1)
                    }
                    micProbe.observe(frame)
                    if (coexistHeld) micProbe.flushIfDue(context)
                }
                .takeWhile { stillWanted(word) },
        )
        if (loop.wakeCount > 0) {
            wakes += loop.wakeCount
            recordHits(loop.wakeCount)
        }
    }

    /** The running total the settings row shows: how often this car has woken DiKa by voice. */
    private suspend fun recordHits(hits: Int) {
        runCatching { settings.setWakeWordHits(settings.getWakeWordHits() + hits) }
            .onFailure { Log.w(TAG, "wake: hit count not saved: ${it.javaClass.simpleName}") }
    }

    private fun woke(preRoll: ShortArray) {
        Log.i(TAG, "wake: hit pre_roll=${preRoll.size} wakes=$wakes")
        // A hit is the strongest possible verdict A: the mic carried the wake word through a running
        // assistant, so coexistence is proven on this car.
        micProbe.noteWake()
        detector?.suppressUntil(System.currentTimeMillis() + SUPPRESS_AFTER_WAKE_MS)
        voiceController.onWakeWord(preRoll)
    }

    /** The per-frame half of the gates: synchronous, cheap, and the reason a switch lands at once. */
    private fun stillWanted(word: WakeWord): Boolean {
        val config = voiceSettings.read()
        return streamOpen && config.wakeWordEnabled && wakeWord(config, wakeLexicon).id == word.id &&
            voiceGate.isEnabled() && !BootScribe.voiceSkipped(context) &&
            awakeNow()
    }

    private suspend fun takeOverAssistant(): Boolean {
        if (!helperBootstrap.ensureRunning()) {
            reason = REASON_HELPER
            return false
        }
        // Coexistence gate (wake breakthrough): on a car whose stock assistant shares the system uid the
        // takeover cannot run — disabling or killing it takes DiKa down with it (AssistantDaemon). Listen
        // beside it instead and let the energy probe report whether the app process actually hears the
        // cabin. A null answer (daemon absent or too old for TX84) used to fall through to the takeover —
        // 554's field round showed what that means on the Song Pro when the version handshake left an
        // old daemon serving: engage runs, the revenge kill follows within seconds. A car that answered
        // system-uid ONCE is remembered (555); nulls then keep coexistence, and only a daemon that
        // positively says otherwise re-arms the takeover path other cars need.
        val answered = runCatching { helperClient.isAssistantSystemUid() }.getOrNull()
        val learned = voicePrefs.getBoolean(KEY_ASSISTANT_SYSTEM_UID, false)
        if (answered != null && answered != learned) {
            voicePrefs.edit().putBoolean(KEY_ASSISTANT_SYSTEM_UID, answered).apply()
        }
        if (answered ?: learned) {
            takeoverHeld = false
            guardArmed = false
            coexistHeld = true
            micProbe.setCoexist(true)
            reason = REASON_COEXIST
            // 554 breadcrumb: death between here and "frame1" = the beside-assistant capture is the killer.
            BootScribe.noteStage(context, BootScribe.Stage.COEXIST)
            Log.i(TAG, "wake: system-uid assistant (answered=$answered learned=$learned), listening beside it")
            return true
        }
        val userOff = userChoseNativeOff()
        val ok = AssistantTakeover.engage(helperClient, context.packageManager, userOff)
        if (ok) BootScribe.noteStage(context, BootScribe.Stage.TAKEOVER)
        takeoverHeld = ok
        // engage arms the guard itself unless the driver had already disabled the assistant on purpose,
        // in which case there is nothing to hand back and arming would undo his choice on our death.
        guardArmed = ok
        // An ordinary takeover needs no coexistence verdict; keep the probe reporting-off.
        micProbe.setCoexist(false)
        reason = if (ok) REASON_LISTENING else REASON_TAKEOVER
        if (!ok) Log.w(TAG, "wake: the stock assistant is still awake, staying silent")
        return ok
    }

    private suspend fun releaseAssistant(cause: String) {
        runCatching { AssistantTakeover.release(helperClient, context.packageManager, userChoseNativeOff()) }
            .onSuccess { Log.i(TAG, "wake: assistant released ($cause) confirmed=$it") }
            .onFailure { Log.w(TAG, "wake: assistant release failed ($cause): ${it.javaClass.simpleName}") }
    }

    /**
     * The driver's own "disable built-in voice assistant" choice, from Room — the source of truth — and
     * mirrored into the synchronous preferences on the way out, which is what [nativeOffChosenNow] reads.
     */
    private suspend fun userChoseNativeOff(): Boolean {
        val stored = settings.getString(SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT, "")
        if (stored.isNotEmpty()) mirrorNativeOff(stored == "true")
        return stored == "true"
    }

    /**
     * The exit path's answer, without a database in front of it: a service being torn down cannot count on
     * Room answering, while this file is already open in this process. Absent means never chosen, which
     * means hand the assistant back.
     */
    private fun nativeOffChosenNow(): Boolean =
        voiceSettings.read().nativeAssistantDisabled

    private fun mirrorNativeOff(chosen: Boolean) {
        if (voiceSettings.read().nativeAssistantDisabled != chosen) {
            voiceSettings.setNativeAssistantDisabled(chosen)
        }
    }

    private fun startDetector(word: WakeWord): WakeWordDetector? {
        val keywords = runCatching { KwsAssets.writeKeywords(File(context.filesDir, KwsAssets.DIR), word) }
            .getOrNull() ?: return null
        // File mode, the route ASR and TTS use on every car: the spotter's asset constructor is the only
        // AssetManager call in this app, and a config the native side refuses there comes back as a null
        // pointer rather than an error the wake loop could report.
        val staged = KwsAssets.stage(context.assets, File(context.filesDir, KwsAssets.STAGED_DIR))
        val mode = if (staged != null) "file" else "asset"
        val stagedSummary = KwsAssets.stagedSummary(staged)
        spotterMode = mode
        spotterStaged = stagedSummary
        val det = WakeWordDetector(context.assets, staged, keywords.path, word)
        // Building the spotter is the one call on this path that can end the process from native code
        // (an unknown token in the keywords file is sherpa's `exit()`, not a throwable), so the guard
        // bump goes on before it and comes off only when the constructor returned. The line above the
        // bump is the boundary: a field log that ends here died inside the native model load, not
        // before it.
        //
        // 2026-12 owner fleet: six cars died here with only `W/sherpa-onnx` in the buffer and no Java
        // stack. Stamping the stage, the model route and a pre-build snapshot before the native call
        // lets the next boot's report tell "died inside spotter_build" from "staging fell back to asset".
        Log.i(TAG, "wake: spotter build start phrase=${word.id} mode=$mode staged=$stagedSummary")
        BootScribe.noteStage(context, BootScribe.Stage.SPOTTER_BUILD)
        BootScribe.noteSpotterBuild(context, mode, stagedSummary)
        CaptureWindow.noteSpotterBuild(System.currentTimeMillis())
        FaultSnapshot.capture(SPOTTER_BUILD_KIND)
        wakeLoadGuard.noteLoadBegin(ModelLoadGuard.ARTIFACT_SPOTTER)
        val started = det.start()
        wakeLoadGuard.noteLoadSuccess(ModelLoadGuard.ARTIFACT_SPOTTER)
        // The native call returned: the process survived, so this build's pre-call snapshot explains
        // no death and must not ride an unrelated later report.
        FaultSnapshot.discardIfKind(context, SPOTTER_BUILD_KIND)
        if (!started) return null
        detector = det
        detectorWordId = word.id
        BootScribe.noteStage(context, BootScribe.Stage.SPOTTER)
        return det
    }

    /** The spotter belongs to the stream coroutine; every caller waits for that coroutine to finish. */
    private fun retireDetector() {
        detector?.release()
        detector = null
        detectorWordId = null
    }

    private fun kwsPresent(): Boolean {
        assetsSeen?.let { return it }
        val present = runCatching { KwsAssets.isPresent(context.assets) }.getOrDefault(false)
        assetsSeen = present
        if (!present) Log.w(TAG, "wake: no ${KwsAssets.DIR} model in this build")
        return present
    }

    /** The spotter's vocabulary, read once: it is what [WakeWords.spellable] refuses an unwritable
     *  keywords file against, and an APK's assets cannot change under us. */
    private fun modelTokens(): Set<String> {
        tokenSet?.let { return it }
        val tokens = KwsAssets.loadTokens(context.assets)
        tokenSet = tokens
        if (tokens.isEmpty()) Log.w(TAG, "wake: ${KwsAssets.TOKENS} unreadable, no phrase can be checked")
        return tokens
    }

    /** The phrase for one pass and whether this build's model can be told to listen for it. */
    private fun wakeGates(config: VoiceConfig): Pair<WakeWord, WakeGates> {
        // Compiling a name loads a 1.8 MB lexicon, so the gates read it only when the driver actually
        // wants to wake by voice: a service that runs the whole ignition with the switch off must not
        // pay for it every five seconds.
        if (!config.wakeWordEnabled) return WakeWords.DEFAULT to WakeGates()
        val word = wakeWord(config, wakeLexicon)
        return word to WakeGates(
            spelled = WakeWords.spellable(word, modelTokens()),
            spotterTripped = wakeLoadGuard.isTripped(),
        )
    }

    /**
     * The stable half of the wake state: what the loop is doing right now, without the counters that
     * move on their own. This is what an auto-report compares between two attempts — a snapshot must
     * re-fire when the loop starts listening or flips to coexistence, not every time it counts a hit.
     */
    internal fun stateKey(): String =
        "listening=$streamOpen takeover=$takeoverHeld guard=$guardArmed coexist=$coexistHeld " +
            "reason=$reason spotter=$spotterMode"

    /** One line for the diagnostic dump: what the wake loop is doing, and if not, why. */
    internal fun debugLine(): String {
        val (word, _) = wakeGates(voiceSettings.read())
        return "wake_word: phrase=${word.display} ${stateKey()} wakes=$wakes " +
            "blocked=${detector?.blockedCount ?: 0} guard=${wakeLoadGuard.storedCounts()} " +
            "guard_inherited=${wakeLoadGuard.inheritedCounts()} staged=$spotterStaged " +
            "prev_stage=${BootScribe.lastPrevStage}"
    }

    /**
     * The service is stopping on purpose: take back the spotter mark this process may still hold. A
     * native abort never gets here, so a mark that survives really was a load that killed the process.
     */
    internal fun withdrawLoadMarks() {
        runCatching { wakeLoadGuard.withdrawInFlight() }
    }

    /** The coexistence energy verdict, for the wake snapshot and the diagnostic dump (wake breakthrough). */
    internal fun micProbeLine(): String = micProbe.statusLine()

    /** The stable half of the mic verdict, for the snapshot's dedupe key. */
    internal fun micProbeStateKey(): String = micProbe.stateKey()

    companion object {
        private const val TAG = "WakeWord"
        /** FaultSnapshot kind for the logcat slice taken just before the spotter's native build. */
        private const val SPOTTER_BUILD_KIND = "spotter_build"
        /** Frames are 100 ms apart, so this is also the worst-case latency of turning the wake word off. */
        private const val RESTART_MS = 300L
        /** A refused gate (no model, ignition off, assistant not released yet) is retried at 5 s. */
        private const val RETRY_MS = 5_000L
        /** How often the awake gate re-reads the screen state; a drive changes it once or twice. */
        private const val SCREEN_POLL_MS = 5_000L
        /** A wake reply is spoken inside the cooldown; a long one must still not wake us again. */
        internal const val SUPPRESS_AFTER_WAKE_MS = 5_000L

        /**
         * How long past the last frame the engine reported audible we still treat our own speech as
         * audible to the mic. The session path mutes off this kind of tail via
         * [VoiceController.inPlaybackWindow]; the wake loop has no text echo filter behind it, so it needs
         * a time window of its own. Sized for the DiLink audio HAL's output latency plus a short cabin
         * reverb, and well under the pause a driver naturally leaves before the next "嗨迪卡".
         */
        internal const val WAKE_SELF_ECHO_TAIL_MS = 450L

        /** 555: this car's assistant shares the system uid — the takeover must never engage again. */
        internal const val KEY_ASSISTANT_SYSTEM_UID = "assistant_system_uid"

        internal const val REASON_IDLE = "idle"
        internal const val REASON_OFF = "off"
        internal const val REASON_VOICE_OFF = "voice_off"
        internal const val REASON_MODEL = "model_missing"
        internal const val REASON_IGNITION = "ignition_off"
        internal const val REASON_HELPER = "helper_down"
        internal const val REASON_TAKEOVER = "takeover_failed"
        internal const val REASON_COEXIST = "coexisting"
        internal const val REASON_SPOTTER = "spotter_failed"
        internal const val REASON_PHRASE = "phrase_unspelled"
        internal const val REASON_SPOTTER_TRIPPED = "spotter_tripped"
        internal const val REASON_LISTENING = "listening"
        internal const val REASON_STOPPED = "stopped"

        /**
         * The gate table as a pure function: the first reason the loop is silent, or null when it may
         * listen. A missing model, a car that is off and an assistant the driver switched off all mean
         * the same thing to him — DiKa stays quiet — but not to support, so the reason is kept.
         *
         * [WakeGates.spelled] is the crash gate: a keywords line the model cannot read is a native
         * `exit()`, so an unspelled phrase never reaches the spotter. [WakeGates.spotterTripped] is the
         * same failure seen twice — after [ModelLoadGuard] gives up on it, staying quiet is better than
         * re-crashing the service.
         */
        internal fun haltReason(
            enabled: Boolean,
            voiceEnabled: Boolean,
            assets: Boolean,
            awake: Boolean,
            gates: WakeGates = WakeGates(),
        ): String? = when {
            !enabled -> REASON_OFF
            !voiceEnabled -> REASON_VOICE_OFF
            !assets -> REASON_MODEL
            !awake -> REASON_IGNITION
            !gates.spelled -> REASON_PHRASE
            gates.spotterTripped -> REASON_SPOTTER_TRIPPED
            else -> null
        }

        /**
         * Whether the driver switched phrases inside this process, which is the only event that entitles a
         * new phrase to a clean spotter guard. A process start answers no: the interrupted-load marks are
         * the sole evidence a native spotter build is what killed the previous one, and clearing them on
         * every start made the guard unreachable (Song Pro, 2026-12-23: three starts died 1.5-2 s after
         * "spotter build start", `interrupted_spotter_loads` never reached the trip threshold, and the
         * fourth start was only quiet because the boot watchdog had muted the whole voice pipeline).
         */
        internal fun phraseSwitch(prev: String?, now: String): Boolean = prev != null && prev != now

        /**
         * The phrase the loop listens for. The driver's own name wins when he asked for it and the
         * compiler can spell it; a blank name, a script this build has no table for, and a phrase that
         * runs too long all fall back to the preset he chose, which is what the settings page explains.
         */
        internal fun wakeWord(config: VoiceConfig, lexicon: WakeLexicon): WakeWord {
            val preset = WakeWords.byId(config.wakeWordId)
            if (!config.wakeWordFollowsName) return preset
            val name = config.agentName.trim()
            if (name.isEmpty()) return preset
            return (WakePhraseCompiler.compile(name, lexicon) as? WakeCompile.Spelled)
                ?.let { WakeWords.forName(it.phrase) }
                ?: preset
        }

        /**
         * Ignition, from whichever vehicle snapshot the service happens to hold. No snapshot yet means
         * listen: DiLink sleeps with the car anyway, and a wake word that stays dead because one CAN
         * field was unreadable is the worse failure.
         */
        internal fun ignitionOn(powerState: Int?): Boolean = (powerState ?: 1) >= 1

        /**
         * Whether anyone is in the car to be heard. Ignition is the primary answer, and a parked DM-i with
         * the screen lit is where it lies: this fleet reads `powerState=0` while the driver sits in the car
         * with the charging gun in and the head unit interactive (Song Pro RAGJ76, 2026-12-23 — the wake
         * snapshot of 23:39 said `reason=ignition_off` on a car that was awake, plugged in and playing
         * music). So the head unit's own interactive state opens the gate too; DiLink powers the unit down
         * with the car, which is the state the gate exists to keep the microphone out of.
         */
        internal fun awake(powerState: Int?, screenOn: Boolean): Boolean = ignitionOn(powerState) || screenOn

        /**
         * Pure decision behind [selfSpeaking]: given whether the engine is audible right now ([audible]),
         * the current monotonic time ([nowMs]), the tail deadline carried from the previous frame
         * ([quietUntilMs]) and the configured tail ([tailMs]), return the pair (still own-echo? , new
         * deadline). An audible frame restamps the deadline [tailMs] forward; a silent frame only drops
         * below the deadline once the tail has elapsed, so a reply's reverberant tail keeps the loop deaf.
         */
        internal fun selfEchoGate(
            audible: Boolean,
            nowMs: Long,
            quietUntilMs: Long,
            tailMs: Long,
        ): Pair<Boolean, Long> {
            val quietUntil = if (audible) nowMs + tailMs else quietUntilMs
            return (audible || nowMs < quietUntil) to quietUntil
        }
    }

    /** The awake half of the gate: the vehicle snapshot, or an interactive head unit behind it. */
    private fun awakeNow(): Boolean = awake(TrackingService.lastData.value?.powerState, screenInteractive())

    /** The stamp of the installed APK: its version code and the moment it landed on this unit, so a
     *  sideloaded rebuild that keeps the version code still reads as a new build (the rule [BootScribe]
     *  uses for the same reason). */
    @Suppress("DEPRECATION") // packageInfo(path, flags) is the only form on API 29
    private fun buildEpoch(ctx: Context): String = runCatching {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        "${info.versionCode}-${info.lastUpdateTime}"
    }.getOrDefault("")

    /**
     * Whether the screen is on and awake, cached for [SCREEN_POLL_MS]. [stillWanted] runs on every 100 ms
     * frame, and `PowerManager.isInteractive` is a binder call to the power service — a poll per frame buys
     * nothing when a screen state changes once in a drive.
     */
    private fun screenInteractive(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - screenSeenAt >= SCREEN_POLL_MS) {
            screenSeenAt = now
            screenOn = runCatching {
                (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == true
            }.getOrDefault(screenOn)
        }
        return screenOn
    }
}

/**
 * The two gates that belong to the phrase itself rather than to the car or the switch: whether the
 * shipped model can be told to listen for this phrase at all, and whether the spotter is still worth
 * building after the loads it died inside. Both default to "let it listen", because a pass that never
 * reached the phrase (wake off) has nothing to report about it.
 */
internal data class WakeGates(
    val spelled: Boolean = true,
    val spotterTripped: Boolean = false,
)
