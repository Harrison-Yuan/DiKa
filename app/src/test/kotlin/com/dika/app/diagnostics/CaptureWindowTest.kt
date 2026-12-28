package com.dika.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Which fault domain the unit is in, and which domains would be worth a narrow raw-logcat window.
 * The stamps are process-global, so every test resets them first.
 */
class CaptureWindowTest {

    private val t0 = 1_700_000_000_000L
    private val speech = CaptureWindow.WINDOWS.speechMs
    private val write = CaptureWindow.WINDOWS.writeMs
    private val spotter = CaptureWindow.WINDOWS.spotterMs
    private val boot = CaptureWindow.WINDOWS.bootMs

    @Before fun clearWindows() {
        CaptureWindow.reset()
    }

    // --- the idle baseline ---

    @Test
    fun `no signal at all reads as idle`() {
        assertEquals(CapturePhase.IDLE, CaptureWindow.phaseAt(t0))
    }

    @Test
    fun `a long-settled car reads as idle rather than boot forever`() {
        CaptureWindow.noteProcessStart(t0)

        assertEquals(CapturePhase.BOOT, CaptureWindow.phaseAt(t0 + boot - 1))
        assertEquals(CapturePhase.IDLE, CaptureWindow.phaseAt(t0 + boot + 1))
    }

    // --- speech ---

    @Test
    fun `an utterance stays the active domain for its whole synthesis, however long it runs`() {
        // The point of the in-flight flag: a 40-second read-aloud that dies at second 30 must attribute
        // to the speech path, not to whatever short window had expired. This is the SHERPA_ONNX_EXIT(-1)
        // case BootScribe #560 exists for.
        CaptureWindow.noteSpeechBegin(t0)

        assertEquals(CapturePhase.SPEECH, CaptureWindow.phaseAt(t0 + 40_000L))
        assertEquals(CapturePhase.SPEECH, CaptureWindow.phaseAt(t0 + 10 * 60 * 1000L))
    }

    @Test
    fun `speech keeps its grace window after the utterance finishes`() {
        CaptureWindow.noteSpeechBegin(t0)
        CaptureWindow.noteSpeechEnd(t0 + 3_000L)

        assertEquals(CapturePhase.SPEECH, CaptureWindow.phaseAt(t0 + 3_000L + speech - 1))
        assertEquals(CapturePhase.IDLE, CaptureWindow.phaseAt(t0 + 3_000L + speech + 1))
    }

    // --- vehicle writes ---

    @Test
    fun `a write marks only a short window, then falls back to boot`() {
        CaptureWindow.noteProcessStart(t0)
        CaptureWindow.noteVehicleWrite(t0 + 10_000L)

        assertEquals(CapturePhase.VEHICLE_WRITE, CaptureWindow.phaseAt(t0 + 10_000L + write - 1))
        // Past the write grace the boot window is still open, and that is the honest answer: nothing
        // more specific is happening.
        assertEquals(CapturePhase.BOOT, CaptureWindow.phaseAt(t0 + 10_000L + write + 1))
    }

    @Test
    fun `speech outranks a write when both are open`() {
        // An agent confirms a window command out loud: the command and the utterance overlap, and the
        // long-running domain is the one worth reporting.
        CaptureWindow.noteVehicleWrite(t0)
        CaptureWindow.noteSpeechBegin(t0)

        assertEquals(CapturePhase.SPEECH, CaptureWindow.phaseAt(t0 + 1_000L))
    }

    @Test
    fun `a write outranks the boot window`() {
        CaptureWindow.noteProcessStart(t0)
        CaptureWindow.noteVehicleWrite(t0 + boot - 1_000L)

        assertEquals(CapturePhase.VEHICLE_WRITE, CaptureWindow.phaseAt(t0 + boot))
    }

    // --- the keyword-spotter build window ---

    @Test
    fun `a spotter build opens a narrow window that outranks the boot window`() {
        CaptureWindow.noteProcessStart(t0)
        CaptureWindow.noteSpotterBuild(t0 + 10_000L)

        assertEquals(CapturePhase.SPOTTER, CaptureWindow.phaseAt(t0 + 10_000L + spotter - 1))
        // Once the narrow window closes, the long boot window is still the honest answer.
        assertEquals(CapturePhase.BOOT, CaptureWindow.phaseAt(t0 + 10_000L + spotter + 1))
    }

    // --- what gets armed ---

    @Test
    fun `only the domains whose cause logcat alone can show are armed`() {
        assertTrue(CaptureWindow.armed(CapturePhase.SPEECH))
        assertTrue(CaptureWindow.armed(CapturePhase.VEHICLE_WRITE))
        assertTrue(CaptureWindow.armed(CapturePhase.SPOTTER))

        // Boot attribution is still recorded, but the boot report already carries its own crash stack,
        // trace tail and logcat tail, so a raw window would duplicate what is sent.
        assertFalse(CaptureWindow.armed(CapturePhase.BOOT))
        assertFalse(CaptureWindow.armed(CapturePhase.IDLE))
    }

    @Test
    fun `a healthy car ends up unarmed most of the time`() {
        // The whole aim: not "record everything", but "record inside the two domains that can hide a
        // cause". Idle must never arm, so an unattended parked unit records nothing at all.
        CaptureWindow.reset()

        assertFalse(CaptureWindow.armed(CaptureWindow.phaseAt(System.currentTimeMillis())))
    }

    @Test
    fun `describe names the domain and whether a window is wanted`() {
        val line = CaptureWindow.describe(CapturePhase.SPEECH)

        assertTrue(line, line.contains("phase=speech"))
        assertTrue(line, line.contains("armed_logcat=true"))
    }

    // --- attribution rendering ---

    @Test
    fun `a unit that has never faulted says so instead of showing an empty tally`() {
        assertEquals("fault attribution: none recorded", FaultAttribution.format(0, emptyMap(), emptyMap()))
    }

    @Test
    fun `the tally is ordered by fault count with the worst kind called out`() {
        val line = FaultAttribution.format(
            total = 6,
            phases = mapOf("idle" to 1, "speech" to 4, "vehicle_write" to 1),
            kinds = mapOf("write_windows" to 1, "speech_native_exit" to 4),
        )

        assertTrue(line, line.contains("total=6"))
        assertTrue("speech must lead: $line", line.indexOf("speech=4") < line.indexOf("vehicle_write=1"))
        assertTrue(line, line.contains("worst=speech_native_exit@4"))
    }
}
