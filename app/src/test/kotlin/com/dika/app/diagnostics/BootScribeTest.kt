package com.dika.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BootScribeTest {

    @Test fun `a stabilized boot resets the strike count`() {
        assertEquals(0 to false, BootScribe.decide(prevStable = true, prevDeaths = 1, quickDeath = true))
        // even a quick-death verdict cannot strike a process that reported itself stable
        assertEquals(0 to false, BootScribe.decide(prevStable = true, prevDeaths = 2, quickDeath = false))
    }

    /**
     * 557: the wake-state line is recorded on a CHANGED state, not on the clock. RAGJ76 uploaded one
     * snapshot per day, taken 120 s into the boot -- before the car profile had published its block --
     * so the site read `profile=- windows=FID_POSITION` next to a car that had long since applied
     * `song-pro-dmi`.
     */
    @Test fun `a changed wake state is recorded once the gap has passed`() {
        assertFalse(BootScribe.wakeRecordDue(changed = true, due = false))
        assertTrue(BootScribe.wakeRecordDue(changed = true, due = true))
    }

    @Test fun `an unchanged wake state is not recorded again`() {
        // The 60 s beat and the profile revisions land constantly (RXBNDF: identical 525 B
        // wakereports every minute for hours).
        assertFalse(BootScribe.wakeRecordDue(changed = false, due = true))
    }

    /**
     * Normal operation sends nothing at all. The first snapshot of every process and the first of
     * every day used to go up unconditionally as a "did the wake loop even start today" heartbeat --
     * traffic and site storage spent on cars that are working, answering a question the crash report
     * answers the moment one of them stops.
     */
    @Test fun `only a boot that followed a death sends the wake snapshot up`() {
        assertFalse(BootScribe.wakeUploadDue(abnormal = false))
        assertTrue(BootScribe.wakeUploadDue(abnormal = true))
    }

    @Test fun `only a fresh crash or death uploads the boot report automatically`() {
        assertFalse(BootScribe.shouldAutoUploadBootReport(deaths = 0, freshCrash = false, speechDeath = false))
        assertTrue(BootScribe.shouldAutoUploadBootReport(deaths = 1, freshCrash = false, speechDeath = false))
        assertTrue(BootScribe.shouldAutoUploadBootReport(deaths = 0, freshCrash = true, speechDeath = false))
        assertTrue(BootScribe.shouldAutoUploadBootReport(deaths = 0, freshCrash = false, speechDeath = true))
    }

    /** RXBNDF, 2026-12-24: the same wakereport body uploaded dozens of times per hour, differing
     *  only in the stamp. The fingerprint must collapse those while still separating real changes. */
    @Test fun `report fingerprint ignores its own upload timestamp`() {
        val first = "wake_state 20261224_070837 ver=1.3.0(566) code=RXBNDF\nwake_word: listening=false\n"
        val later = "wake_state 20261224_070839 ver=1.3.0(566) code=RXBNDF\nwake_word: listening=false\n"
        assertEquals(BootScribe.reportFingerprint(first), BootScribe.reportFingerprint(later))
        val changed = "wake_state 20261224_070839 ver=1.3.0(566) code=RXBNDF\nwake_word: listening=true\n"
        assertNotEquals(BootScribe.reportFingerprint(first), BootScribe.reportFingerprint(changed))
    }

    @Test fun `boot report fingerprint also normalises its timestamp`() {
        val first = "boot 2026-12-24 07:08:37 ver=1.3.0(566) code=RXBNDF\nlast crash: none\n"
        val later = "boot 2026-12-25 08:09:38 ver=1.3.0(566) code=RXBNDF\nlast crash: none\n"
        assertEquals(BootScribe.reportFingerprint(first), BootScribe.reportFingerprint(later))
    }

    /**
     * 557: sherpa-onnx answers a request its own C++ frontend rejects with `exit(-1)`. That is not a
     * Java throwable — no CrashLog entry, no uncaught handler, and past the 120 s stability mark not
     * even a strike — so the in-flight stamp is the ONLY trace a read-aloud crash leaves.
     */
    @Test fun `an in-flight speech stamp from the previous lifetime is strike evidence`() {
        val start = 1_770_000_000_000L
        assertTrue(BootScribe.speechInFlightEvidence(stampWall = start + 5_000L, lastStartWall = start))
        // whole-second stamps: slightly before the recorded start is still the same death
        assertTrue(BootScribe.speechInFlightEvidence(stampWall = start - 1_000L, lastStartWall = start))
        assertFalse(BootScribe.speechInFlightEvidence(stampWall = start - 10 * 60_000L, lastStartWall = start))
        assertFalse(BootScribe.speechInFlightEvidence(stampWall = 0L, lastStartWall = start))
        assertFalse(BootScribe.speechInFlightEvidence(stampWall = start, lastStartWall = 0L))
    }

    @Test fun `a cleared speech stamp reports nothing`() {
        assertNull(BootScribe.speechDeathLine(chars = 0, voice = "aishell3-32", atWall = 1L, nowWall = 2L))
    }

    @Test fun `an uncleared speech stamp names the reply that killed the process`() {
        val line = BootScribe.speechDeathLine(
            chars = 412, voice = "aishell3-16", atWall = 1_000_000L, nowWall = 1_005_000L,
        )
        assertEquals("speech in flight at death: chars=412 voice=aishell3-16 held=5s", line)
    }

    @Test fun `a stamp without a clock still names the speech`() {
        val line = BootScribe.speechDeathLine(chars = 20, voice = "-", atWall = 0L, nowWall = 9_000L)
        assertTrue(line.orEmpty(), line!!.contains("chars=20"))
        assertTrue(line, line.contains("held=0s"))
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
        for (stage in listOf("asr_warm", "tts_warm", "coexist", "takeover", "spotter", "spotter_build")) {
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

    @Test fun `a fresh device code is deterministic per unit seed`() {
        val a = DeviceCode.codeFromSeed("android-id-1")
        val b = DeviceCode.codeFromSeed("android-id-1")
        assertEquals(a, b)
        assertTrue(DeviceCode.isValid(a))
        assertNotEquals(a, DeviceCode.codeFromSeed("android-id-2"))
    }
}
