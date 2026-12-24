package com.dika.voice.asr

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bounds on partial decoding, which exist because an offline model has no state to carry from one
 * partial to the next: every partial re-decodes the whole phrase, so an uncapped 500 ms cadence makes the
 * work grow with the square of how long the driver talks — on the cores the always-on wake word needs.
 *
 * 1600 samples is one 100 ms frame at the engine's 16 kHz; the step is in samples too.
 */
class IncrementalDecoderTest {

    private val frame = 1600

    private class Recorder {
        val sizes = mutableListOf<Int>()
        var text = "打开"
        suspend fun call(samples: FloatArray): String {
            sizes += samples.size
            return text
        }
    }

    @Test fun `the first partial waits for a full step and sees every sample heard`() = runTest {
        val seen = Recorder()
        val decoder = IncrementalDecoder(stepSamples = 4 * frame, maxSpeechSamples = 100 * frame, decode = seen::call)

        repeat(3) { assertNull(decoder.onFrame(FloatArray(frame))) }
        assertEquals("打开", decoder.onFrame(FloatArray(frame)))

        assertEquals(listOf(4 * frame), seen.sizes)
    }

    @Test fun `the cadence stays plain inside the dense window`() = runTest {
        val seen = Recorder()
        val decoder = IncrementalDecoder(
            stepSamples = 2 * frame,
            denseSamples = 6 * frame,
            maxSpeechSamples = 1_000 * frame,
            decode = seen::call,
        )

        repeat(6) { decoder.onFrame(FloatArray(frame)) }

        // A command is spoken here, so nothing is skipped: 500 ms of speech, one decode.
        assertEquals(listOf(2 * frame, 4 * frame, 6 * frame), seen.sizes)
    }

    @Test fun `each interval doubles past the dense window, up to four base steps`() = runTest {
        val seen = Recorder()
        val decoder = IncrementalDecoder(
            stepSamples = 2 * frame,
            denseSamples = frame,
            maxSpeechSamples = 1_000 * frame,
            decode = seen::call,
        )

        // One frame is the whole dense window here, so from the first decode the steps run 2, 4, 8, 8
        // (capped at four base steps) and the buffers they read are 2, 6, 14, 22 frames.
        repeat(2) { decoder.onFrame(FloatArray(frame)) }
        repeat(4) { decoder.onFrame(FloatArray(frame)) }
        repeat(8) { decoder.onFrame(FloatArray(frame)) }
        repeat(8) { decoder.onFrame(FloatArray(frame)) }

        assertEquals(listOf(2 * frame, 6 * frame, 14 * frame, 22 * frame), seen.sizes)
    }

    @Test fun `past the speech cap the decoder stops and says so`() = runTest {
        val seen = Recorder()
        val decoder = IncrementalDecoder(stepSamples = frame, maxSpeechSamples = 3 * frame, decode = seen::call)

        // The cap is exceeded only past it: three frames of 1600 are exactly the cap, and still decoded.
        repeat(3) { decoder.onFrame(FloatArray(frame)) }
        val before = seen.sizes.size
        assertFalse(decoder.exhausted)

        repeat(10) { decoder.onFrame(FloatArray(frame)) }

        assertTrue(decoder.exhausted)
        assertEquals("no decode after the cap", before, seen.sizes.size)
    }

    @Test fun `an unchanged transcript is not emitted twice`() = runTest {
        val seen = Recorder()
        val decoder = IncrementalDecoder(
            stepSamples = frame,
            denseSamples = 30 * frame,
            maxSpeechSamples = 100 * frame,
            decode = seen::call,
        )

        // Inside the dense window every frame is decoded, and the model keeps answering with the same
        // words: the screen is shown the phrase once.
        val emitted = List(12) { decoder.onFrame(FloatArray(frame)) }.filterNotNull()

        assertEquals(12, seen.sizes.size)
        assertEquals(listOf("打开"), emitted)
    }

    @Test fun `a blank decode is not a transcript`() = runTest {
        val decoder = IncrementalDecoder(stepSamples = frame, maxSpeechSamples = 100 * frame) { "" }

        assertNull(decoder.onFrame(FloatArray(frame)))
    }

    @Test fun `a new phrase restarts the cadence, the cap and the text`() = runTest {
        val seen = Recorder()
        val decoder = IncrementalDecoder(stepSamples = frame, maxSpeechSamples = 2 * frame, decode = seen::call)

        // Three frames past a two-frame cap: exhausted, and at a doubled step besides.
        repeat(3) { decoder.onFrame(FloatArray(frame)) }
        assertTrue(decoder.exhausted)

        decoder.reset()

        assertFalse(decoder.exhausted)
        val afterReset = seen.sizes.size
        decoder.onFrame(FloatArray(frame))
        assertEquals("the step restarted with the phrase", listOf(frame), seen.sizes.drop(afterReset))
    }
}
