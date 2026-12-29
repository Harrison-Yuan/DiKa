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

    /** The shipped model's metadata says `model_type=zipformer2`; forcing the v1 `zipformer` loader made
     *  sherpa-onnx abort the process in the native constructor (2026-12, every owner car). Leaving the
     *  type empty lets sherpa read it from the model, which is what upstream's kws invocation does. */
    @Test fun `the spotter leaves the model type to the model metadata`() {
        val det = WakeWordDetector(
            assets = null,
            stagedDir = null,
            keywordsPath = "keywords.txt",
            word = WakeWords.DEFAULT,
        )

        assertEquals("", det.onlineModelConfig().modelType)
    }

    @Test fun `a phrase line is the spelled tokens, the tuning and the label`() {
        assertEquals(
            listOf("h āi d í k ǎ :2.0 #0.35 @嗨迪卡"),
            WakeWords.HI_DIKA.keywordLines(),
        )
        assertEquals(listOf("x iǎo d í :2.0 #0.35 @小迪"), WakeWords.XIAO_DI.keywordLines())
    }

    /** The crash this format exists to prevent: sherpa splits the line on spaces, and text it cannot
     *  find in tokens.txt is an unknown token, which it answers by ending the process. */
    @Test fun `a phrase line never carries the written phrase where tokens belong`() {
        for (word in WakeWords.ALL) {
            val line = word.keywordLines().single()
            val tokens = line.substringBefore(" @").substringBefore(" :").split(" ")
            assertTrue(word.id, tokens.isNotEmpty())
            assertTrue(word.id, tokens.none { it.any { c -> c in '一'..'龥' } })
        }
    }

    @Test fun `a polyphonic name is one line per reading, under one label`() {
        val word = WakeWord(
            id = "name-1",
            display = "单单",
            sequences = listOf(listOf("d", "ān", "d", "ān"), listOf("sh", "àn", "d", "ān")),
            score = WakeWords.DEFAULT_SCORE,
            threshold = WakeWords.DEFAULT_THRESHOLD,
        )
        assertEquals(
            listOf(
                "d ān d ān :2.0 #0.35 @单单",
                "sh àn d ān :2.0 #0.35 @单单",
            ),
            word.keywordLines(),
        )
        assertEquals(word.keywordLines().joinToString("\n", postfix = "\n"), WakeWords.keywordsFile(word))
    }

    @Test fun `a phrase without tuning carries no score or threshold item`() {
        assertEquals(
            listOf("h āi @嗨迪卡"),
            WakeWord("x", "嗨迪卡", sequences = listOf(listOf("h", "āi"))).keywordLines(),
        )
    }

    @Test fun `every offered line is one phrase with no doubled spaces`() {
        for (word in WakeWords.ALL) {
            val line = word.keywordLines().single()
            assertTrue(word.id, word.display.isNotBlank())
            assertFalse(word.id, word.display.contains(" "))
            assertTrue(word.id, line.endsWith(" @${word.display}"))
            assertFalse(word.id, line.contains("  "))
        }
    }

    @Test fun `the keywords file carries only the phrase the driver chose`() {
        val file = WakeWords.keywordsFile(WakeWords.NI_HAO_DIKA)
        assertEquals("n ǐ h ǎo d í k ǎ :2.0 #0.35 @你好迪卡\n", file)
        assertFalse(file.contains(WakeWords.XIAO_DI.display))
    }

    @Test fun `a phrase the model cannot read is refused before the native call`() {
        val tokens = setOf("h", "āi", "d", "í", "k", "ǎ")
        assertTrue(WakeWords.spellable(WakeWords.HI_DIKA, tokens))
        assertFalse("an empty vocabulary means we know nothing", WakeWords.spellable(WakeWords.HI_DIKA, emptySet()))
        assertFalse(
            "raw text is not a token sequence",
            WakeWords.spellable(WakeWord("x", "嗨迪卡", sequences = listOf(listOf("嗨迪卡"))), tokens),
        )
        assertFalse(
            "a phrase with no spelling at all",
            WakeWords.spellable(WakeWord("x", "嗨迪卡", sequences = emptyList()), tokens),
        )
    }

    @Test fun `a name compiled into a phrase keeps a file-safe id`() {
        val word = WakeWords.forName(WakePhrase("小迪", listOf(listOf("x", "iǎo", "d", "í"))))
        assertTrue(word.id, word.id.startsWith(WakeWords.NAME_PREFIX))
        assertEquals("小迪", word.display)
        assertFalse("an id becomes a file name", word.id.any { !it.isLetterOrDigit() && it != '-' && it != '_' })
        assertEquals(word.id, WakeWords.forName(WakePhrase("小迪", listOf(listOf("x", "iǎo")))).id)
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
