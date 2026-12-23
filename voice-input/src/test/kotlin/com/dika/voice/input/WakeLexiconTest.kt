package com.dika.voice.input

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shipped data, checked against the shipped model's vocabulary.
 *
 * This is the test that keeps the Song Pro crash (554/555, 2026-12-22) from coming back: the spotter is
 * built from a keywords file, and one token it does not know is a native `exit()` — not an exception, not
 * a caught failure, the process. The generated tables under `assets/wake/` are the runtime's only source
 * of tokens for a typed name, so every entry in them is checked here against tokens.txt itself.
 */
class WakeLexiconTest {

    private val pinyinTable = "src/main/assets/wake/pinyin-tokens.txt"
    private val englishTable = "src/main/assets/wake/en-tokens.txt"

    @Test fun `the model vocabulary fixture is the one from the archive`() {
        val tokens = modelTokens()
        assertEquals(263, tokens.size)
        assertTrue("the model has no Han tokens at all", tokens.none { it.any { c -> c in '一'..'龥' } })
        assertTrue(tokens.containsAll(listOf("h", "āi", "d", "í", "k", "ǎ", "AE1", "AH0", "<unk>")))
    }

    @Test fun `every spelling in the pinyin table is a token sequence the model knows`() {
        val unknown = readTable(pinyinTable).flatMap { it.value }.flatten()
            .filterNot(modelTokens()::contains).distinct()
        assertEquals("pinyin table holds tokens the model does not: $unknown", emptyList<String>(), unknown)
    }

    @Test fun `every pronunciation in the english table is a token sequence the model knows`() {
        val unknown = readTable(englishTable).flatMap { it.value }.flatten()
            .filterNot(modelTokens()::contains).distinct()
        assertEquals("english table holds tokens the model does not: $unknown", emptyList<String>(), unknown)
    }

    @Test fun `the pinyin table spells the presets exactly as they are written here`() {
        val rows = readTable(pinyinTable)
        assertEquals(listOf("h", "āi"), rows.getValue("嗨").first())
        assertEquals(listOf("d", "í"), rows.getValue("迪").first())
        assertEquals(listOf("k", "ǎ"), rows.getValue("卡").first())
        assertEquals(listOf("x", "iǎo"), rows.getValue("小").first())
        // Digits read as their Chinese names, so a name like «小3» wakes on «小三».
        assertEquals(listOf("s", "ān"), rows.getValue("3").first())
        // The presets are hand-written here, so this is where a typo in them would be caught.
        for (word in WakeWords.ALL) {
            val spelled = word.display.map { rows.getValue(it.toString()).first() }.flatten()
            assertEquals(word.id, spelled, word.sequences.first())
        }
    }

    @Test fun `the presets themselves are spellable`() {
        val tokens = modelTokens()
        for (word in WakeWords.ALL) {
            assertTrue(word.id, WakeWords.spellable(word, tokens))
        }
    }

    @Test fun `the tables parse from the file format the generator writes`() {
        val parsed = WakeLexicon.parse("# comment\n\n嗨\th āi|h ēi\n迪\td í\n")
        assertEquals(listOf(listOf("h", "āi"), listOf("h", "ēi")), parsed.getValue("嗨"))
        assertEquals(listOf(listOf("d", "í")), parsed.getValue("迪"))
        assertTrue(WakeLexicon.parse("bogus line without a tab\n").isEmpty())
    }

    /** tokens.txt as the spotter sees it, from the test resources. */
    private fun modelTokens(): Set<String> {
        val stream = WakeLexiconTest::class.java.classLoader?.getResourceAsStream("kws/tokens.txt")
        checkNotNull(stream) { "kws/tokens.txt fixture is missing from the test resources" }
        return KwsAssets.parseTokens(stream.bufferedReader().use { it.readText() })
    }

    private fun readTable(relative: String): Map<String, List<List<String>>> {
        val file = locate(relative)
        check(file.isFile) { "$relative is missing; run scripts/gen-wake-lexicon.py" }
        return WakeLexicon.parse(file.readText())
    }

    /** Gradle runs a module's tests from that module's directory; an IDE may not, so walk up a little. */
    private fun locate(relative: String): File {
        var dir: File? = File("").absoluteFile
        repeat(4) {
            val hit = File(dir, relative)
            if (hit.isFile) return hit
            dir = dir?.parentFile
        }
        return File(relative)
    }
}
