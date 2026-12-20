package com.dika.voice.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wake phrase table and the gate that turns a keyword-spotter decode into a wake. Both are pure:
 * the model and the microphone stay out of these tests on purpose.
 */
class WakeWordTest {

    private val cooldown = WakeWordDetector.DEFAULT_COOLDOWN_MS

    @Test fun `a phrase line is the phrase, its tuning and the display form`() {
        assertEquals("嗨迪卡 :2.0 #0.35 @嗨迪卡", WakeWords.HI_DIKA.keywordLine())
        assertEquals("小迪 :2.0 #0.35 @小迪", WakeWords.XIAO_DI.keywordLine())
    }

    @Test fun `explicit tokens win over the phrase, for a syllable-vocabulary model`() {
        val spelled = WakeWord("xiao-di", "小迪", tokens = listOf("x", "iǎo", "d", "í"))
        assertEquals("x iǎo d í @小迪", spelled.keywordLine())
    }

    @Test fun `a phrase without tuning carries no score or threshold item`() {
        assertEquals("嗨迪卡 @嗨迪卡", WakeWord("x", "嗨迪卡").keywordLine())
    }

    @Test fun `every offered line is one phrase with no doubled spaces`() {
        for (word in WakeWords.ALL) {
            val line = word.keywordLine()
            assertTrue(word.id, word.display.isNotBlank())
            assertTrue(word.id, line.endsWith(" @${word.display}"))
            assertFalse(word.id, line.contains("  "))
        }
    }

    @Test fun `the keywords file carries only the phrase the driver chose`() {
        assertEquals("你好迪卡 :2.0 #0.35 @你好迪卡\n", WakeWords.keywordsFile(WakeWords.NI_HAO_DIKA))
        assertFalse(WakeWords.keywordsFile(WakeWords.HI_DIKA).contains(WakeWords.XIAO_DI.display))
    }

    @Test fun `an unknown id falls back to the default phrase`() {
        assertEquals(WakeWords.DEFAULT, WakeWords.byId("no-such-phrase"))
        assertEquals(WakeWords.DEFAULT, WakeWords.byId(null))
        assertEquals(WakeWords.NI_HAO_DIKA, WakeWords.byId("ni-hao-dika"))
    }

    /** The default must not be what the stock assistant answers to, or one call wakes two agents. */
    @Test fun `the default phrase is not the stock wake word`() {
        assertNotEquals(WakeWords.XIAO_DI.display, WakeWords.DEFAULT.display)
        assertEquals(WakeWords.HI_DIKA, WakeWords.DEFAULT)
    }

    @Test fun `a decode naming the chosen phrase wakes`() {
        assertTrue(
            WakeWordDetector.accept(
                keyword = "嗨迪卡", expected = "嗨迪卡", now = 10_000L,
                lastHitAt = 0L, suppressedUntil = 0L, cooldownMs = cooldown,
            )
        )
    }

    @Test fun `a decode naming anything else does not wake`() {
        assertFalse(WakeWordDetector.accept("小迪", "嗨迪卡", 10_000L, 0L, 0L, cooldown))
        assertFalse(WakeWordDetector.accept("", "嗨迪卡", 10_000L, 0L, 0L, cooldown))
    }

    @Test fun `spaces around the decode do not hide the phrase`() {
        assertTrue(WakeWordDetector.accept(" 嗨迪卡 ", "嗨迪卡", 10_000L, 0L, 0L, cooldown))
    }

    @Test fun `a second hit inside the cooldown is the same utterance`() {
        val first = 1_000L
        assertFalse(WakeWordDetector.accept("嗨迪卡", "嗨迪卡", first + cooldown - 1, first, 0L, cooldown))
        assertTrue(WakeWordDetector.accept("嗨迪卡", "嗨迪卡", first + cooldown, first, 0L, cooldown))
    }

    @Test fun `a hit while the agent's own voice is on the speakers is dropped`() {
        assertFalse(
            WakeWordDetector.accept(
                keyword = "嗨迪卡", expected = "嗨迪卡", now = 2_000L,
                lastHitAt = 0L, suppressedUntil = 3_000L, cooldownMs = cooldown,
            )
        )
        assertTrue(WakeWordDetector.accept("嗨迪卡", "嗨迪卡", 3_000L, 0L, 3_000L, cooldown))
    }
}
