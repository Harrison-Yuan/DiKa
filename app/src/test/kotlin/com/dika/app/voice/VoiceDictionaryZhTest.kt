package com.dika.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.nlu.NluParser
import com.dika.voice.nlu.ParseResult
import com.dika.voice.nlu.VoiceCatalog
import com.dika.voice.nlu.VoiceDictionary
import com.dika.voice.nlu.VoiceLangPack

/**
 * The Simplified Chinese table (voice/zh_commands.txt). Because the pack cuts Mandarin into single
 * characters, a template loads only when every one of its characters survives tokenizing, folding
 * and filler dropping -- which is what these checks hold.
 */
class VoiceDictionaryZhTest {

    private val dictionary = VoiceDictionary.load(VoiceLangPack.ZH)

    private val catalog: Set<String> = VoiceCatalog.ALL.flatMapTo(HashSet()) { spec ->
        spec.value?.let { v -> (v.min..v.max).map { spec.command(it) } } ?: listOf(spec.command(null))
    }

    @Test fun the_zh_dictionary_loads_and_reports_its_size() {
        assertTrue(dictionary.templateCount > 100)
        assertTrue(dictionary.keyCount > 500)
        assertTrue(dictionary.phrases().map { it.first }.toSet().isNotEmpty())
    }

    @Test fun no_zh_phrase_runs_two_different_things() {
        val conflicts = dictionary.conflicts()
        assertTrue(conflicts.joinToString("\n"), conflicts.isEmpty())
    }

    @Test fun every_command_the_zh_dictionary_emits_is_in_the_catalog() {
        val unknown = dictionary.phrases()
            .flatMap { (phrase, r) -> ((r as? ParseResult.Command)?.commands.orEmpty()).map { phrase to it } }
            .filter { it.second !in catalog }
            .toList()
        assertTrue(unknown.joinToString("\n"), unknown.isEmpty())
    }

    @Test fun every_zh_dictionary_phrase_parses_to_its_own_result() {
        val wrong = dictionary.phrases()
            .filter { (phrase, r) -> NluParser.parse(phrase, VoiceLanguage.ZH) != r }
            .map { (phrase, r) -> "\"$phrase\" => ${NluParser.parse(phrase, VoiceLanguage.ZH)} (want $r)" }
            .toList()
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    // 请 and 一下 are dropped from every phrase, so they cannot live in a template.
    @Test fun zh_loader_rejects_fillers_and_matches_valid_template() {
        val single = assertThrows(IllegalArgumentException::class.java) {
            VoiceDictionary.parse("请打开车窗 => 车窗全开", VoiceLangPack.ZH)
        }
        assertTrue(single.message, "filler" in single.message.orEmpty())

        val sequence = assertThrows(IllegalArgumentException::class.java) {
            VoiceDictionary.parse("打开车窗一下 => 车窗全开", VoiceLangPack.ZH)
        }
        assertTrue(sequence.message, "filler" in sequence.message.orEmpty())

        val valid = VoiceDictionary.parse("打开车窗 => 车窗全开", VoiceLangPack.ZH)
        assertEquals(ParseResult.Command("车窗全开"), valid.match(listOf("打", "开", "车", "窗")))
    }

    @Test fun zh_self_test_phrase_matches_and_other_scripts_do_not() {
        assertEquals(
            ParseResult.Command("天窗打开0"),
            NluParser.parse(VoiceLangPack.ZH.selfTestPhrase, VoiceLanguage.ZH),
        )
        assertEquals(ParseResult.Unrecognized, NluParser.parse("关闭天窗", VoiceLanguage.EN))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("关闭天窗", VoiceLanguage.RU))
    }

    @Test fun zh_reads_mandarin_and_digits_numbers_alike() {
        val digits = NluParser.parse("打开主驾车窗到百分之五十", VoiceLanguage.ZH)
        val words = NluParser.parse("打开主驾车窗到50", VoiceLanguage.ZH)
        val spoken = NluParser.parse("打开主驾车窗到五十", VoiceLanguage.ZH)
        assertEquals(ParseResult.Command("主驾半开"), digits)
        assertEquals(digits, words)
        assertEquals(digits, spoken)
    }

    @Test fun zh_corpus_covers_the_distinct_outcomes_of_the_russian_one() {
        val ruDistinct = RuGoldenCorpus.load()
            .map { it.expected }
            .filter { it != RuGoldenCorpus.UNRECOGNIZED }
            .toSet()
        val zhDistinct = ZhGoldenCorpus.load()
            .map { it.expected }
            .filter { it != RuGoldenCorpus.UNRECOGNIZED }
            .toSet()
        assertTrue(
            "ZH corpus covers ${zhDistinct.size} distinct outcomes, expected >= ${ruDistinct.size - 5}",
            zhDistinct.size >= ruDistinct.size - 5,
        )
    }
}
