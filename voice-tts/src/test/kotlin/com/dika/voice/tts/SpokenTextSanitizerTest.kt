package com.dika.voice.tts

import com.dika.voice.core.VoiceLanguage
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What an offline voice is actually handed. The unit table matters most for Chinese: its rule FSTs read
 * digits, dates and phone numbers, but nobody teaches a VITS checkpoint what "kWh" is, so without these
 * the assistant reads its own car numbers with the units missing.
 */
class SpokenTextSanitizerTest {

    private fun zh(text: String) = SpokenTextSanitizer.sanitize(text, VoiceLanguage.ZH)

    @Test fun `chinese units are spoken as words`() {
        val cases = mapOf(
            "续航还有 350km" to "续航还有 350公里",
            "时速 120 km/h 很稳" to "时速 120公里每小时 很稳",
            "平均电耗 15kWh" to "平均电耗 15度",
            "车内 22℃，车外 11℃" to "车内 22度，车外 11度",
            "电量 78%" to "电量 百分之78",
            "胎压 250kPa" to "胎压 250千帕",
            "充电功率 88kW" to "充电功率 88千瓦",
            "还要 2h 才充满" to "还要 2小时 才充满",
        )
        for ((input, expected) in cases) assertEquals(input, expected, zh(input))
    }

    /** A unit letter with no number in front of it is part of a word, not a measurement: rewriting «DM-i»
     *  or a Latin place name would turn an unpolished sentence into a wrong one. */
    @Test fun `units without a number in front are left alone`() {
        val text = "BMW 的 km 表显和 DM-i 平台"
        assertEquals(text, zh(text))
    }

    @Test fun `markdown, links and emoji never reach the voice`() {
        assertEquals(
            "先看 电量，详情再看续航",
            zh("**先看** `电量`，[详情](https://x.cn/a)再看续航 🚗"),
        )
    }

    @Test fun `russian units still expand, because that table is why this exists`() {
        assertEquals(
            "Расход 15 киловатт-часов на трассе",
            SpokenTextSanitizer.sanitize("Расход 15 кВт·ч на трассе", VoiceLanguage.RU),
        )
    }

    /** An online voice has a real lexicon and its own normalizer; the substitutions exist for the
     *  offline one, so `expandUnits` is the offline flag and not a preference. */
    @Test fun `expandUnits off keeps the text as written`() {
        assertEquals("平均电耗 15kWh", SpokenTextSanitizer.sanitize("平均电耗 15kWh", VoiceLanguage.ZH, expandUnits = false))
    }
}
