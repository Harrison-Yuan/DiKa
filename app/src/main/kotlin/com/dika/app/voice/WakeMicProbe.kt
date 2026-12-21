package com.dika.app.voice

import android.content.Context
import com.dika.app.diagnostics.BootScribe
import com.dika.voice.input.frameRms
import kotlin.math.roundToInt

/**
 * Energy probe for the wake microphone — the measurement half of the wake breakthrough.
 *
 * On cars whose stock assistant shares the system uid (android.uid.system, 1000) DiKa cannot take it
 * over: a `pm disable-user` of the running package or a force-stop acts on the whole process group and
 * kills DiKa with it ([com.dika.app.helper.isSystemSharedUid], Song Pro DM-i). So on those units the wake
 * loop opens its microphone RIGHT BESIDE the still-running assistant instead, betting that the mic is
 * shared rather than owned. One drive settles that bet, and this class is how we read the result without
 * a stick: it watches the frames the wake stream actually gets and reports the energy the app process
 * hears.
 *
 * The verdict the report has to make possible:
 *  - audible frames, or a real wake hit  → the mic is live and coexistence WORKS (verdict A — the
 *    takeover-free path ships as-is on such cars);
 *  - a flat, digitally-silent stream     → the firmware holds or mutes the mic from an ordinary app uid,
 *    so capture has to move into the privileged daemon (verdict C);
 *  - steady road noise with no speech band → inconclusive; judged from the carried samples by hand.
 *
 * Fed one [ShortArray] per 100 ms frame from the wake stream, on that stream's own coroutine. The
 * aggregate spans the whole process (one trip = one process), so it answers the drive in one report.
 * The actual upload needs a [Context], which the probe deliberately does not hold: the caller (the wake
 * runtime, via [flushIfDue] / [flush]) passes it, keeping this a pure, unit-testable state machine.
 * Measurement only — nothing here changes which frames reach the spotter.
 */
