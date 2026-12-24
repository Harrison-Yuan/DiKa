package com.dika.voice.input

/**
 * Ends a phrase that is already a complete command before the VAD's trailing silence has run out.
 *
 * Silero's `minSilenceDuration` is 0.8 s here, chosen deliberately against mid-sentence splits (field
 * defect APK 335), and every phrase pays it — including the «打开车窗» the driver finished half a second
 * ago. On a head unit whose recognizer answers in ~93 ms, that tail *is* the wait between the driver and
 * the car moving.
 *
 * So the tail is shortened only where it is cheap to be wrong. Two facts have to hold: the words heard so
 * far are a complete command — decided by the caller, which owns the command grammar and is the reason
 * this class knows nothing about it — and the cabin has been quiet for [quietTailMs] against the noise
 * floor the session already measures. A wrong call costs little: the session decodes every segment it is
 * given, so a driver who continued with «…然后关上天窗» has his second command arrive as the next phrase,
 * exactly as it does when he pauses between two commands today.
 * Pure: loudness in, decision out. Nothing here flushes or decodes — the caller owns the VAD.
 */
class CommandEndpointer(
    /** The caller's grammar: true when [text] is a complete command, not a prefix of a longer one. */
    private val complete: (String) -> Boolean,
    /** Silence that ends the phrase when the text is already a command (the VAD waits 800 ms). */
    private val quietTailMs: Long = QUIET_TAIL_MS,
    /** A frame this many times the floor, plus [quietMargin], is the cabin without the driver's voice. */
    private val quietRatio: Double = QUIET_RATIO,
    private val quietMargin: Double = QUIET_MARGIN_RMS,
) {
    private var text = ""
    private var quietMs = 0L
    // The grammar is asked once per new text, not once per frame: the quiet tail means every frame after
    // 350 ms would otherwise re-parse the same phrase for half a second.
    private var checked = ""
    private var isCommand = false

    /** The newest partial transcript of this phrase. A new word is proof of talking: the tail restarts. */
    fun onPartial(transcript: String) {
        if (transcript == text) return
        text = transcript
        quietMs = 0L
    }

    /**
     * One frame of a phrase the VAD still holds open. True means the caller should flush the VAD and
     * decode what it has.
     *
     * [floor] comes from [NoiseEndpointer], so the same number that decides a road-noise phrase end
     * decides this one — a car whose microphone runs hot gets judged against its own silence, not
     * against the 60 RMS of the car this threshold was measured on.
     */
    fun onFrame(rms: Double, frameMs: Long, floor: Double): Boolean {
        if (frameMs <= 0L) return false
        quietMs = if (rms < floor * quietRatio + quietMargin) quietMs + frameMs else 0L
        if (quietMs < quietTailMs || text.isBlank()) return false
        if (checked != text) {
            checked = text
            isCommand = complete(text)
        }
        return isCommand
    }

    /** The phrase is over: nothing carries into the next one, least of all a stale text. */
    fun reset() {
        text = ""
        quietMs = 0L
        checked = ""
        isCommand = false
    }

    companion object {
        /** 350 ms: past a comma-sized pause inside a word, short enough that the tail is not felt. */
        const val QUIET_TAIL_MS = 350L
        const val QUIET_RATIO = 1.25
        /** A near-silent cabin floors around 60 RMS; the margin keeps that quiet at quiet, not at speech. */
        const val QUIET_MARGIN_RMS = 40.0
    }
}
