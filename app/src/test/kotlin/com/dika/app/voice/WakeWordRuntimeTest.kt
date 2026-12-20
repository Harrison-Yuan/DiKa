package com.dika.app.voice

import android.content.SharedPreferences
import com.dika.app.data.repository.SettingsRepository
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gates of the always-on wake loop, as the pure decisions they are meant to be: which reason wins,
 * what an absent preference means, and how long a hit keeps the loop deaf to its own reply.
 */
class WakeWordRuntimeTest {

    /** A mirror where an unread key answers its own default, like the real one does. */
    private fun prefs(enabled: Boolean? = null, wordId: String? = null): SharedPreferences =
        mockk<SharedPreferences>().also {
            every { it.getBoolean(SettingsRepository.KEY_WAKE_WORD_ENABLED, any()) } answers {
                enabled ?: secondArg()
            }
            every { it.getString(SettingsRepository.KEY_WAKE_WORD_ID, any()) } returns wordId
        }

    @Test fun `every gate keeps its own reason, in the order the driver would notice them`() {
        assertEquals(WakeWordRuntime.REASON_OFF, WakeWordRuntime.haltReason(false, true, true, true))
        assertEquals(WakeWordRuntime.REASON_VOICE_OFF, WakeWordRuntime.haltReason(true, false, true, true))
        assertEquals(WakeWordRuntime.REASON_MODEL, WakeWordRuntime.haltReason(true, true, false, true))
        assertEquals(WakeWordRuntime.REASON_IGNITION, WakeWordRuntime.haltReason(true, true, true, false))
        assertNull(WakeWordRuntime.haltReason(true, true, true, true))
    }

    @Test fun `the switch is off until the owner turns it on`() {
        // 555: a fresh install must NOT auto-engage the assistant takeover — on system-uid cars the
        // wake loop's takeover is the boot-time death. The owner opts in from Settings.
        assertFalse("a fresh install stays quiet", WakeWordRuntime.wakeEnabled(prefs()))
        assertFalse(WakeWordRuntime.wakeEnabled(prefs(enabled = false)))
        assertTrue(WakeWordRuntime.wakeEnabled(prefs(enabled = true)))
    }

    @Test fun `an absent or unknown phrase id falls back to the default, never to no phrase`() {
        assertEquals(WakeWords.DEFAULT, WakeWordRuntime.wakeWord(prefs()))
        assertEquals(WakeWords.DEFAULT, WakeWordRuntime.wakeWord(prefs(wordId = "not-a-phrase")))
        assertEquals(WakeWords.XIAO_DI, WakeWordRuntime.wakeWord(prefs(wordId = WakeWords.XIAO_DI.id)))
    }

    @Test fun `ignition is unknown-means-listen, never unknown-means-silent`() {
        assertTrue(WakeWordRuntime.ignitionOn(null))
        assertFalse(WakeWordRuntime.ignitionOn(0))
        assertTrue(WakeWordRuntime.ignitionOn(1))
        assertTrue(WakeWordRuntime.ignitionOn(2))
    }

    @Test fun `a wake keeps the loop deaf past the cooldown, so its own reply cannot restart it`() {
        assertTrue(
            WakeWordRuntime.SUPPRESS_AFTER_WAKE_MS > WakeWordDetector.DEFAULT_COOLDOWN_MS,
        )
    }

    @Test fun `an audible reply restamps the self-echo deadline forward`() {
        val (echo, quietUntil) = WakeWordRuntime.selfEchoGate(
            audible = true, nowMs = 1_000L, quietUntilMs = 0L, tailMs = WakeWordRuntime.WAKE_SELF_ECHO_TAIL_MS,
        )
        assertTrue(echo)
        assertEquals(1_000L + WakeWordRuntime.WAKE_SELF_ECHO_TAIL_MS, quietUntil)
    }

    @Test fun `the reply tail keeps the loop deaf until the deadline, then it recovers`() {
        val quietUntil = 1_000L + WakeWordRuntime.WAKE_SELF_ECHO_TAIL_MS
        // Inside the tail: the engine says it stopped, but the reverberant tail is still at the mic.
        assertTrue(WakeWordRuntime.selfEchoGate(false, quietUntil - 1, quietUntil, 450L).first)
        // Past the tail: genuinely quiet, the next "嗨迪卡" is heard again.
        assertFalse(WakeWordRuntime.selfEchoGate(false, quietUntil, quietUntil, 450L).first)
        // A silent frame must not extend the deadline it was given.
        assertEquals(quietUntil, WakeWordRuntime.selfEchoGate(false, quietUntil - 1, quietUntil, 450L).second)
    }

    @Test fun `with the engine never audible the loop is never gated`() {
        val (echo, quietUntil) = WakeWordRuntime.selfEchoGate(
            audible = false, nowMs = 5_000L, quietUntilMs = 0L, tailMs = 450L,
        )
        assertFalse(echo)
        assertEquals(0L, quietUntil)
    }
}
