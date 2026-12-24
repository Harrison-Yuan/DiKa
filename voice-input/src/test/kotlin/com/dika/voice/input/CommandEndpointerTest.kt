package com.dika.voice.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ending a phrase that is already a command, without waiting out the VAD's 800 ms tail.
 *
 * The risk this class carries is cutting a driver off mid-sentence, so these are mostly tests that it
 * keeps quiet: until the words parse as a command, until the cabin has actually gone quiet, and until the
 * phrase has been long enough to be a word rather than a cough. The quiet judgement is relative to the
 * noise floor the session measured, which is what makes one set of numbers work in a parked car and on
 * the highway (field log 2026-11-15: ~60 RMS quiet, ~420 RMS at speed).
 *
 * Frames are 100 ms each, as the capture loop delivers them.
 */
class CommandEndpointerTest {

    private val frameMs = 100L

    /** A cabin whose floor is 60 RMS: quiet speech sits far above it, silence near it. */
    private val floor = 60.0

    private fun gate(
        command: Boolean = true,
        asks: (() -> Unit)? = null,
    ) = CommandEndpointer(complete = { _ -> command.also { asks?.invoke() } })

    @Test fun `a complete command ends after its own short tail of quiet`() {
        val gate = gate()
        gate.onPartial("打开车窗")

        repeat(3) { assertFalse(gate.onFrame(50.0, frameMs, floor)) }
        assertTrue("the fourth quiet frame passes 350 ms", gate.onFrame(50.0, frameMs, floor))
    }

    @Test fun `a phrase that is not a command waits for the VAD as it always did`() {
        val gate = gate(command = false)
        gate.onPartial("打开那个就是")

        repeat(30) { assertFalse(gate.onFrame(50.0, frameMs, floor)) }
    }

    @Test fun `no text means nothing to judge, and no call into the grammar`() {
        var asks = 0
        val gate = gate(asks = { asks++ })

        repeat(30) { assertFalse(gate.onFrame(50.0, frameMs, floor)) }
        assertEquals(0, asks)
    }

    @Test fun `a frame of voice restarts the silence`() {
        val gate = gate()
        gate.onPartial("打开车窗")
        repeat(3) { gate.onFrame(50.0, frameMs, floor) }

        assertFalse("the driver started speaking again", gate.onFrame(4000.0, frameMs, floor))
        assertFalse(gate.onFrame(50.0, frameMs, floor))
        assertFalse(gate.onFrame(50.0, frameMs, floor))
        assertFalse(gate.onFrame(50.0, frameMs, floor))
        assertTrue(gate.onFrame(50.0, frameMs, floor))
    }

    @Test fun `loud road noise keeps the phrase open`() {
        val gate = gate()
        gate.onPartial("打开车窗")

        // Highway: the floor itself is 420 RMS, and the driver's voice sits above it.
        repeat(30) { assertFalse(gate.onFrame(1500.0, frameMs, 420.0)) }
    }

    @Test fun `a hot microphone still judges against its own silence`() {
        val gate = gate()
        gate.onPartial("打开车窗")

        // A car whose floor reads 1000: frames at 1100 are its silence, not 40 RMS against a 60 floor.
        repeat(3) { assertFalse(gate.onFrame(1100.0, frameMs, 1000.0)) }
        assertTrue(gate.onFrame(1100.0, frameMs, 1000.0))
    }

    @Test fun `the grammar is asked once per text, not once per frame`() {
        var asks = 0
        val gate = gate(asks = { asks++ })
        gate.onPartial("打开车窗")

        repeat(10) { gate.onFrame(50.0, frameMs, floor) }
        assertEquals(1, asks)

        gate.onPartial("打开车窗天窗")
        repeat(10) { gate.onFrame(50.0, frameMs, floor) }
        assertEquals(2, asks)
    }

    @Test fun `the same text again does not restart the silence`() {
        val gate = gate()
        gate.onPartial("打开车窗")
        repeat(3) { gate.onFrame(50.0, frameMs, floor) }

        gate.onPartial("打开车窗")
        assertTrue("an unchanged partial is not evidence of talking", gate.onFrame(50.0, frameMs, floor))
    }

    @Test fun `a closed phrase carries nothing into the next one`() {
        val gate = gate()
        gate.onPartial("打开车窗")
        repeat(4) { gate.onFrame(50.0, frameMs, floor) }

        gate.reset()

        assertFalse("the next phrase needs its own words and its own silence", gate.onFrame(50.0, frameMs, floor))
    }

    @Test fun `a frame with no time in it is not a frame`() {
        val gate = gate()
        gate.onPartial("打开车窗")

        assertFalse(gate.onFrame(50.0, 0L, floor))
    }
}
