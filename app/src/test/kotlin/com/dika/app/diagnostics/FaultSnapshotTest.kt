package com.dika.app.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaultSnapshotTest {

    /**
     * The capture costs a spawned `logcat` process and a few KB of flash on a head unit short of both, so
     * a write the bus refuses on every beat must read the buffer once, not per refusal. It is throttled
     * apart from [FaultBudget], which budgets bytes on the wire: a capture sends nothing.
     */
    @Test fun `a capture waits out its cooldown and a day caps the total`() {
        val now = 1_766_000_000_000L
        val day = FaultBudget.dayOf(now)
        assertTrue("first capture of a unit's life", FaultSnapshot.captureDue(0L, 0, 0L, now))
        assertFalse("inside the cooldown", FaultSnapshot.captureDue(
            now - FaultSnapshot.CAPTURE_COOLDOWN_MS + 1, 1, day, now))
        assertTrue("cooldown elapsed", FaultSnapshot.captureDue(
            now - FaultSnapshot.CAPTURE_COOLDOWN_MS, 1, day, now))
        assertFalse("day's allowance spent", FaultSnapshot.captureDue(
            now - 60_000, FaultSnapshot.CAPTURE_MAX_PER_DAY, day, now))
        assertTrue("a rolled-over day starts clean", FaultSnapshot.captureDue(
            now - 60_000, FaultSnapshot.CAPTURE_MAX_PER_DAY, day - 1, now))
    }

    /** A refusal this process decided itself is already explained by its own log line; the buffer would
     *  only be read to copy what we already know. */
    @Test fun `only a refusal decided outside the process earns a capture`() {
        assertTrue(FaultSnapshot.isExternalWriteFault("helper_fail"))
        assertTrue(FaultSnapshot.isExternalWriteFault("helper_exception"))
        assertTrue(FaultSnapshot.isExternalWriteFault("readback_mismatch"))
        assertTrue("seat outcome came back from the helper", FaultSnapshot.isExternalWriteFault("outcome_transient"))
        assertTrue(FaultSnapshot.isExternalWriteFault("reset_rc_-1"))
        assertFalse("allowlist miss is our own verdict", FaultSnapshot.isExternalWriteFault("allowlist_miss"))
        assertFalse("range is our own verdict", FaultSnapshot.isExternalWriteFault("range"))
        assertFalse("a profile with no windows is not a fault", FaultSnapshot.isExternalWriteFault("window_unavailable"))
        assertFalse("a noop is our own verdict", FaultSnapshot.isExternalWriteFault("window_noop"))
        assertFalse("a successful write has no error", FaultSnapshot.isExternalWriteFault(null))
    }

    /** Before the anomaly, a slice explains nothing about this boot; keeping it would attach yesterday's
     *  helper rejection to a death that has no relation to it. */
    @Test fun `a slice older than a trip is not evidence`() {
        assertTrue(FaultSnapshot.MAX_AGE_MS < FaultBudget.DAY_MS)
    }
}
