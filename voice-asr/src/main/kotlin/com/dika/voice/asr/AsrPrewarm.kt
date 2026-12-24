package com.dika.voice.asr

import com.dika.voice.models.StampVerdict

/**
 * What the start-up pre-warm has to check before it loads a model, and what it costs.
 *
 * The pre-warm exists to keep the model load off the driver's first voice press, but on this fleet it
 * had become the thing that delayed that press: the start path read every SHA-256 (~75-160 MB from the
 * head unit's eMMC) purely to decide whether warming was allowed, and the Song Pro field log of
 * 2026-12-23 measured `warm-wait ms=3939 / 4075 / 4134 / 3958 / 6298` against a recognition that itself
 * runs in 93 ms (p50 of 67 samples). Bytes nobody has touched since their hashes were written cannot
 * have started to corrupt themselves, so a [StampVerdict.MATCHING] answer is enough to proceed, and the
 * full read stays where integrity is genuinely in question — a tripped load guard, or a stamp that says
 * the file moved.
 *
 * [prewarmReadMs] is the attribution half: without a number per stage, the next field log says only
 * "warming took four seconds" and cannot say whether it was the disk read or the native load.
 */

/** True when the SHA-256 of these files still has something left to prove before a warm-up. */
fun prewarmNeedsHashCheck(verdicts: List<StampVerdict>): Boolean =
    verdicts.any { it != StampVerdict.MATCHING }

/** One warm-up's cost, split into the two things a driver actually feels differently. */
data class AsrPrewarmRead(
    /** Time spent reading hashes, 0 when the stamps said there was nothing to re-verify. */
    val verifyMs: Long,
    /** Time spent building the native recognizer and VAD. */
    val loadMs: Long,
)

/**
 * Runs [verify] only when [verdicts] say the files moved, then [load] — the shape the start-up path
 * needs, measured so the caller can report which half it waited on. [verify] is skipped (and reported
 * as 0 ms) on a matching stamp pair, which is every boot after the first one on an untouched install.
 */
suspend fun prewarmAsr(
    verdicts: List<StampVerdict>,
    clock: () -> Long = System::currentTimeMillis,
    verify: suspend () -> Boolean,
    load: suspend () -> Unit,
): AsrPrewarmRead {
    var verifyMs = 0L
    if (prewarmNeedsHashCheck(verdicts)) {
        val from = clock()
        val intact = verify()
        verifyMs = clock() - from
        // Files that will not survive their own hashes must not be handed to the native loader: an
        // aborting .onnx is exactly what the start-up path is guarded against.
        if (!intact) return AsrPrewarmRead(verifyMs = verifyMs, loadMs = 0L)
    }
    val loadFrom = clock()
    load()
    return AsrPrewarmRead(verifyMs = verifyMs, loadMs = clock() - loadFrom)
}
