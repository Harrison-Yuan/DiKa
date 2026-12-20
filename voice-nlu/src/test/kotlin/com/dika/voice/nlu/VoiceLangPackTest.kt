package com.dika.voice.nlu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.dika.voice.core.VoiceLanguage

class VoiceLangPackTest {

    @Test fun of_resolves_ru_en_es_zh_only_and_exposes_resources() {
        assertEquals(VoiceLangPack.RU, VoiceLangPack.of(VoiceLanguage.RU))
        assertEquals(VoiceLangPack.EN, VoiceLangPack.of(VoiceLanguage.EN))
        assertEquals(VoiceLangPack.ES, VoiceLangPack.of(VoiceLanguage.ES))
        assertEquals(VoiceLangPack.ZH, VoiceLangPack.of(VoiceLanguage.ZH))
        assertEquals(VoiceLanguage.RU, VoiceLangPack.RU.language)
        assertEquals(VoiceLanguage.EN, VoiceLangPack.EN.language)
        assertEquals(VoiceLanguage.ES, VoiceLangPack.ES.language)
        assertEquals(VoiceLanguage.ZH, VoiceLangPack.ZH.language)
        assertEquals("voice/ru_commands.txt", VoiceLangPack.RU.resource)
        assertEquals("voice/en_commands.txt", VoiceLangPack.EN.resource)
        assertEquals("voice/es_commands.txt", VoiceLangPack.ES.resource)
        assertEquals("voice/zh_commands.txt", VoiceLangPack.ZH.resource)

        assertEquals(
            setOf(VoiceLanguage.RU, VoiceLanguage.EN, VoiceLanguage.ES, VoiceLanguage.ZH),
            VoiceLangPack.entries.map { it.language }.toSet(),
        )
        val offlineTables = setOf(
            VoiceLanguage.RU, VoiceLanguage.EN, VoiceLanguage.ES, VoiceLanguage.ZH,
        )
        for (lang in VoiceLanguage.entries - offlineTables) {
            assertNull("expected null pack for $lang", VoiceLangPack.of(lang))
        }
    }

    @Test fun ru_matches_legacy_russian_words_and_split() {
        val sample = "Пожалуйста, открой окно на двадцать пять процентов"
        val expected = listOf("открой", "окно", "на", "25", "процентов")
        assertEquals(expected, VoiceLangPack.RU.words(sample))
        assertEquals(VoiceDictionary.words(sample), VoiceLangPack.RU.words(sample))

        assertEquals(
            listOf(listOf("открой", "окно"), listOf("закрой", "люк")),
            VoiceLangPack.RU.split(VoiceLangPack.RU.words("открой окно и закрой люк")),
        )
        assertEquals(
            listOf(listOf("открой", "окно"), listOf("закрой", "люк")),
            VoiceLangPack.RU.split(VoiceLangPack.RU.words("открой окно а также закрой люк")),
        )
    }

    @Test fun en_tokens_normalize_v4_punctuation_units_signs_and_ac() {
        assertEquals(listOf("open", "the", "window", "please"), VoiceLangPack.EN.tokens("Open the window, please."))
        assertEquals(listOf("set", "22", "degrees"), VoiceLangPack.EN.tokens("Set 22°C"))
        assertEquals(listOf("22", "degrees"), VoiceLangPack.EN.tokens("22°"))
        assertEquals(listOf("22", "degrees"), VoiceLangPack.EN.tokens("22 °C"))
        assertEquals(listOf("22", "degrees"), VoiceLangPack.EN.tokens("22°c"))
        assertEquals(listOf("50", "percent"), VoiceLangPack.EN.tokens("50%"))
        assertEquals(listOf("plus", "1", "degree"), VoiceLangPack.EN.tokens("+1 degree"))
        assertEquals(listOf("minus", "1", "degree"), VoiceLangPack.EN.tokens("-1 degree"))
        assertEquals(listOf("minus", "2"), VoiceLangPack.EN.tokens("−2"))
        assertEquals(listOf("twenty", "two"), VoiceLangPack.EN.tokens("twenty-two"))
        assertEquals(listOf("whats", "the", "range"), VoiceLangPack.EN.tokens("What's the range?"))
        assertEquals(listOf("turn", "on", "the", "ac"), VoiceLangPack.EN.tokens("Turn on the A/C"))
        assertEquals(listOf("ac"), VoiceLangPack.EN.tokens("a / c"))
        assertEquals(listOf("ac"), VoiceLangPack.EN.tokens("AC"))
    }

    @Test fun en_digits_convert_english_number_words_and_keep_others() {
        fun d(text: String) = VoiceLangPack.EN.digits(VoiceLangPack.EN.tokens(text))

        assertEquals(listOf("0"), d("zero"))
        assertEquals(listOf("5"), d("five"))
        assertEquals(listOf("19"), d("nineteen"))
        assertEquals(listOf("20"), d("twenty"))
        assertEquals(listOf("22"), d("twenty two"))
        assertEquals(listOf("99"), d("ninety nine"))
        assertEquals(listOf("100"), d("one hundred"))
        assertEquals(listOf("100"), d("hundred"))
        assertEquals(listOf("35", "percent"), d("thirty five percent"))
        assertEquals(listOf("22"), d("22"))
        assertEquals(listOf("open", "window"), d("open window"))
    }

