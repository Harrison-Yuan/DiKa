package com.dika.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootScribeTest {

    @Test
    fun `a stabilized boot resets the strike count`() {
        assertEquals(0 to false, BootScribe.decide(prevStable = true, prevDeaths = 1, quickDeath = true))
        // even a quick-death verdict cannot strike a process that reported itself stable
        assertEquals(0 to false, BootScribe.decide(prevStable = true, prevDeaths = 2, quickDeath = false))
    }

    @Test
    fun `one short-lived boot is tolerated`() {
        assertEquals(1 to false, BootScribe.decide(prevStable = false, prevDeaths = 0, quickDeath = true))
    }

    @Test fun `two consecutive short-lived boots arm the voice skip`() {
        assertEquals(2 to true, BootScribe.decide(prevStable = false, prevDeaths = 1, quickDeath = true))
        // and it stays armed while the loop continues
        assertEquals(3 to true, BootScribe.decide(prevStable = false, prevDeaths = 2, quickDeath = true))
    }

    @Test fun `a powered-down trip clears the strike instead of arming the skip`() {
        // 553: the field case — install, test two minutes, leave; the head unit powers down with
        // the service alive. The next start must NOT count that as a crash.
        assertEquals(0 to false, BootScribe.decide(prevStable = false, prevDeaths = 1, quickDeath = false))
    }

    @Test fun `a process that never started the service cannot strike`() {
        // 554: the daemon announce spawns Application-only processes; their idle-out is not a crash.
        assertFalse(BootScribe.serviceDiedYoung(serviceRt = 0L, aliveRt = 0L))
        assertFalse(BootScribe.serviceDiedYoung(serviceRt = 0L, aliveRt = 900_000L))
    }

    @Test fun `a service that died before its first heartbeat is young`() {
        // The heartbeat starts 10 s into the service; a stamp that never advanced past the start
        // means the service died with its first beats unwritten.
        assertTrue(BootScribe.serviceDiedYoung(serviceRt = 300_000L, aliveRt = 0L))
        assertTrue(BootScribe.serviceDiedYoung(serviceRt = 300_000L, aliveRt = 300_000L))
    }

    @Test fun `a heartbeat below the quick-death window is a death, above is a trip`() {
        val quick = BootScribe.QUICK_DEATH_MS
        assertTrue(BootScribe.serviceDiedYoung(serviceRt = 300_000L, aliveRt = 300_000L + quick - 1))
        assertFalse(BootScribe.serviceDiedYoung(serviceRt = 300_000L, aliveRt = 300_000L + quick))
        assertFalse(BootScribe.serviceDiedYoung(serviceRt = 300_000L, aliveRt = 300_000L + 200_000L))
    }

    @Test fun `a crash stamped in the previous lifetime is evidence, an old one is not`() {
        val start = 1_770_000_000_000L
        assertTrue(BootScribe.freshCrash(crashWall = start + 5_000L, lastStartWall = start))
        // whole-second stamps: slightly before the recorded start is still the same death
        assertTrue(BootScribe.freshCrash(crashWall = start - 1_000L, lastStartWall = start))
        assertFalse(BootScribe.freshCrash(crashWall = start - 10 * 60_000L, lastStartWall = start))
        assertFalse(BootScribe.freshCrash(crashWall = 0L, lastStartWall = start))
        assertFalse(BootScribe.freshCrash(crashWall = start, lastStartWall = 0L))
    }

    @Test fun `a system idle stop is not a crash strike`() {
        // Field 2026-12-20 15:4x: `Stopping service due to app idle` restarted the service into a
        // 16 s process over and over; that loop armed voice_skip and muted PTT for good.
        assertFalse(BootScribe.deathEvidence("stop:service_destroy", quickDeath = true, freshCrash = false, cleanStop = true))
        assertFalse(BootScribe.deathEvidence("app", quickDeath = true, freshCrash = false, cleanStop = false))
        assertFalse(BootScribe.deathEvidence("svc", quickDeath = true, freshCrash = false, cleanStop = false))
        assertFalse(BootScribe.deathEvidence("stable", quickDeath = true, freshCrash = false, cleanStop = false))
        assertFalse(BootScribe.deathEvidence("wake_start", quickDeath = true, freshCrash = false, cleanStop = false))
        assertFalse(BootScribe.deathEvidence("frame1", quickDeath = true, freshCrash = false, cleanStop = false))
    }

    @Test fun `a voice startup death still arms the skip`() {
        for (stage in listOf("asr_warm", "tts_warm", "coexist", "takeover", "spotter")) {
            assertTrue("stage $stage", BootScribe.deathEvidence(stage, quickDeath = true, freshCrash = false, cleanStop = false))
        }
    }

    @Test fun `an intentional stop and a fresh Java crash are classified apart`() {
        // The a11y recovery force-stops our own process on purpose: clean stop wins over the stage.
        assertFalse(BootScribe.deathEvidence("spotter", quickDeath = true, freshCrash = false, cleanStop = true))
        // A real uncaught crash counts even if the process also asked to stop.
        assertTrue(BootScribe.deathEvidence("stable", quickDeath = false, freshCrash = true, cleanStop = true))
        assertTrue(BootScribe.deathEvidence("app", quickDeath = false, freshCrash = true, cleanStop = false))
    }

    @Test fun `repeated routine kills never reach the skip threshold`() {
        var deaths = 0
        repeat(5) {
            val strike = BootScribe.deathEvidence("app", quickDeath = true, freshCrash = false, cleanStop = true)
            val (next, skip) = BootScribe.decide(prevStable = false, prevDeaths = deaths, quickDeath = strike)
            deaths = next
            assertFalse(skip)
        }
        assertEquals(0, deaths)
    }

    @Test fun `device codes are six unambiguous letters`() {
        assertTrue(DeviceCode.isValid("K7MNPQ"))
        assertFalse("lowercase", DeviceCode.isValid("k7mnpq"))
        assertFalse("too short", DeviceCode.isValid("K7MNP"))
        assertFalse("confusable 0", DeviceCode.isValid("K7MN0Q"))
        assertFalse("confusable O", DeviceCode.isValid("K7MNOQ"))
        assertFalse("confusable 1", DeviceCode.isValid("K7MNP1"))
        assertFalse("confusable I", DeviceCode.isValid("K7MNPI"))
    }
}
