package com.dika.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.nlu.VoiceLangPack
import com.dika.voice.nlu.VoiceNormalizer

/**
 * Every row of the Simplified Chinese golden corpus: danger rows and spoken shares never open any
 * window or the sunroof wider than asked, and accuracy matches the Chinese command table.
 */
class ZhCommandGoldenAccuracyTest {

    private val minOverallAccuracy = 1.0

    @Test fun never_opens_more_than_asked() {
        val rows = ZhGoldenCorpus.load()
        assertTrue("corpus has only ${rows.size} rows", rows.size >= 180)
        val failures = mutableListOf<String>()
        rows.forEach { row ->
            val actual = ZhGoldenCorpus.actual(row)
            if (row.danger && RuGoldenCorpus.doesMoreThanExpected(row.expected, actual)) {
                failures += "\"${row.utterance}\" => $actual opens more than ${row.expected}"
            }
            if (ZhGoldenCorpus.opensWiderThanSpoken(row.utterance, actual)) {
                failures += "\"${row.utterance}\" => $actual opens wider than it says"
            }
        }
        assertTrue("${failures.size} failing rows:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    @Test fun corpus_is_big_and_covers_every_category() {
        val rows = ZhGoldenCorpus.load()
        assertTrue("corpus has only ${rows.size} rows", rows.size >= 180)
        val categories = rows.map { it.category }.toSet()
        assertTrue(
            categories.joinToString(),
            categories.containsAll(
                listOf(
                    "windows", "sunroof", "seats", "climate", "fan",
                    "mirrors", "steering heat", "locks", "media", "navigation", "questions", "misc",
                ),
            ),
        )
    }

    @Test fun no_duplicate_utterance_with_different_expected() {
        val seen = HashMap<List<String>, Pair<String, String>>()
        val collisions = mutableListOf<String>()
        ZhGoldenCorpus.load().forEach { row ->
            val key = VoiceLangPack.ZH.words(row.utterance)
            val prev = seen.putIfAbsent(key, row.utterance to row.expected)
            if (prev != null && prev.second != row.expected) {
                collisions += "\"${row.utterance}\" (${row.expected}) collides on $key with \"${prev.first}\" (${prev.second})"
            }
        }
        assertTrue(collisions.joinToString("\n"), collisions.isEmpty())
    }

    @Test fun overall_accuracy_does_not_regress() {
        val rows = ZhGoldenCorpus.load()
        val scores = RuGoldenCorpus.score(rows, ZhGoldenCorpus::actual)
        scores.forEach {
            println("[zh-golden] %-14s %3d/%3d %.1f%%".format(it.category, it.correct, it.total, it.accuracy * 100))
        }
        val misses = rows.filter { ZhGoldenCorpus.actual(it) != it.expected }
            .joinToString("\n") { "\"${it.utterance}\" => ${ZhGoldenCorpus.actual(it)} (want ${it.expected})" }
        val overall = scores.last()
        assertTrue("accuracy ${overall.accuracy} < $minOverallAccuracy\n$misses", overall.accuracy >= minOverallAccuracy)
    }

    @Test fun spoken_share_oracle_reads_chinese_shares() {
        assertEquals(50, ZhGoldenCorpus.spokenShare("主驾车窗开一半"))
        assertEquals(50, ZhGoldenCorpus.spokenShare("打开车窗到百分之五十"))
        assertEquals(30, ZhGoldenCorpus.spokenShare("打开车窗到30"))
        assertEquals(10, ZhGoldenCorpus.spokenShare("车窗留条缝"))
        assertEquals(10, ZhGoldenCorpus.spokenShare("打开车窗一点"))
        assertEquals(100, ZhGoldenCorpus.spokenShare("全部车窗打开"))
    }

    @Test fun a_number_in_a_chinese_phrase_is_a_share_the_oracle_reads() {
        val blind = ZhGoldenCorpus.load().filter { row ->
            val w = VoiceLangPack.ZH.words(row.utterance)
            val aperture = row.category == "windows" || row.category == "sunroof"
            aperture && w.any { VoiceNormalizer.number(it) != null } && ZhGoldenCorpus.spokenShare(row.utterance) == null
        }
        assertTrue(blind.joinToString("\n") { it.utterance }, blind.isEmpty())
    }
}
