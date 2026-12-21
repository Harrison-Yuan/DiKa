package com.dika.app.voice

import android.content.Context
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The A/C verdict of the wake-microphone probe, as the pure decision it is meant to be: a silent mic
 * says C, an audible one or a real wake hit says A, too few frames say "insufficient", and the report
 * channel stays shut until the loop is actually coexisting (and then throttles itself).
 */
class WakeMicProbeTest {

    private fun frame(sample: Short) = ShortArray(1600) { sample }

    private fun probeAt(clock: () -> Long = { 1_000_000L }): Pair<WakeMicProbe, MutableList<String>> {
        val probe = WakeMicProbe(clock)
        val reports = mutableListOf<String>()
        probe.reporter = { _, body -> reports.add(body) }
        return probe to reports
    }

    @Test fun `too few frames never guesses a verdict`() {
        val (probe, _) = probeAt()
        probe.setCoexist(true)
        repeat(5) { probe.observe(frame(0)) }
        assertTrue(probe.statusLine(), probe.statusLine().contains("verdict=insufficient(5)"))
    }

    @Test fun `a flat silent stream is verdict C`() {
        val (probe, _) = probeAt()
        probe.setCoexist(true)
        repeat(25) { probe.observe(frame(0)) }
        assertTrue(probe.statusLine(), probe.statusLine().contains("verdict=C_silent"))
    }

    @Test fun `an audible mic is verdict A`() {
        val (probe, _) = probeAt()
        probe.setCoexist(true)
        repeat(25) { probe.observe(frame(5000)) }
        assertTrue(probe.statusLine(), probe.statusLine().contains("verdict=A_live"))
    }

    /**
     * 557: the wake-state auto-report keys on this line, not on [WakeMicProbe.statusLine]. Frames,
     * energy and the verdict's frame count move every 100 ms — keying the upload on them would make
     * every tick look like a new state and bury the site in identical reports.
     */
    @Test fun `the state key ignores the counters that move on their own`() {
        val (probe, _) = probeAt()
        probe.setCoexist(true)
        val before = probe.stateKey()
        repeat(40) { probe.observe(frame(0)) }
        assertEquals("quiet frames alone are not a state change", before, probe.stateKey())
        probe.noteWake()
        assertTrue("a wake hit IS a state", probe.stateKey() != before)
        probe.setCoexist(false)
        assertTrue("leaving coexistence IS a state", probe.stateKey().startsWith("coexist=false"))
    }

    @Test fun `a wake hit proves A even when every frame was silent`() {
        val (probe, _) = probeAt()
        probe.setCoexist(true)
        repeat(25) { probe.observe(frame(0)) }
        probe.noteWake()
        val line = probe.statusLine()
        assertTrue(line, line.contains("verdict=A_live") && line.contains("hits=1"))
    }

    @Test fun `the report channel stays shut outside coexistence`() {
        val (probe, reports) = probeAt()
        val ctx = mockk<Context>()
        probe.setCoexist(false)
        repeat(25) { probe.observe(frame(0)) }
        probe.flushIfDue(ctx)
        probe.flush(ctx)
        assertEquals(emptyList<String>(), reports)
    }

    @Test fun `the first coexistence frame reports at once, then the throttle holds`() {
        var t = 1_000_000L
        val (probe, reports) = probeAt { t }
        val ctx = mockk<Context>()
        probe.setCoexist(true)
        probe.observe(frame(0)); probe.flushIfDue(ctx)
        assertEquals(1, reports.size)

        t += WakeMicProbe.REPORT_MIN_GAP_MS - 1
        probe.observe(frame(0)); probe.flushIfDue(ctx)
        assertEquals("throttled before the gap", 1, reports.size)

        t += 2
        probe.observe(frame(0)); probe.flushIfDue(ctx)
        assertEquals("re-reported once the gap passed", 2, reports.size)
    }

    @Test fun `flush ignores the throttle so a trip always answers once`() {
        var t = 1_000_000L
        val (probe, reports) = probeAt { t }
        val ctx = mockk<Context>()
        probe.setCoexist(true)
        repeat(25) { probe.observe(frame(0)) }
        probe.flushIfDue(ctx)
        val afterThrottled = reports.size
        probe.flush(ctx)
        assertTrue("flush adds the end-of-trip report", reports.size > afterThrottled)
        assertTrue(reports.last().contains("verdict=C_silent"))
    }

    @Test fun `report body carries the status line`() {
        val (probe, _) = probeAt()
        probe.setCoexist(true)
        repeat(25) { probe.observe(frame(0)) }
        val body = probe.reportBody()
        assertTrue(body, body.startsWith("mic_probe coexist=true"))
        assertFalse(body.isBlank())
    }
}
