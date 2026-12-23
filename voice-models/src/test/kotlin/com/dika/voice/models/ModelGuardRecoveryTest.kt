package com.dika.voice.models

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dika.voice.models.ModelGuardRecovery.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModelGuardRecoveryTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val journal get() = context.getSharedPreferences("model_guard_recovery_test", Context.MODE_PRIVATE)

    private class FakeFiles(var integrity: ModelIntegrity, var unverifiedKept: Boolean = false) : ModelGuardRecovery.Files {
        var deleted = 0
        override suspend fun verifyIntegrity() = integrity
        override fun unverifiedKeptBefore() = unverifiedKept
        override suspend fun markUnverifiedKept() { unverifiedKept = true }
        override suspend fun delete() { deleted++ }
    }

    @Before fun setUp() {
        ModelLoadGuard(context).reset()
        journal.edit().clear().commit()
    }

    /** Two earlier processes died mid-load; this one finds the guard tripped. */
    private fun trippedGuard(): ModelLoadGuard {
        ModelLoadGuard(context).noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        ModelLoadGuard(context).noteLoadBegin(ModelLoadGuard.ARTIFACT_RECOGNIZER)
        return ModelLoadGuard(context).also { assertTrue(it.isTripped()) }
    }

    @Test fun `each integrity verdict maps to one outcome`() {
        val cases = listOf(
            Triple(ModelIntegrity.INTACT, false, Outcome.KEPT_INTACT),
            Triple(ModelIntegrity.INTACT, true, Outcome.KEPT_INTACT),
            Triple(ModelIntegrity.CORRUPT, false, Outcome.DELETED),
            Triple(ModelIntegrity.CORRUPT, true, Outcome.DELETED),
            Triple(ModelIntegrity.UNVERIFIED, false, Outcome.KEPT_UNVERIFIED),
            Triple(ModelIntegrity.UNVERIFIED, true, Outcome.DELETED),
        )
        for ((integrity, keptBefore, expected) in cases) {
            assertEquals("$integrity keptBefore=$keptBefore", expected, ModelGuardRecovery.decide(integrity, keptBefore))
        }
    }

    // The DiLink 3 field case: kills during the start-up load, files fine. The model stays.
    @Test fun `intact files are kept and the guard is reset`() = runBlocking {
        val guard = trippedGuard()
        val files = FakeFiles(ModelIntegrity.INTACT)
        assertEquals(Outcome.KEPT_INTACT, ModelGuardRecovery(guard, files, journal).run())
        assertEquals(0, files.deleted)
        assertFalse(guard.isTripped())
        assertFalse(ModelLoadGuard(context).isTripped())
    }

    // Files that match their hashes are never deleted, however often the load is cut: power cuts
    // are not corruption. They stay marked, and a marked model is not preloaded at start.
    @Test fun `intact files are never deleted and stay marked`() = runBlocking {
        val files = FakeFiles(ModelIntegrity.INTACT)
        assertEquals(Outcome.KEPT_INTACT, ModelGuardRecovery(trippedGuard(), files, journal).run())
        assertEquals(Outcome.KEPT_INTACT, ModelGuardRecovery(trippedGuard(), files, journal).run())
        assertEquals(0, files.deleted)
        assertTrue(files.unverifiedKept)
    }

    // A model that aborts the native load every time (an ONNX build the firmware cannot run) must
    // not crash the app at every start: after a kept trip it loads on the first voice press only.
    @Test fun `a kept or deleted model is not preloaded at service start`() {
        assertTrue(ModelGuardRecovery.warmUpAtStart(Outcome.NOT_TRIPPED, keptMark = false))
        assertFalse(ModelGuardRecovery.warmUpAtStart(Outcome.NOT_TRIPPED, keptMark = true))
        assertFalse(ModelGuardRecovery.warmUpAtStart(Outcome.KEPT_INTACT, keptMark = true))
        assertFalse(ModelGuardRecovery.warmUpAtStart(Outcome.KEPT_UNVERIFIED, keptMark = true))
        assertFalse(ModelGuardRecovery.warmUpAtStart(Outcome.DELETED, keptMark = false))
    }

    @Test fun `corrupt files are deleted and the guard is reset`() = runBlocking {
        val guard = trippedGuard()
        val files = FakeFiles(ModelIntegrity.CORRUPT)
        assertEquals(Outcome.DELETED, ModelGuardRecovery(guard, files, journal).run())
        assertEquals(1, files.deleted)
        assertFalse(guard.isTripped())
    }

    @Test fun `unverifiable files get one more chance, the second trip deletes them`() = runBlocking {
        val files = FakeFiles(ModelIntegrity.UNVERIFIED)
        assertEquals(Outcome.KEPT_UNVERIFIED, ModelGuardRecovery(trippedGuard(), files, journal).run())
        assertEquals(0, files.deleted)
        assertTrue(files.unverifiedKept)
        assertEquals(Outcome.DELETED, ModelGuardRecovery(trippedGuard(), files, journal).run())
        assertEquals(1, files.deleted)
    }

    @Test fun `a verification that throws counts as unverified, never as intact`() = runBlocking {
        val files = object : ModelGuardRecovery.Files {
            var deleted = false
            override suspend fun verifyIntegrity(): ModelIntegrity = error("io")
            override fun unverifiedKeptBefore() = true
            override suspend fun markUnverifiedKept() = Unit
            override suspend fun delete() { deleted = true }
        }
        assertEquals(Outcome.DELETED, ModelGuardRecovery(trippedGuard(), files, journal).run())
        assertTrue(files.deleted)
    }

    @Test fun `an untripped guard touches nothing`() = runBlocking {
        val files = FakeFiles(ModelIntegrity.CORRUPT)
        assertEquals(Outcome.NOT_TRIPPED, ModelGuardRecovery(ModelLoadGuard(context), files, journal).run())
        assertEquals(0, files.deleted)
        assertEquals("guard_recovery: kept_intact=0 kept_unverified=0 deleted=0 last=-", ModelGuardRecovery.dumpLine(journal))
    }

    @Test fun `the dump line says what the last trip did`() = runBlocking {
        ModelGuardRecovery(trippedGuard(), FakeFiles(ModelIntegrity.INTACT), journal, now = { 0L }).run()
        ModelGuardRecovery(trippedGuard(), FakeFiles(ModelIntegrity.INTACT), journal, now = { 0L }).run()
        assertEquals(
            "guard_recovery: kept_intact=2 kept_unverified=0 deleted=0 " +
                "last=kept_intact integrity=intact recognizer=2 vad=0 tts=0 spotter=0",
            ModelGuardRecovery.dumpLine(journal),
        )
    }
}