    @Test fun en_fillers_drop_single_words_and_sequences_only_as_a_whole() {
        assertEquals(
            listOf("open", "window"),
            VoiceLangPack.EN.words("Hey, could you please open the window?"),
        )
        assertEquals(
            listOf("close", "sunroof"),
            VoiceLangPack.EN.words("I want to close the sunroof, thanks"),
        )
        assertEquals(
            listOf("open", "window", "little"),
            VoiceLangPack.EN.words("I'd like to open the window a little"),
        )
        assertEquals(emptyList<String>(), VoiceLangPack.EN.words("thank you"))
        assertEquals(
            listOf("you", "can", "open", "window"),
            VoiceLangPack.EN.words("you can open the window"),
        )
        assertEquals(
            listOf("open", "window", "100", "percent"),
            VoiceLangPack.EN.words("open the window a hundred percent"),
        )
        assertEquals(
            listOf("open", "window"),
            VoiceLangPack.EN.dropFillers(listOf("okay", "ok", "can", "you", "open", "an", "window", "just", "me")),
        )
        assertEquals(
            listOf("open", "sunroof"),
            VoiceLangPack.EN.words("Would you, will you, I would like to open the sunroof"),
        )
        assertEquals(
            listOf("want", "to", "thank"),
            VoiceLangPack.EN.dropFillers(listOf("want", "to", "thank")),
        )
    }

    @Test fun en_split_breaks_on_and_and_also_and_then() {
        val expected = listOf(listOf("open", "window"), listOf("close", "sunroof"))
        assertEquals(expected, VoiceLangPack.EN.split(VoiceLangPack.EN.words("open window and close sunroof")))
        assertEquals(expected, VoiceLangPack.EN.split(VoiceLangPack.EN.words("open window and also close sunroof")))
        assertEquals(expected, VoiceLangPack.EN.split(VoiceLangPack.EN.words("open window and then close sunroof")))
    }

    @Test fun es_words_and_split_handle_accents_fillers_numbers_and_compounds() {
        assertEquals(
            listOf("abre", "la", "ventana", "a", "25", "por", "ciento"),
            VoiceLangPack.ES.words("Por favor, abre la ventana a veinticinco por ciento"),
        )
        assertEquals(
            listOf("pon", "la", "temperatura", "en", "32", "grados"),
            VoiceLangPack.ES.words("Oye, pon la temperatura en treinta y dos grados"),
        )
        assertEquals(
            listOf(listOf("abre", "la", "ventana"), listOf("cierra", "el", "techo")),
            VoiceLangPack.ES.split(VoiceLangPack.ES.words("abre la ventana y cierra el techo")),
        )
    }

    // Mandarin is written without spaces, so the pack cuts it to characters and keeps a number whole.
    @Test fun zh_tokens_split_by_character_and_keep_digit_runs_and_units() {
        assertEquals(listOf("打", "开", "车", "窗"), VoiceLangPack.ZH.tokens("打开车窗。"))
        assertEquals(listOf("打", "开", "22", "度"), VoiceLangPack.ZH.tokens("打开22℃"))
        assertEquals(listOf("打", "开", "22", "度"), VoiceLangPack.ZH.tokens("打开22°C"))
        assertEquals(listOf("设", "置", "22"), VoiceLangPack.ZH.tokens("设置２２"))
        assertEquals(listOf("打", "开", "50", "百", "分", "之"), VoiceLangPack.ZH.tokens("打开50%"))
        assertEquals(listOf("打", "开", "百", "分", "之", "50"), VoiceLangPack.ZH.tokens("打开百分之50"))
    }

    @Test fun zh_digits_read_mandarin_numerals_and_drop_the_percent_prefix() {
        fun d(text: String) = VoiceLangPack.ZH.digits(VoiceLangPack.ZH.tokens(text))

        assertEquals(listOf("2"), d("两"))
        assertEquals(listOf("10"), d("十"))
        assertEquals(listOf("16"), d("十六"))
        assertEquals(listOf("22"), d("二十二"))
        assertEquals(listOf("33"), d("三十三"))
        assertEquals(listOf("100"), d("一百"))
        assertEquals(listOf("200"), d("两百"))
        assertEquals(listOf("50"), d("百分之五十"))
        assertEquals(listOf("打", "开", "50"), d("打开百分之50"))
        assertEquals(listOf("打", "开", "车", "窗"), d("打开车窗"))
        assertEquals(listOf("最", "大"), d("最大"))
    }

    @Test fun zh_words_drop_politeness_characters_and_filler_runs() {
        assertEquals(listOf("车", "窗", "打", "开"), VoiceLangPack.ZH.words("请帮我把车窗打开"))
        assertEquals(listOf("车", "窗", "打", "开"), VoiceLangPack.ZH.words("麻烦把车窗打开一下好吗"))
        assertEquals(listOf("天", "窗", "关", "闭"), VoiceLangPack.ZH.words("天窗关闭了吧"))
        assertEquals(listOf("空", "调", "调", "到", "22", "度"), VoiceLangPack.ZH.words("空调调到二十二度"))
        assertEquals(listOf("打", "开", "座", "椅", "加", "热"), VoiceLangPack.ZH.words("我想打开座椅加热"))
        assertEquals(listOf("打", "开", "车", "窗"), VoiceLangPack.ZH.words("你能不能打开车窗"))
        assertEquals(listOf("天", "窗"), VoiceLangPack.ZH.words("马上把天窗"))
    }

    @Test fun zh_split_breaks_on_then_and_another_verb() {
        val expected = listOf(listOf("打", "开", "车", "窗"), listOf("关", "闭", "天", "窗"))
        assertEquals(expected, VoiceLangPack.ZH.split(VoiceLangPack.ZH.words("打开车窗然后关闭天窗")))
        assertEquals(expected, VoiceLangPack.ZH.split(VoiceLangPack.ZH.words("打开车窗再关闭天窗")))
        assertEquals(expected, VoiceLangPack.ZH.split(VoiceLangPack.ZH.words("打开车窗顺便关闭天窗")))
        assertEquals(expected, VoiceLangPack.ZH.split(VoiceLangPack.ZH.words("打开车窗还有关闭天窗")))
    }
}
