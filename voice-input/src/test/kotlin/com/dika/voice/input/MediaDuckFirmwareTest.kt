package com.dika.voice.input

import android.content.SharedPreferences
import android.media.AudioManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MediaDuck while the firmware owns the voice duck (#353): nesting and late-apply restore order. */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaDuckFirmwareTest {

    private val applied = DuckReply(DuckOutcome.APPLIED, "ok")
    private val unsupported = DuckReply(DuckOutcome.UNSUPPORTED, "no method")

    /** Stateful STREAM_MUSIC: [volume] follows setStreamVolume, every MUSIC set is logged in [sets]. */
    private class Audio(var playing: Boolean = true, var volume: Int = 20) {
        val sets = mutableListOf<Int>()
        val am = mockk<AudioManager>(relaxed = true).also { m ->
            every { m.isMusicActive } answers { playing }
            every { m.getStreamVolume(AudioManager.STREAM_MUSIC) } answers { volume }
            every { m.getStreamMaxVolume(AudioManager.STREAM_MUSIC) } returns 39
            val level = slot<Int>()
            every { m.setStreamVolume(AudioManager.STREAM_MUSIC, capture(level), any()) } answers {
                volume = level.captured; sets += level.captured
            }
        }
    }

    private fun prefs() = mockk<SharedPreferences>(relaxed = true)

    private val duck = MediaDuck.DUCK_VOLUME_INDEX

    @Test fun `firmware duck applied - the capture session leaves STREAM_MUSIC alone`() = runTest {
        val a = Audio()
        val calls = mutableListOf<Boolean>()
        val d = AutoVoiceDuck({ on -> calls += on; applied }, FakeSharedPrefs(mutableMapOf()), scope = duckScope())
        val mediaDuck = MediaDuck(a.am, prefs())

        val lease = d.activate(mediaDuck::duckMusic, mediaDuck::restoreMusic)
        assertTrue(a.sets.isEmpty())
        d.deactivate(lease)
        advanceUntilIdle()

        assertTrue(a.sets.isEmpty())
        assertEquals(listOf(true, false), calls)
    }

    @Test fun `rollback off - nest declines and the capture session ducks and restores itself as before`() = runTest {
        val a = Audio()
        val mediaDuck = MediaDuck(a.am, prefs())

        assertNull(AutoVoiceDuck.OFF.nest(mediaDuck::duckMusic, mediaDuck::restoreMusic))
        val saved = mediaDuck.duckMusic()
        mediaDuck.restoreMusic(saved)

        assertEquals(listOf(duck, 20), a.sets)
    }

    @Test fun `cached UNSUPPORTED - the capture session ducks and restores itself as before`() = runTest {
        val a = Audio()
        val calls = mutableListOf<Boolean>()
        val d = AutoVoiceDuck(
            { on -> calls += on; unsupported }, FakeSharedPrefs(mutableMapOf()),
            initialVerdict = DuckOutcome.UNSUPPORTED, scope = duckScope(),
        )
        val mediaDuck = MediaDuck(a.am, prefs())
        val saved = mediaDuck.duckMusic()
        mediaDuck.restoreMusic(saved)

        advanceUntilIdle()

        assertEquals(listOf(duck, 20), a.sets)
        assertTrue(calls.isEmpty())
    }

    @Test fun `default capture without a duck ducks as before`() = runTest {
        val a = Audio()
        val mediaDuck = MediaDuck(a.am, prefs())
        val saved = mediaDuck.duckMusic()
        mediaDuck.restoreMusic(saved)
        assertEquals(listOf(duck, 20), a.sets)
    }

    @Test fun `no live session - nest declines and nothing is sent to the daemon`() = runTest {
        val a = Audio()
        val calls = mutableListOf<Boolean>()
        val d = AutoVoiceDuck({ on -> calls += on; applied }, FakeSharedPrefs(mutableMapOf()), scope = duckScope())
        val mediaDuck = MediaDuck(a.am, prefs())

        assertTrue(d.mayApply())
        assertNull(d.nest(mediaDuck::duckMusic, mediaDuck::restoreMusic))
        advanceUntilIdle()

        assertTrue(calls.isEmpty())
        assertTrue(a.sets.isEmpty())
    }

    @Test fun `explicit volume with no live duck is set directly and nothing is pending`() {
        val a = Audio()
        val mediaDuck = MediaDuck(a.am, prefs())

        mediaDuck.applyExplicitVolume(12)

        verify(exactly = 1) { a.am.setStreamVolume(AudioManager.STREAM_MUSIC, 12, 0) }
        assertNull(mediaDuck.pendingRestoreVolume())
    }

    // ---- late APPLIED (activate fell back after 250 ms) ----

    @Test fun `late APPLIED after the capture nested a media duck - both ducks restored once, firmware off at the end`() = runTest {
        val a = Audio()
        val calls = mutableListOf<Boolean>()
        val d = AutoVoiceDuck(
            { on -> calls += on; if (on) { withContext(NonCancellable) { delay(1000) }; applied } else applied },
            FakeSharedPrefs(mutableMapOf()), scope = duckScope(),
        )
        val mediaDuck = MediaDuck(a.am, prefs())

        val session = async { d.activate(mediaDuck::duckMusic, mediaDuck::restoreMusic) }
        advanceTimeBy(260); runCurrent()
        val lease = session.await()
        assertEquals(listOf(duck), a.sets) // the session's media fallback
        assertEquals(duck, a.volume)

        advanceTimeBy(40) // t = 300
        val inner = d.nest(mediaDuck::duckMusic, mediaDuck::restoreMusic)
        assertNotNull(inner)
        assertEquals(listOf(duck), a.sets) // already low: the nested duck saves nothing

        advanceTimeBy(800); runCurrent() // late APPLIED
        assertTrue(d.isActive())
        assertEquals(listOf(duck, 20), a.sets) // restored once, not twice
        assertEquals(20, a.volume)

        d.deactivate(inner!!)
        d.deactivate(lease)
        advanceUntilIdle()

        assertEquals(listOf(duck, 20), a.sets)
        assertEquals(listOf(true, false), calls)
        assertNull(mediaDuck.pendingRestoreVolume())
    }

    @Test fun `late APPLIED - the capture's duck is the only one and still gets undone`() = runTest {
        val a = Audio(playing = false)
        val calls = mutableListOf<Boolean>()
        val d = AutoVoiceDuck(
            { on -> calls += on; if (on) { withContext(NonCancellable) { delay(1000) }; applied } else applied },
            FakeSharedPrefs(mutableMapOf()), scope = duckScope(),
        )
        val mediaDuck = MediaDuck(a.am, prefs())

        val session = async { d.activate(mediaDuck::duckMusic, mediaDuck::restoreMusic) }
        advanceTimeBy(260); runCurrent()
        val lease = session.await()
        assertTrue(a.sets.isEmpty()) // nothing was playing

        a.playing = true
        advanceTimeBy(40)
        val inner = d.nest(mediaDuck::duckMusic, mediaDuck::restoreMusic)
        assertEquals(listOf(duck), a.sets)

        advanceTimeBy(800); runCurrent()
        assertEquals(listOf(duck, 20), a.sets)
        assertEquals(20, a.volume)

        d.deactivate(inner!!)
        d.deactivate(lease)
        advanceUntilIdle()

        assertEquals(listOf(duck, 20), a.sets)
        assertEquals(listOf(true, false), calls)
    }

    @Test fun `APPLIED before nest - nest ducks nothing`() = runTest {
        val a = Audio()
        val calls = mutableListOf<Boolean>()
        val d = AutoVoiceDuck({ on -> calls += on; applied }, FakeSharedPrefs(mutableMapOf()), scope = duckScope())
        val mediaDuck = MediaDuck(a.am, prefs())

        val lease = d.activate(mediaDuck::duckMusic, mediaDuck::restoreMusic)
        val inner = d.nest(mediaDuck::duckMusic, mediaDuck::restoreMusic)

        assertNotNull(inner)
        verify(exactly = 0) { a.am.setStreamVolume(AudioManager.STREAM_MUSIC, any(), any()) }
        d.deactivate(inner!!)
        d.deactivate(lease)
        advanceUntilIdle()

        verify(exactly = 0) { a.am.setStreamVolume(AudioManager.STREAM_MUSIC, any(), any()) }
        assertEquals(listOf(true, false), calls)
    }

    @Test fun `off waits for the nested level, a double release changes nothing`() = runTest {
        val a = Audio()
        val calls = mutableListOf<Boolean>()
        val d = AutoVoiceDuck({ on -> calls += on; applied }, FakeSharedPrefs(mutableMapOf()), scope = duckScope())
        val mediaDuck = MediaDuck(a.am, prefs())

        val lease = d.activate(mediaDuck::duckMusic, mediaDuck::restoreMusic)
        val inner = d.nest(mediaDuck::duckMusic, mediaDuck::restoreMusic)!!
        d.deactivate(lease)
        advanceUntilIdle()
        assertEquals(listOf(true), calls)

        d.deactivate(inner)
        d.deactivate(inner)
        advanceUntilIdle()
        assertEquals(listOf(true, false), calls)
    }

    @Test fun `late APPLIED end to end through AutoVoiceDuck - fallback once, restore once, one off call`() = runTest {
        val a = Audio()
        val calls = mutableListOf<Boolean>()
        val d = AutoVoiceDuck(
            { on -> calls += on; if (on) { withContext(NonCancellable) { delay(3000) }; applied } else applied },
            FakeSharedPrefs(mutableMapOf()), scope = duckScope(),
        )
        val mediaDuck = MediaDuck(a.am, prefs())

        val session = async { d.activate(mediaDuck::duckMusic, mediaDuck::restoreMusic) }
        advanceTimeBy(260); runCurrent()
        val lease = session.await()
        assertEquals(listOf(duck), a.sets)

        advanceTimeBy(2800); runCurrent()
        assertTrue(d.isActive())
        assertEquals(listOf(duck, 20), a.sets)

        d.deactivate(lease)
        advanceUntilIdle()
        assertEquals(listOf(duck, 20), a.sets)
        assertEquals(listOf(true, false), calls)
        assertFalse(d.isActive())
    }
}
