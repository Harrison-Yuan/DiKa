package com.dika.voice.nlu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.core.VoiceLanguage

class NluParserLanguageTest {

    @Test fun ru_and_en_are_isolated_from_each_other() {
        assertEquals(ParseResult.Command("天窗打开0"), NluParser.parse("закрой люк", VoiceLanguage.RU))
        assertEquals(NluParser.parse("закрой люк"), NluParser.parse("закрой люк", VoiceLanguage.RU))
        assertEquals(ParseResult.Command("天窗打开0"), NluParser.parse("close the sunroof", VoiceLanguage.EN))
        assertEquals(ParseResult.Command("天窗打开0"), NluParser.parse("cierra el techo", VoiceLanguage.ES))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("close the sunroof", VoiceLanguage.RU))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("закрой люк", VoiceLanguage.EN))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("cierra el techo", VoiceLanguage.RU))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("cierra el techo", VoiceLanguage.EN))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("закрой люк", VoiceLanguage.ES))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("close the sunroof", VoiceLanguage.ES))
    }

    @Test fun `languages without an offline table return unrecognized and warm up safely`() {
        // Every phrase of such a language goes to the agent: no table, no key-free commands.
        val noOfflineTable = listOf(
            VoiceLanguage.PL,
            VoiceLanguage.RO,
            VoiceLanguage.UK,
            VoiceLanguage.KK,
            VoiceLanguage.UZ,
            VoiceLanguage.AR,
            VoiceLanguage.DE,
            VoiceLanguage.TR,
        )
        assertEquals(
            VoiceLanguage.entries.toSet() -
                setOf(VoiceLanguage.RU, VoiceLanguage.EN, VoiceLanguage.ES, VoiceLanguage.ZH),
            noOfflineTable.toSet(),
        )

        for (lang in noOfflineTable) {
            NluParser.warmUp(lang)
            assertEquals("RU phrase on $lang", ParseResult.Unrecognized, NluParser.parse("закрой люк", lang))
            assertEquals("EN phrase on $lang", ParseResult.Unrecognized, NluParser.parse("close the sunroof", lang))
            assertEquals("ZH phrase on $lang", ParseResult.Unrecognized, NluParser.parse("关闭天窗", lang))
            assertEquals("empty phrase on $lang", ParseResult.Unrecognized, NluParser.parse("", lang))
        }
    }

    @Test fun zh_matches_its_own_phrases_in_every_word_order_and_ignores_other_languages() {
        NluParser.warmUp(VoiceLanguage.ZH)
        assertEquals(ParseResult.Command("天窗打开0"), NluParser.parse("关闭天窗", VoiceLanguage.ZH))
        assertEquals(ParseResult.Command("主驾打开100"), NluParser.parse("打开主驾车窗", VoiceLanguage.ZH))
        assertEquals(ParseResult.Command("车窗全开"), NluParser.parse("车窗全部打开", VoiceLanguage.ZH))
        assertEquals(
            ParseResult.Command("主驾打开100"),
            NluParser.parse("请帮我把主驾车窗打开一下", VoiceLanguage.ZH),
        )
        assertEquals(ParseResult.Command("主驾半开"), NluParser.parse("主驾车窗开一半", VoiceLanguage.ZH))
        assertEquals(ParseResult.Command("主驾通风"), NluParser.parse("打开主驾通风", VoiceLanguage.ZH))
        assertEquals(
            ParseResult.Command("设置温度22"),
            NluParser.parse("空调温度调到二十二度", VoiceLanguage.ZH),
        )
        assertEquals(
            ParseResult.Command("设置温度26"),
            NluParser.parse("设置温度到26度", VoiceLanguage.ZH),
        )
        assertEquals(ParseResult.RelativeTemp(1), NluParser.parse("我觉得冷", VoiceLanguage.ZH))
        assertEquals(
            ParseResult.Ask(VehicleQuestion.of("soc")!!),
            NluParser.parse("电池电量是多少？", VoiceLanguage.ZH),
        )
        assertEquals(ParseResult.Unrecognized, NluParser.parse("close the sunroof", VoiceLanguage.ZH))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("закрой люк", VoiceLanguage.ZH))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("cierra el techo", VoiceLanguage.ZH))
        assertEquals(ParseResult.Unrecognized, NluParser.parse("今天天气怎么样", VoiceLanguage.ZH))
    }

    @Test fun zh_compounds_run_only_when_every_part_is_a_command() {
        val expected = ParseResult.Command(listOf("主驾打开100", "天窗打开0"))
        for (joiner in listOf("然后", "再", "顺便", "还有")) {
            assertEquals(
                "joiner $joiner",
                expected,
                NluParser.parse("打开主驾车窗${joiner}关闭天窗", VoiceLanguage.ZH),
            )
        }
        // A part that is not a command of its own keeps the whole sentence for the agent.
        assertEquals(ParseResult.Unrecognized, NluParser.parse("打开主驾车窗然后播放音乐", VoiceLanguage.ZH))
    }

    @Test fun en_compounds_and_v4_forms_match_expectations() {
        val openDriver = NluParser.parse("open the driver's window", VoiceLanguage.EN) as ParseResult.Command
        val closeRoof = NluParser.parse("close the sunroof", VoiceLanguage.EN) as ParseResult.Command
        val expectedCompound = ParseResult.Command(openDriver.commands + closeRoof.commands)
        assertEquals(2, expectedCompound.commands.size)

        for (joiner in listOf("and", "and also", "and then")) {
            assertEquals(
                expectedCompound,
                NluParser.parse("open the driver's window $joiner close the sunroof", VoiceLanguage.EN),
            )
        }

        assertEquals(ParseResult.Unrecognized, NluParser.parse("open the window and", VoiceLanguage.EN))
        assertEquals(
            NluParser.parse("close the sunroof", VoiceLanguage.EN),
            NluParser.parse("Close the sunroof.", VoiceLanguage.EN),
        )

        val tempDigits = NluParser.parse("Set the temperature to 22°C.", VoiceLanguage.EN)
        val tempWords = NluParser.parse("set the temperature to twenty two degrees", VoiceLanguage.EN)
        assertTrue(tempDigits is ParseResult.Command)
        assertEquals(tempDigits, tempWords)
        assertEquals(NluParser.parse("поставь температуру двадцать два", VoiceLanguage.RU), tempDigits)
    }
}
