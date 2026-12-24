package com.dika.app.platform

/**
 * How the voice pipeline shares this head unit's CPU.
 *
 * Every number in here exists because a per-feature default, chosen while that feature was being
 * written, adds up to more threads than the car has: the recognizer asked for four (a desktop
 * measurement, wrong for this fleet), the offline TTS for two and the keyword spotter for one — and the
 * spotter is not a session, it runs the whole ignition, because a wake word the driver missed is a
 * feature that silently stopped existing (Song Pro, 2026-12-23). The car's own assistant also runs
 * beside us under another uid and cannot be displaced.
 *
 * So the budget comes from what the pipeline has to do at once, not from what one model measures best
 * in isolation:
 *  - recognition is not the bottleneck — the field log puts a decode at 93 ms p50 of 67 samples, while
 *    the first voice press waited 4-6 s on the start-up path, which is the thing that was fixed;
 *  - an over-threaded transformer decode on a big.LITTLE part spreads onto the little cores and
 *    contends with the spotter, and the cost shows up as a missed wake, not as a slow transcript.
 */
object VoiceThreadBudget {

    /** Threads for one recognizer: two of the big cores, the little cluster left to the car. */
    fun recognizerThreads(cores: Int = Runtime.getRuntime().availableProcessors()): Int = when {
        cores >= 12 -> 4
        cores >= 4 -> 2
        else -> 1
    }
}
