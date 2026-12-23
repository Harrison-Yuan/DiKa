package com.dika.voice.tts

import com.dika.voice.core.VoiceSettingsKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsTuningTest {

    // Linear maps with a floor and a ceiling, and a clamped speed.
    @Test
    fun `noiseScale, noiseScaleW and speed map inside the range and clamp at both ends`() {
        val cases = listOf(
            Triple("noiseScale default", 0.675f, TtsTuning.noiseScale(VoiceSettingsKeys.DEFAULT_LIVELINESS)),
            Triple("noiseScale floor 0", 0.50f, TtsTuning.noiseScale(0)),
            Triple("noiseScale ceiling 100", 0.85f, TtsTuning.noiseScale(100)),
            Triple("noiseScale below zero", 0.50f, TtsTuning.noiseScale(-10)),
            Triple("noiseScale above 100", 0.85f, TtsTuning.noiseScale(150)),
            Triple("noiseScaleW default", 0.775f, TtsTuning.noiseScaleW(VoiceSettingsKeys.DEFAULT_LIVELINESS)),
            Triple("noiseScaleW floor 0", 0.60f, TtsTuning.noiseScaleW(0)),
            Triple("noiseScaleW ceiling 100", 0.95f, TtsTuning.noiseScaleW(100)),
            Triple("speed inside the range", 1.0f, TtsTuning.speed(1.0f)),
            Triple("speed below the minimum 0.7x", 0.7f, TtsTuning.speed(0.3f)),
            Triple("speed above the maximum 1.4x", 1.4f, TtsTuning.speed(2.0f)),
        )
        for ((label, expected, actual) in cases) assertEquals("case: $label", expected, actual, 0.0001f)
    }

    /**
     * The reason the curves moved: at the default slider position the model must sit on the values its
     * authors published (piper and every sherpa-onnx example use 0.667 / 0.8). The old single curve gave
     * 0.398 / 0.398 there, which compresses phoneme durations — the "囫囵" of the owner report.
     */
    @Test
    fun `the default slider position lands on the reference VITS noise scales`() {
        assertEquals(0.667f, TtsTuning.noiseScale(VoiceSettingsKeys.DEFAULT_LIVELINESS), 0.02f)
        assertEquals(0.80f, TtsTuning.noiseScaleW(VoiceSettingsKeys.DEFAULT_LIVELINESS), 0.03f)
        assertTrue(
            "duration variability must stay above the timbre one",
            TtsTuning.noiseScaleW(VoiceSettingsKeys.DEFAULT_LIVELINESS) >
                TtsTuning.noiseScale(VoiceSettingsKeys.DEFAULT_LIVELINESS),
        )
    }

    /** Offline synthesis cannot be rushed the way time-stretched playback can: past the cap the small
     *  VITS checkpoint shortens vowels instead of pauses and stops being intelligible. */
    @Test
    fun `the offline speed cap stops below the slider's top`() {
        val cases = listOf(
            Triple("1.0x stays", 1.0f, TtsTuning.offlineSpeed(1.0f)),
            Triple("slow end passes through", 0.8f, TtsTuning.offlineSpeed(0.8f)),
            Triple("floor still clamps", 0.7f, TtsTuning.offlineSpeed(0.3f)),
            Triple("top of the slider is capped", TtsTuning.OFFLINE_SPEED_MAX, TtsTuning.offlineSpeed(1.4f)),
            Triple("garbage above it is capped too", TtsTuning.OFFLINE_SPEED_MAX, TtsTuning.offlineSpeed(3f)),
        )
        for ((label, expected, actual) in cases) assertEquals("case: $label", expected, actual, 0.0001f)
        assertTrue(TtsTuning.OFFLINE_SPEED_MAX < 1.4f)
    }
}
