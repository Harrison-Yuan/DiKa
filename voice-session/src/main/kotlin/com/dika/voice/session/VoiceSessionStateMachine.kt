package com.dika.voice.session

import com.dika.voice.core.VoiceState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Owns the observable voice-session state: [state] / [listening], session busy gating, the
 * terminal-state auto-reset, and the orb dialog clear timer. [VoiceController] keeps the
 * capture/ASR/agent orchestration; this class is the single place where UI state transitions
 * happen, with a small enough surface to unit-test without any audio or Android runtime.
 */
@Suppress("TooManyFunctions") // cohesive state-machine surface, kept together for a single owner
internal class VoiceSessionStateMachine(
    private val scope: CoroutineScope,
    private val speaking: () -> StateFlow<Boolean>,
) {
    val mutableState = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state: StateFlow<VoiceState> = mutableState.asStateFlow()
    val mutableListening = MutableStateFlow(false)
    val listening: StateFlow<Boolean> = mutableListening.asStateFlow()

    private val busy = AtomicBoolean(false)

    // After a terminal state (Done/NotUnderstood/Blocked) the voice UI state auto-returns to Idle.
    // resetGen invalidates a pending reset once a newer session owns the state machine.
    private var resetJob: Job? = null
    private val resetGen = AtomicInteger(0)
    internal var idleResetDelayMs: Long = IDLE_RESET_DELAY_MS

    // Orb dialog clear timer: waits out the spoken answer, then hides the dialog after a dwell.
    private var clearJob: Job? = null
    internal var dialogClearDelayMs: Long = DIALOG_CLEAR_MS
    internal var clearDialogHook: () -> Unit = {}

    fun sessionActive(): Boolean = mutableListening.value || busy.get()

    /** Claims the single-flight session slot; false when another session/branch already holds it. */
    fun acquireBusy(): Boolean = busy.compareAndSet(false, true)

    fun releaseBusy() {
        busy.set(false)
    }

    fun showListening() {
        mutableState.value = VoiceState.Listening
    }

    fun showThinking() {
        mutableState.value = VoiceState.Thinking
    }

    fun show(state: VoiceState) {
        mutableState.value = state
    }

    fun setListening(listening: Boolean) {
        mutableListening.value = listening
    }

    /** Session teardown in one transition: listening stops and the UI returns to Idle. */
    fun endSession() {
        mutableListening.value = false
        mutableState.value = VoiceState.Idle
    }

    /** Schedule the terminal state's fall-back to Idle. A reset only fires if its generation is
     *  still current and no session is active, so it can never clobber a newer session's state. */
    fun scheduleIdleReset() {
        val gen = resetGen.incrementAndGet()
        resetJob?.cancel()
        resetJob = scope.launch {
            delay(idleResetDelayMs)
            if (resetGen.get() == gen && !busy.get()) {
                mutableState.value = VoiceState.Idle
            }
        }
    }

    /** Arms the orb-dialog clear after a terminal answer: waits out the spoken answer (immediate
     *  if TTS is off/idle), then hides the dialog block after a dwell. Cancels any previously
     *  armed clear so only the latest answer's timer runs. */
    fun scheduleClear(text: String, spoken: Boolean) {
        clearJob?.cancel()
        clearJob = scope.launch {
            speaking().first { !it }
            delay(readingDwellMs(text, spoken))
            clearDialogHook()
        }
    }

    /** Cancels a pending orb-dialog clear so a new utterance keeps the block on screen. */
    fun cancelScheduledClear() {
        clearJob?.cancel()
    }

    /** How long the dialog block stays after the answer is on screen. Spoken answers use the
     *  fixed dwell; unspoken long answers stay up long enough to read (bounded). */
    fun readingDwellMs(text: String, spoken: Boolean): Long =
        if (spoken) dialogClearDelayMs
        else (text.length * DIALOG_READ_MS_PER_CHAR).coerceIn(dialogClearDelayMs, DIALOG_READ_MAX_MS)

    companion object {
        // Dwell on a terminal state before auto-returning to Idle.
        private const val IDLE_RESET_DELAY_MS = 1200L

        // Dwell before the orb dialog block is cleared, measured from spoken-answer end.
        private const val DIALOG_CLEAR_MS = 6_000L

        // Reading dwell for an unspoken answer: ~1000 chars/min, hard cap so it never squats.
        private const val DIALOG_READ_MS_PER_CHAR = 60L
        private const val DIALOG_READ_MAX_MS = 30_000L
    }
}
