package com.dika.voice.tts

/**
 * Pure mapping from the Settings sliders to sherpa-onnx VITS synthesis parameters. Kept separate from
 * [SherpaTtsEngine] so the mapping itself is unit-testable without the JNI-backed OfflineTts.
 *
 * The two curves are centered on the values the VITS authors ship (noise_scale 0.667, noise_scale_w 0.8
 * in piper, and the same pair in every sherpa-onnx example): those are what a checkpoint was TRAINED to
 * sound right at. Driving both down to ~0.4 — which is what the old single curve did at the default
 * slider position — shortens and evens out phoneme durations, and on the 8 kHz AISHELL-3 model that is
 * exactly the "囫囵吞字" the owner report describes (2026-12-23): the vowels get squeezed, the
 * consonants stop separating, and the more you listen the more it sounds rushed.
 */
object TtsTuning {
    // UI "活人感" 0..100 -> noiseScale 0.50..0.85. Midpoint 50 -> 0.675 ≈ the piper/sherpa default 0.667.
    fun noiseScale(liveliness: Int): Float = 0.50f + 0.0035f * liveliness.coerceIn(0, 100)

    /**
     * noiseScaleW is the DURATION variability, not the timbre one: it is what decides whether a syllable
     * gets its full length. 0.60..0.95, midpoint 50 -> 0.775 ≈ the reference 0.8. It deliberately does
     * not share [noiseScale]'s curve — one slider, but the two parameters do different jobs and a flat
     * value on this one is what makes speech mumble.
     */
    fun noiseScaleW(liveliness: Int): Float = 0.60f + 0.0035f * liveliness.coerceIn(0, 100)

    /** UI "速度" 0.7x..1.4x, passed straight to sherpa `generate(speed=)` (sherpa speed = 1/lengthScale). */
    fun speed(rate: Float): Float = rate.coerceIn(0.7f, 1.4f)

    /**
     * The ceiling an offline VITS model is asked to speak at.
     *
     * Above ~1.15 a small VITS checkpoint does not shorten pauses, it shortens the vowels, and the
     * result stops being intelligible at the 8 kHz end. So the offline path takes the same slider but
     * stops short of the top of it; online voices, which are time-stretched instead of re-synthesized,
     * keep the full range.
     */
    fun offlineSpeed(rate: Float): Float = rate.coerceIn(0.7f, OFFLINE_SPEED_MAX)

    /** Where [offlineSpeed] stops. See its doc. */
    const val OFFLINE_SPEED_MAX = 1.15f
}
