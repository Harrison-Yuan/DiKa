package com.dika.app.voice

import com.dika.voice.core.VoiceText
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTextCorpusTest {

    @Test
    fun `fold matches legacy Russian token split across entire RuGoldenCorpus`() {
        val nonWord = Regex("[^\\p{L}\\p{Nd} ]")
        val whitespace = Regex("\\s+")
        fun legacySplit(u: String): List<String> = u.lowercase()
            .replace('ё', 'е')
            .replace(nonWord, " ")
            .split(whitespace)
            .filter { it.isNotBlank() }

        for (row in RuGoldenCorpus.load()) {
            val u = row.utterance
            val folded = VoiceText.fold(u).split(" ").filter { it.isNotEmpty() }
            val legacy = legacySplit(u)
            assertEquals("Differs on utterance: \"$u\"", legacy, folded)
        }
    }
}