@Suppress("TooManyFunctions") // cohesive wake-mic measurement state machine
class WakeMicProbe(
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val lock = Any()

    /** The upload seam; overridable in tests so nothing leaves the JVM. */
    internal var reporter: (Context, String) -> Unit = { ctx, body -> BootScribe.wakeMicProbe(ctx, body) }

    /** True only while the wake loop is coexisting (system-uid car, no takeover). The report channel
     *  stays silent otherwise: an ordinary takeover needs no verdict. */
    @Volatile private var coexist = false

    /** Whole-process aggregate: one trip is one answer. */
    private var frames = 0L
    private var sumRms = 0.0
    private var maxRms = 0.0
    private var silentFrames = 0L
    private var liveFrames = 0L
    private var wakeHits = 0L
    private var firstFrameAtMs = 0L
    private var lastFrameAtMs = 0L

    /** An energy trace for the report: one level every [SAMPLE_STRIDE_MS], newest last, capped. */
    private val samples = ArrayDeque<String>()
    private var lastSampleAtMs = 0L

    /** Upload bookkeeping (the report itself is fired by the caller, which owns the Context). */
    private var lastReportAtMs = 0L
    private var framesSinceReport = 0L

    /** Whether the loop is in the coexistence branch; drives both the verdict and the report gate. */
    fun setCoexist(on: Boolean) = synchronized(lock) { coexist = on }

    /** One wake frame: fold its level into the aggregate and, on a stride, into the sample ring. */
    fun observe(frame: ShortArray) = synchronized(lock) {
        val rms = frameRms(frame)
        val now = clock()
        if (firstFrameAtMs == 0L) firstFrameAtMs = now
        lastFrameAtMs = now
        frames++
        framesSinceReport++
        sumRms += rms
        if (rms > maxRms) maxRms = rms
        if (rms <= SILENT_EPS) silentFrames++
        if (rms >= LIVE_EPS) liveFrames++
        if (now - lastSampleAtMs >= SAMPLE_STRIDE_MS) {
            lastSampleAtMs = now
            if (samples.size >= SAMPLES) samples.removeFirst()
            samples.addLast("t=+${now - firstFrameAtMs}ms rms=${rms.roundToInt()}")
        }
    }

    /** A spotter hit proves the mic carries speech better than any energy statistic can. */
    fun noteWake() = synchronized(lock) { wakeHits++ }

    /**
     * Fire a report if the coexistence verdict has fresh evidence and the throttle allows it: immediate
     * for the first frames of the trip, then at most one per [REPORT_MIN_GAP_MS]. No-op outside
     * coexistence. The caller runs this after feeding a frame; it never blocks (BootScribe uploads on
     * its own daemon thread).
     */
    fun flushIfDue(context: Context) {
        val body = synchronized(lock) {
            if (!coexist || framesSinceReport == 0L) return
            val now = clock()
            if (lastReportAtMs != 0L && now - lastReportAtMs < REPORT_MIN_GAP_MS) return
            lastReportAtMs = now
            framesSinceReport = 0L
            reportBodyLocked()
        }
        runCatching { reporter(context, body) }
    }

    /** The end-of-trip answer: report whatever the drive collected, ignoring the throttle. */
    fun flush(context: Context) {
        val body = synchronized(lock) {
            if (!coexist || frames == 0L) return
            reportBodyLocked()
        }
        runCatching { reporter(context, body) }
    }

    /** One line for the wake snapshot / diagnostic dump: the coexistence state and what the mic hears. */
    fun statusLine(): String = synchronized(lock) { statusLocked() }

    /**
     * The stable half of [statusLine] — the branch and whether the cabin has been heard at all. An
     * auto-report keys on this instead of the running frame/energy counters, which change every tick
     * and would make every snapshot look like a new state.
     */
    fun stateKey(): String = synchronized(lock) { "coexist=$coexist heard=${wakeHits > 0 || liveFrames > 0}" }

    /** The full report body: the status line plus the recent energy trace. */
    internal fun reportBody(): String = synchronized(lock) { reportBodyLocked() }

    private fun statusLocked(): String =
        "mic_probe coexist=$coexist frames=$frames span=${(lastFrameAtMs - firstFrameAtMs).coerceAtLeast(0)}ms " +
            "mean=${meanLocked().roundToInt()} peak=${maxRms.roundToInt()} " +
            "silent=${pctLocked(silentFrames)}% live=${pctLocked(liveFrames)}% hits=$wakeHits " +
            "verdict=${verdictLocked()}"

    private fun reportBodyLocked(): String = buildString {
        appendLine(statusLocked())
        samples.forEach { appendLine(it) }
    }

    private fun meanLocked(): Double = if (frames == 0L) 0.0 else sumRms / frames

    private fun pctLocked(part: Long): Int =
        if (frames == 0L) 0 else (100.0 * part / frames).roundToInt()

    /**
     * The coarse A/C read of the drive. A single wake hit or any real speech band settles it towards A;
     * an almost entirely silent stream is the C signature; only background noise stays for a human.
     */
    private fun verdictLocked(): String {
        if (frames < MIN_FRAMES) return "insufficient($frames)"
        return when {
            wakeHits > 0 || pctLocked(liveFrames) >= LIVE_PCT_A -> "A_live"
            pctLocked(silentFrames) >= SILENT_PCT_C -> "C_silent"
            else -> "review"
        }
    }

    companion object {
        /** A PCM16 frame at or below this level is digitally silent — a muted/held mic, not a quiet cabin. */
        internal const val SILENT_EPS = 30.0
        /** A frame at or above this level carries real sound (speech, honks), well over the noise floor. */
        internal const val LIVE_EPS = 300.0

        /** Frames needed before the verdict stops saying "insufficient" (≈2 s of listening). */
        internal const val MIN_FRAMES = 20L
        /** Share of audible frames that settles the bet towards coexistence working. */
        internal const val LIVE_PCT_A = 1.0
        /** Share of silent frames that settles the bet towards a held/muted mic. */
        internal const val SILENT_PCT_C = 98.0

        /** One trace point per this interval, for the report (a trip is minutes, not thousands of points). */
        internal const val SAMPLE_STRIDE_MS = 2_000L
        /** Trace points kept (the newest [SAMPLES] × [SAMPLE_STRIDE_MS]). */
        internal const val SAMPLES = 90

        /** Report throttle after the first frames of a coexistence trip. */
        internal const val REPORT_MIN_GAP_MS = 5 * 60 * 1000L
    }
}
