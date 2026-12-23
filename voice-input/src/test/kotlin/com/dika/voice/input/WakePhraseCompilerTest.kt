package com.dika.voice.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Name → keyword tokens, with hand-written tables so the rules are tested without the 1.8 MB of
 * generated data (that data has its own test, [WakeLexiconTest], against the real model vocabulary).
 */
class WakePhraseCompilerTest {

    private val lexicon = WakeLexicon.of(
        han = mapOf(
            "小" to listOf(listOf("x", "iǎo")),
            "迪" to listOf(listOf("d", "í")),
            "卡" to listOf(listOf("k", "ǎ"), listOf("q", "iǎ")),
            "单" to listOf(listOf("d", "ān"), listOf("sh", "àn")),
            "3" to listOf(listOf("s", "ān")),
        ),
        latin = mapOf(
            "nova" to listOf(listOf("N", "OW1", "V", "AH0")),
            "leo" to listOf(listOf("L", "IY1", "OW0"), listOf("L", "EH1", "OW0")),
            "max" to listOf(listOf("M", "AE1", "KS")),
        ),
    )

    private fun spelled(name: String): WakePhrase =
        (WakePhraseCompiler.compile(name, lexicon) as WakeCompile.Spelled).phrase

    private fun failed(name: String): WakeCompile.Unspelled =
        (WakePhraseCompiler.compile(name, lexicon) as WakeCompile.Unspelled)

    @Test fun `a Chinese name becomes its pinyin tokens`() {
        val phrase = spelled("小迪")
        assertEquals("小迪", phrase.display)
        assertEquals(listOf(listOf("x", "iǎo", "d", "í")), phrase.sequences)
    }

    @Test fun `an English name becomes its dictionary phonemes`() {
        val phrase = spelled("Nova")
        assertEquals("Nova", phrase.display)
        assertEquals(listOf(listOf("N", "OW1", "V", "AH0")), phrase.sequences.take(1))
    }

    @Test fun `two English words keep one space-free label`() {
        assertEquals("Nova_Leo", spelled("Nova Leo").display)
        assertEquals(
            listOf("N", "OW1", "V", "AH0", "L", "IY1", "OW0"),
            spelled("Nova Leo").sequences.first(),
        )
    }

    @Test fun `a mixed name is spelled across both tables`() {
        assertEquals(
            listOf("N", "OW1", "V", "AH0", "x", "iǎo"),
            spelled("Nova小").sequences.first(),
        )
        assertEquals("Nova小", spelled("Nova小").display)
    }

    @Test fun `punctuation and emoji do not break a name`() {
        assertEquals("小迪", spelled("小·迪！").display)
        assertEquals("Nova", spelled("Nova 🚗").display)
    }

    @Test fun `a digit reads as its Chinese name`() {
        assertEquals(listOf(listOf("x", "iǎo", "s", "ān")), spelled("小3").sequences.take(1))
    }

    /** A polyphonic character is worth listening for under both readings, but the budget is finite:
     *  every extra line is another way to wake the agent by accident. */
    @Test fun `a polyphonic name lists its readings, primary first and bounded`() {
        val phrase = spelled("单单")
        assertEquals(listOf("d", "ān", "d", "ān"), phrase.sequences.first())
        assertTrue(phrase.sequences.contains(listOf("sh", "àn", "d", "ān")))
        assertTrue(phrase.sequences.size <= WakePhraseCompiler.MAX_LINES)
    }

    @Test fun `an empty name says so rather than spelling nothing`() {
        assertEquals(WakePhraseError.BLANK, failed("  ！  ").error)
        assertEquals(WakePhraseError.BLANK, failed("").error)
    }

    /** Cyrillic is a letter, so it must be reported: skipping it would leave the driver believing a
     *  Russian name had set a wake word. */
    @Test fun `a script this build cannot read is named, not skipped`() {
        val failure = failed("Лео")
        assertEquals(WakePhraseError.UNSPELLABLE, failure.error)
        assertEquals(listOf("Л", "е", "о"), failure.unknown)
    }

    @Test fun `a word outside the english table is reported too`() {
        assertEquals(WakePhraseError.UNSPELLABLE, failed("Qxar").error)
        assertEquals(listOf("Qxar"), failed("Qxar").unknown)
    }

    @Test fun `a name longer than a wake phrase should be is refused`() {
        val long = "小迪卡单小迪卡单"
        assertEquals(WakePhraseError.TOO_LONG, failed(long).error)
    }

    @Test fun `the label never contains the spaces that split the keywords file`() {
        for (name in listOf("Nova Leo", "小 迪", "  Nova  ")) {
            assertTrue(name, !spelled(name).display.contains(" "))
        }
    }
}
