package com.dika.app.diagnostics

/**
 * The fault domain the unit was operating in at a given moment.
 *
 * Not a clock window: a car's usage is not stable by hour (weekdays against weekends, city against
 * highway, seasonal charging), and this repository holds no fleet data about when faults actually
 * happen -- the site's logs live in a runtime `DATA_DIR` nobody here has read. So "when are logs
 * most useful" is answered from what the app genuinely knows: which subsystem was busy.
 *
 * Every value here is derived from a signal the app already records for its own purposes, so this
 * costs nothing to observe.
 */
enum class CapturePhase {
    /** Nothing fault-relevant was running. A log taken here is mostly idle-framework noise. */
    IDLE,

    /** Inside a TTS utterance (or its grace window). The domain where `SHERPA_ONNX_EXIT(-1)` kills
     *  the process from C++, and where the audio HAL and focus arbitration leave logs TraceJournal
     *  cannot see. */
    SPEECH,

    /** Just after a vehicle write was issued. The BYD service's raw rejection of a window/seat/HVAC
     *  command exists only in logcat -- `vehicle_write_log` keeps the outcome, not the reason. */
    VEHICLE_WRITE,

    /** Around the keyword spotter's native constructor: the only place the wake model is loaded, and
     *  the one native call in the app that ends the process with no Java stack and no tombstone
     *  (2026-12, six owners: `W/sherpa-onnx`, then `has died: fore TOP`). Kept as its own narrow
     *  window so the snapshot captured before the build names that domain in the next report. */
    SPOTTER,

    /** The opening stretch of a process, where the wake loop, the ADB helper and the profile
     *  resolution either come up or do not. */
    BOOT,
}

/**
 * Resolves the current [CapturePhase] from short-lived activity stamps.
 *
 * The stamps are deliberately in-memory only. Each grace window is seconds long, so a process death
 * makes the previous values worthless -- persisting them would add disk writes on every voice
 * utterance and every window command (the exact resource this whole feature is trying not to spend)
 * in exchange for state that must be discarded on restart anyway. Durable counting lives in
 * [FaultAttribution] instead, on the rare event that actually matters.
 */
object CaptureWindow {

    /** How long after the last observed event a domain still counts as active. A fault that lands one
     *  second after TTS finished belongs to the speech path; a minute later, it does not. */
    data class Windows(
        val speechMs: Long = 12_000L,
        val writeMs: Long = 6_000L,
        val spotterMs: Long = 30_000L,
        val bootMs: Long = 90_000L,
    )

    /** Domains where TraceJournal structurally cannot see the cause: speech (native TTS exit), writes
     *  (the BYD service's refusal) and the spotter build (native keyword-spotter load). Charging and
     *  boot stay out until the attribution counters say otherwise. */
    private val ARMED = setOf(CapturePhase.SPEECH, CapturePhase.VEHICLE_WRITE, CapturePhase.SPOTTER)

    @Volatile private var speechActiveUntil = 0L
    @Volatile private var writeActiveUntil = 0L
    @Volatile private var spotterActiveUntil = 0L

    /**
     * True between an utterance's start and its finish. The deadline alone would be wrong: a
     * read-aloud of a long answer runs well past any grace window, and `SHERPA_ONNX_EXIT(-1)` landing
     * in the middle of it is exactly the fault this domain exists to catch -- so it must still read as
     * speech, not as whatever short window had just expired.
     */
    @Volatile private var speechInFlight = false

    /** Wall time of the current process start; 0 until [noteProcessStart] runs. */
    @Volatile private var processStartAt = 0L

    fun noteProcessStart(atMs: Long) {
        processStartAt = atMs
    }

    /** Called when an utterance begins. Held open until [noteSpeechEnd], plus a trailing grace. */
    fun noteSpeechBegin(nowMs: Long, expectedMs: Long = 0L) {
        speechInFlight = true
        speechActiveUntil = nowMs + maxOf(expectedMs, 0L) + WINDOWS.speechMs
    }

    fun noteSpeechEnd(nowMs: Long) {
        speechInFlight = false
        speechActiveUntil = nowMs + WINDOWS.speechMs
    }

    fun noteVehicleWrite(nowMs: Long) {
        writeActiveUntil = nowMs + WINDOWS.writeMs
    }

    /** Called just before the keyword spotter's native constructor: opens the spotter window. A build
     *  that returns normally reuses or drops the window; one that kills the process leaves its
     *  pre-build snapshot and phase behind. */
    fun noteSpotterBuild(nowMs: Long) {
        spotterActiveUntil = nowMs + WINDOWS.spotterMs
    }

    internal val WINDOWS = Windows()

    /**
     * The domain active at [now]. More specific first: the boot window spans minutes and would
     * otherwise mask the seconds-long write window that is the whole point.
     */
    internal fun phaseAt(now: Long, windows: Windows = WINDOWS): CapturePhase = when {
        speechInFlight || now <= speechActiveUntil -> CapturePhase.SPEECH
        now <= writeActiveUntil -> CapturePhase.VEHICLE_WRITE
        now <= spotterActiveUntil -> CapturePhase.SPOTTER
        processStartAt > 0L && now - processStartAt <= windows.bootMs -> CapturePhase.BOOT
        else -> CapturePhase.IDLE
    }

    /** Whether a raw-logcat window is worth having open right now. */
    fun armed(phase: CapturePhase): Boolean = phase in ARMED

    /** Single line for a report: which domain was live, and whether we would want logs from it. */
    fun describe(phase: CapturePhase): String =
        "phase=${phase.name.lowercase()} armed_logcat=${armed(phase)}"

    /** Test seam: the stamps are process-global, and a suite must not inherit another test's window. */
    internal fun reset() {
        speechActiveUntil = 0L
        writeActiveUntil = 0L
        spotterActiveUntil = 0L
        speechInFlight = false
        processStartAt = 0L
    }
}
