package com.dika.voice.asr

import com.dika.voice.models.StampVerdict
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the start-up pre-warm may skip, and what it has to account for.
 *
 * The field shape these tests hold: every boot used to read ~230 MB of SHA-256 before the recognizer was
 * allowed to load, and the Song Pro paid for that with the driver's first voice press
 * (`warm-wait ms=3939..6298`, 2026-12-23) on a car whose recognition takes 93 ms.
 */
class AsrPrewarmTest {

    @Test fun `untouched files need no hash read`() {
        assertFalse(prewarmNeedsHashCheck(listOf(StampVerdict.MATCHING, StampVerdict.MATCHING)))
    }

    @Test fun `one moved byte sends the warm-up back to the hashes`() {
        assertTrue(prewarmNeedsHashCheck(listOf(StampVerdict.MATCHING, StampVerdict.CHANGED)))
        assertTrue(prewarmNeedsHashCheck(listOf(StampVerdict.UNKNOWN)))
    }

    /** A recovery run has just read the hashes itself; asking it to do it again is pure delay. */
    @Test fun `no verdicts at all means the files are already verified`() {
        assertFalse(prewarmNeedsHashCheck(emptyList()))
    }

    @Test fun `a matching warm-up loads without verifying anything`() = runTest {
        var verified = 0
        var loaded = 0

        val read = prewarmAsr(
            verdicts = listOf(StampVerdict.MATCHING, StampVerdict.MATCHING),
            clock = { 0L },
            verify = { verified++; true },
            load = { loaded++ },
        )

        assertEquals(0, verified)
        assertEquals(1, loaded)
        assertEquals(AsrPrewarmRead(verifyMs = 0L, loadMs = 0L), read)
    }

    @Test fun `a changed file is verified first, and both halves are measured`() = runTest {
        // verify starts at 1000 and ends at 1800; the load then runs 1800 -> 2300.
        val ticks = ArrayDeque(listOf(1000L, 1800L, 1800L, 2300L))
        val order = mutableListOf<String>()

        val read = prewarmAsr(
            verdicts = listOf(StampVerdict.CHANGED),
            clock = { ticks.removeFirst() },
            verify = { order += "verify"; true },
            load = { order += "load" },
        )

        assertEquals(listOf("verify", "load"), order)
        assertEquals(AsrPrewarmRead(verifyMs = 800L, loadMs = 500L), read)
    }

    /** The pre-warm exists to load files that are good; a failing check must not reach native code. */
    @Test fun `files that fail their hashes are never loaded`() = runTest {
        var loaded = false
        val ticks = ArrayDeque(listOf(100L, 900L))

        val read = prewarmAsr(
            verdicts = listOf(StampVerdict.UNKNOWN),
            clock = { ticks.removeFirst() },
            verify = { false },
            load = { loaded = true },
        )

        assertFalse(loaded)
        assertEquals(AsrPrewarmRead(verifyMs = 800L, loadMs = 0L), read)
        assertTrue(ticks.isEmpty())
    }
}
