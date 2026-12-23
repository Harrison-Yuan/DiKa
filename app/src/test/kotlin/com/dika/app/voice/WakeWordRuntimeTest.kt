package com.dika.app.voice

import com.dika.voice.core.VoiceConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.input.WakeLexicon
import com.dika.voice.input.WakeWords
import com.dika.voice.input.WakeWordDetector

/**
 * The gates of the always-on wake loop, as the pure decisions they are meant to be: which reason wins,
 * what an absent preference means, and how long a hit keeps the loop deaf to its own reply.
 */
class WakeWordRuntimeTest {

    /** The same tables the app ships, small enough to read in one screen: what a name may become. */
    private val lexicon = WakeLexicon.of(
        han = mapOf(
            "小" to listOf(listOf("x", "iǎo")),
            "迪" to listOf(listOf("d", "í")),
            "嗨" to listOf(listOf("h", "āi")),
            "你" to listOf(listOf("n", "ǐ")),
            "好" to listOf(listOf("h", "ǎo")),
            "卡" to listOf(listOf("k", "ǎ")),
        ),
        latin = mapOf("nova" to listOf(listOf("N", "OW1", "V", "AH0"))),
    )

    @Test fun `every gate keeps its own reason, in the order the driver would notice them`() {
        assertEquals(WakeWordRuntime.REASON_OFF, WakeWordRuntime.haltReason(false, true, true, true))
        assertEquals(WakeWordRuntime.REASON_VOICE_OFF, WakeWordRuntime.haltReason(true, false, true, true))
        assertEquals(WakeWordRuntime.REASON_MODEL, WakeWordRuntime.haltReason(true, true, false, true))
        assertEquals(WakeWordRuntime.REASON_IGNITION, WakeWordRuntime.haltReason(true, true, true, false))
        // The crash gate: a phrase the model cannot read never reaches the spotter, which would exit().
        assertEquals(
            WakeWordRuntime.REASON_PHRASE,
            WakeWordRuntime.haltReason(true, true, true, true, WakeGates(spelled = false)),
        )
        assertEquals(
            WakeWordRuntime.REASON_SPOTTER_TRIPPED,
            WakeWordRuntime.haltReason(true, true, true, true, WakeGates(spotterTripped = true)),
        )
        assertNull(WakeWordRuntime.haltReason(true, true, true, true))
    }

    @Test fun `the wake switch follows the typed config snapshot`() {
        // 555: a fresh install must NOT auto-engage the assistant takeover — on system-uid cars the
        // wake loop's takeover is the boot-time death. The owner opts in from Settings.
        assertFalse("a fresh install stays quiet", VoiceConfig().wakeWordEnabled)
        assertFalse(VoiceConfig(wakeWordEnabled = false).wakeWordEnabled)
        assertTrue(VoiceConfig(wakeWordEnabled = true).wakeWordEnabled)
    }

    @Test fun `an absent or unknown phrase id falls back to the default, never to no phrase`() {
        assertEquals(WakeWords.DEFAULT, WakeWordRuntime.wakeWord(VoiceConfig(), lexicon))
        assertEquals(WakeWords.DEFAULT, WakeWordRuntime.wakeWord(VoiceConfig(wakeWordId = "not-a-phrase"), lexicon))
        assertEquals(
            WakeWords.XIAO_DI,
            WakeWordRuntime.wakeWord(VoiceConfig(wakeWordId = WakeWords.XIAO_DI.id, wakeWordFollowsName = false), lexicon),
        )
    }

    /** 改名即改唤醒词：跟随开着、名字能拼读时，生效的就是名字本身。 */
    @Test fun `a name the tables can spell becomes the wake word`() {
        val word = WakeWordRuntime.wakeWord(VoiceConfig(agentName = "小迪"), lexicon)
        assertEquals("小迪", word.display)
        assertEquals(listOf(listOf("x", "iǎo", "d", "í")), word.sequences)
        assertTrue(word.id.startsWith(WakeWords.NAME_PREFIX))
    }

    @Test fun `a name that cannot be spelled falls back to the chosen preset`() {
        assertEquals(
            WakeWords.NI_HAO_DIKA,
            WakeWordRuntime.wakeWord(
                VoiceConfig(
                    agentName = "Лео",
                    wakeWordId = WakeWords.NI_HAO_DIKA.id,
                    wakeWordEnabled = true,
                ),
                lexicon,
            ),
        )
        // No name typed yet: the preset the driver has (default 嗨迪卡) still wakes the car.
        assertEquals(WakeWords.DEFAULT, WakeWordRuntime.wakeWord(VoiceConfig(agentName = "  "), lexicon))
    }

    @Test fun `switching follow off hands the phrase back to the presets`() {
        assertEquals(
            WakeWords.XIAO_DI,
            WakeWordRuntime.wakeWord(
                VoiceConfig(agentName = "小迪", wakeWordId = WakeWords.XIAO_DI.id, wakeWordFollowsName = false),
                lexicon,
            ),
        )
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
