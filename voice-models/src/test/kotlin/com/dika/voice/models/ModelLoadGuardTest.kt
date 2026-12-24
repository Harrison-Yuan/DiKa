package com.dika.voice.models

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModelLoadGuardTest {

    private lateinit var guard: ModelLoadGuard

    @Before fun setUp() {
        guard = ModelLoadGuard(ApplicationProvider.getApplicationContext<Context>())
        guard.reset()
    }

    /** A new process: the guard is built again over the same stored counters. */
    private fun reborn() = ModelLoadGuard(ApplicationProvider.getApplicationContext<Context>())

    @Test fun `fresh guard is not tripped`() {
        assertFalse(guard.isTripped())
    }

    /**
     * The 2026-12-23 wake fix keeps the marks across process starts on purpose, and an APK update keeps
     * this prefs file too — so a build that never ran has to be allowed to fail twice on its own account
     * before the artifact retires.
     */
    @Test fun `a new installed build starts its own allowance`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_SPOTTER)     // died mid-load, build A
        assertEquals(1, reborn().storedCounts()[ModelLoadGuard.ARTIFACT_SPOTTER])

        guard.alignTo("572-1000")
        val installed = reborn()
        assertEquals(0, installed.storedCounts()[ModelLoadGuard.ARTIFACT_SPOTTER])
        assertFalse(installed.isTripped())

        // The same build again: the stamp holds, and one death of build B still leaves an attempt.
        installed.noteLoadBegin(ModelLoadGuard.ARTIFACT_SPOTTER)
        val again = reborn()
        again.alignTo("572-1000")
        assertEquals(1, again.storedCounts()[ModelLoadGuard.ARTIFACT_SPOTTER])
        assertFalse(again.isTripped())
    }

    @Test fun `an unknown build stamp never clears the evidence`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_SPOTTER)
        guard.alignTo("")
        assertEquals(1, reborn().storedCounts()[ModelLoadGuard.ARTIFACT_SPOTTER])
    }

    @Test fun `one interrupted load does not trip - could be an unrelated process kill`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        assertFalse(guard.isTripped())
    }

    @Test fun `two interrupted recognizer loads trip the guard`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        assertTrue(reborn().isTripped())
    }

    @Test fun `two interrupted vad loads trip the guard`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_VAD)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_VAD)
        assertTrue(reborn().isTripped())
    }

    // DiLink 3 field log 2026-11: the previous process died mid-load (1), this process is loading again
    // (2 stored). A PTT now must not hear "model missing": the running load proves nothing yet.
    @Test fun `a load running in this process does not trip it`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        val next = reborn()
        next.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        assertFalse(next.isTripped())
        assertEquals(2, next.storedCounts()[ModelLoadGuard.ARTIFACT_RECOGNIZER])
        assertEquals(1, next.inheritedCounts()[ModelLoadGuard.ARTIFACT_RECOGNIZER])
        // The process it would have killed sees the evidence.
        assertTrue(reborn().isTripped())
    }

    @Test fun `withdrawn in-flight loads do not count towards the trip`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_VAD)
        assertEquals(2, guard.withdrawInFlight())
        // The planned kill happens now; two more starts killed the same way never trip.
        val second = reborn()
        second.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        second.withdrawInFlight()
        assertFalse(reborn().isTripped())
        assertEquals(0, reborn().storedCounts()[ModelLoadGuard.ARTIFACT_RECOGNIZER])
    }

    @Test fun `withdraw keeps the evidence of earlier processes`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)        // died mid-load
        val second = reborn()
        second.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)       // planned kill
        second.withdrawInFlight()
        assertEquals(1, reborn().storedCounts()[ModelLoadGuard.ARTIFACT_RECOGNIZER])
    }

    @Test fun `withdraw with nothing in flight changes nothing`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        guard.noteLoadSuccess(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        assertEquals(0, guard.withdrawInFlight())
        assertEquals(0, guard.storedCounts()[ModelLoadGuard.ARTIFACT_RECOGNIZER])
    }

    @Test fun `one interruption per artifact does not trip - counters are independent`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_VAD)
        assertFalse(guard.isTripped())
    }

    @Test fun `successful load clears its own counter`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        guard.noteLoadSuccess(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        assertFalse(guard.isTripped())
    }

    @Test fun `recognizer success does not wipe vad crash evidence`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_VAD)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_VAD)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        guard.noteLoadSuccess(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        assertTrue(reborn().isTripped())
    }

    @Test fun `reset untips the guard`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        val tripped = reborn()
        assertTrue(tripped.isTripped())
        tripped.reset()
        assertFalse(tripped.isTripped())
        // And the counter really is zero, not one-below-threshold.
        tripped.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        assertFalse(reborn().isTripped())
    }

    @Test fun `state survives a new instance over the same prefs - the whole point`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        val reborn = ModelLoadGuard(ApplicationProvider.getApplicationContext<Context>())
        assertTrue(reborn.isTripped())
    }

    // --- TTS guard extension ---

    @Test fun `two interrupted TTS loads trip the guard`() {
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_TTS)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_TTS)
        assertTrue(reborn().isTripped())
    }

    @Test fun `TTS guard on separate prefs file does not affect ASR instance`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ttsPrefs = context.getSharedPreferences(ModelLoadGuard.TTS_PREFS_NAME, Context.MODE_PRIVATE)
        ttsPrefs.edit().clear().commit()
        val ttsGuard = ModelLoadGuard(ttsPrefs)
        // Trip the TTS guard
        ttsGuard.noteLoadBegin(ModelLoadGuard.ARTIFACT_TTS)
        ttsGuard.noteLoadBegin(ModelLoadGuard.ARTIFACT_TTS)
        assertTrue(ModelLoadGuard(ttsPrefs).isTripped())
        // ASR guard (uses "asr_load_guard") is unaffected
        assertFalse(reborn().isTripped())
    }

    @Test fun `tripped recognizer remembers last spec id across process restart and clears on reset`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(ModelLoadGuard.ASR_PREFS_NAME, Context.MODE_PRIVATE)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER, SPEC_ID)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER, SPEC_ID)

        val fresh = ModelLoadGuard(prefs)
        assertTrue(fresh.isTripped())
        assertEquals(SPEC_ID, fresh.lastRecognizerSpecId())

        fresh.reset()
        assertNull(fresh.lastRecognizerSpecId())
    }

    @Test fun `vad-only trip after single interrupted recognizer does not report recognizer tripped`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(ModelLoadGuard.ASR_PREFS_NAME, Context.MODE_PRIVATE)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER, SPEC_ID)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_VAD)
        guard.noteLoadBegin(ModelLoadGuard.ARTIFACT_VAD)

        val fresh = ModelLoadGuard(prefs)
        assertTrue(fresh.isTripped())
        assertFalse(fresh.isRecognizerTripped())
        assertNull(fresh.lastRecognizerSpecId())
    }

    private companion object {
        const val SPEC_ID = "test-recognizer-spec"
    }
}
