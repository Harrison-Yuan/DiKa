package com.dika.voice.input

import kotlinx.coroutines.flow.Flow

/**
 * The last [capacitySamples] microphone frames, oldest first.
 *
 * The spotter only reports a hit some hundreds of milliseconds after the phrase was spoken, so by the
 * time we open a recogniser session the driver may already have started the command. Handing it this
 * buffer instead of starting from the hit is what keeps «嗨迪卡 打开车窗» from losing «打».
 */
class FrameRing(private val capacitySamples: Int) {
    private val buf = ShortArray(capacitySamples)
    private var end = 0
    private var filled = 0

    fun append(frame: ShortArray) {
        for (sample in frame) {
            buf[end] = sample
            end = (end + 1) % capacitySamples
            if (filled < capacitySamples) filled++
        }
    }

    /** Everything held so far, oldest first, and the buffer is empty afterwards. */
    fun drain(): ShortArray {
        if (filled == 0) return ShortArray(0)
        val out = ShortArray(filled)
        val start = (end - filled + capacitySamples) % capacitySamples
        for (i in 0 until filled) out[i] = buf[(start + i) % capacitySamples]
        filled = 0
        end = 0
        return out
    }

    val size: Int get() = filled
}

/**
 * Turns microphone frames into wake events. It owns no resource: the caller hands it a frame flow
 * (the mic, once the single-owner capture exists) and a callback, and keeps [allowed] false while a
 * push-to-talk or steering-key session holds the mic.
 *
 * [feed] is the spotter behind an interface so the ordering rules here are testable without a model:
 * frames are dropped while the agent itself is audible (its own wake phrase coming back through the
 * speakers would restart the session that just started), every other frame goes to both the pre-roll
 * and the spotter, and a hit hands over the pre-roll exactly once.
 */
class WakeWordLoop(
    private val feed: (ShortArray) -> Boolean,
    private val preRoll: FrameRing,
    private val onWake: (ShortArray) -> Unit,
    private val allowed: () -> Boolean = { true },
    private val selfSpeaking: () -> Boolean = { false },
) {
    /** Wakes reported and frames dropped, for the diagnostic dump. */
    var wakeCount = 0
        private set
    var droppedFrames = 0
        private set

    /** Consumes frames until the flow ends or the coroutine is cancelled. */
    suspend fun run(frames: Flow<ShortArray>) {
        frames.collect { frame ->
            if (!listening(allowed(), selfSpeaking())) {
                droppedFrames++
                return@collect
            }
            preRoll.append(frame)
            if (feed(frame)) {
                wakeCount++
                onWake(preRoll.drain())
            }
        }
    }

    companion object {
        /** 600 ms covers the spotter's reporting lag plus the driver's pause before the command. */
        const val PRE_ROLL_MS = 600L
        const val SAMPLE_RATE = 16_000
        const val PRE_ROLL_SAMPLES = (PRE_ROLL_MS * SAMPLE_RATE / 1000).toInt()

        fun newPreRoll(): FrameRing = FrameRing(PRE_ROLL_SAMPLES)

        /** Frames reach the spotter only while the loop is allowed to listen and nobody is speaking. */
        fun listening(allowed: Boolean, selfSpeaking: Boolean): Boolean = allowed && !selfSpeaking
    }
}
