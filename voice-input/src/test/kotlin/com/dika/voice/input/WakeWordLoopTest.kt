package com.dika.voice.input

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wake loop's ordering rules and the pre-roll buffer: what reaches the spotter, and what the
 * recogniser is handed when a phrase lands. No model and no microphone involved.
 */
class WakeWordLoopTest {

    @Test fun `the ring keeps the newest samples and drains them oldest first`() {
        val ring = FrameRing(6)
        ring.append(shortArrayOf(1, 2, 3))
        ring.append(shortArrayOf(4, 5, 6, 7))

        assertArrayEquals(shortArrayOf(2, 3, 4, 5, 6, 7), ring.drain())
        assertEquals(0, ring.size)
        assertArrayEquals(ShortArray(0), ring.drain())
    }

    @Test fun `the pre-roll is 600 ms of 16 kHz audio`() {
        assertEquals(9_600, WakeWordLoop.PRE_ROLL_SAMPLES)
        assertEquals(0, WakeWordLoop.newPreRoll().size)
    }

    @Test fun `a wake hands the pre-roll over once and counts`() = runTest {
        val ring = FrameRing(8)
        var handed: ShortArray? = null
        var feeds = 0
        val loop = WakeWordLoop(
            feed = { ++feeds == 2 },
            preRoll = ring,
            onWake = { handed = it },
        )

        loop.run(flowOf(shortArrayOf(1, 2), shortArrayOf(3, 4), shortArrayOf(5, 6)))

        assertArrayEquals(shortArrayOf(1, 2, 3, 4), handed)
        assertEquals(1, loop.wakeCount)
        // The ring keeps collecting after the hand-off: the frames that follow a wake are the start
        // of whatever the driver says next, and must not be lost.
        assertArrayEquals(shortArrayOf(5, 6), ring.drain())
    }

    @Test fun `frames never reach the spotter while the agent is audible`() = runTest {
        val ring = FrameRing(8)
        var feeds = 0
        val loop = WakeWordLoop(
            feed = { feeds++; false },
            preRoll = ring,
            onWake = { },
            selfSpeaking = { true },
        )

        loop.run(flowOf(shortArrayOf(1, 2), shortArrayOf(3, 4)))

        assertEquals(0, feeds)
        assertEquals(2, loop.droppedFrames)
        assertEquals(0, ring.size)
    }

    @Test fun `frames never reach the spotter when another session owns the mic`() = runTest {
        val ring = FrameRing(8)
        var feeds = 0
        val loop = WakeWordLoop(
            feed = { feeds++; false },
            preRoll = ring,
            onWake = { },
            allowed = { false },
        )

        loop.run(flowOf(shortArrayOf(1, 2)))

        assertEquals(0, feeds)
        assertEquals(1, loop.droppedFrames)
    }

    @Test fun `the gate needs both permission to listen and a silent speaker`() {
        assertTrue(WakeWordLoop.listening(allowed = true, selfSpeaking = false))
        assertFalse(WakeWordLoop.listening(allowed = false, selfSpeaking = false))
        assertFalse(WakeWordLoop.listening(allowed = true, selfSpeaking = true))
    }
}
