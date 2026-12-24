package com.dika.app.voice

import com.dika.voice.core.VoiceText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.nlu.hasOfflineCommands
import com.dika.voice.core.VoiceGender
import com.dika.voice.agent.AgentPersona

class VoiceLanguageTest {

    @Test
    fun `entries codes match expected order`() {
        assertEquals(
            listOf("ru", "en", "es", "zh", "pl", "ro", "uk", "kk", "uz", "ar", "de", "tr"),
            VoiceLanguage.entries.map { it.code },
        )
    }

    // A fresh install speaks Chinese: it is recognized on the head unit and has a phrase table,
    // so neither a cloud key nor a network is needed for the vehicle commands.
    @Test
    fun `fromCode resolves known codes and falls back to ZH, PREF_KEY matches`() {
        assertEquals(VoiceLanguage.EN, VoiceLanguage.fromCode("en"))
        assertEquals(VoiceLanguage.ES, VoiceLanguage.fromCode("es"))
        assertEquals(VoiceLanguage.RU, VoiceLanguage.fromCode("ru"))
        assertEquals(VoiceLanguage.ZH, VoiceLanguage.fromCode("zh"))
        assertEquals(VoiceLanguage.TR, VoiceLanguage.fromCode("tr"))
        assertEquals(VoiceLanguage.ZH, VoiceLanguage.DEFAULT)
        assertEquals(VoiceLanguage.ZH, VoiceLanguage.fromCode(null))
        assertEquals(VoiceLanguage.ZH, VoiceLanguage.fromCode(""))
        assertEquals(VoiceLanguage.ZH, VoiceLanguage.fromCode("xx"))
        assertEquals("voice_language", VoiceLanguage.PREF_KEY)
    }

    @Test
    fun `only ZH and EN are selectable assistant languages`() {
        assertEquals(listOf(VoiceLanguage.ZH, VoiceLanguage.EN), VoiceLanguage.SELECTABLE)
    }

    @Test
    fun `offline is true only for RU, EN, ES, and ZH`() {
        assertEquals(
            setOf(VoiceLanguage.RU, VoiceLanguage.EN, VoiceLanguage.ES, VoiceLanguage.ZH),
            VoiceLanguage.entries.filter { it.offline }.toSet(),
        )
    }

    @Test
    fun `a language with a phrase table is exactly a language that works without a key`() {
        assertEquals(
            setOf(VoiceLanguage.RU, VoiceLanguage.EN, VoiceLanguage.ES, VoiceLanguage.ZH),
            VoiceLanguage.entries.filter { it.hasOfflineCommands }.toSet(),
        )
        assertTrue(VoiceLanguage.DEFAULT.hasOfflineCommands)
    }

    @Test
    fun `all languages have non-blank labels and phrases and distinct nativeNames`() {
        VoiceLanguage.entries.forEach { lang ->
            assertTrue("${lang.name}.done", lang.done.isNotBlank())
            assertTrue("${lang.name}.failed", lang.failed.isNotBlank())
            assertTrue("${lang.name}.notUnderstood", lang.notUnderstood.isNotBlank())
            assertTrue("${lang.name}.testPhrase", lang.testPhrase.isNotBlank())
            assertTrue("${lang.name}.previewPhrase", lang.previewPhrase.isNotBlank())
            assertTrue("${lang.name}.nativeName", lang.nativeName.isNotBlank())
            assertTrue("${lang.name}.promptName", lang.promptName.isNotBlank())
        }
        assertEquals(
            VoiceLanguage.entries.size,
            VoiceLanguage.entries.map { it.nativeName }.distinct().size,
        )
    }

    @Test
    fun `RU and EN metadata and phrases match pinned strings`() {
        assertEquals("Готово", VoiceLanguage.RU.done)
        assertEquals("Не получилось", VoiceLanguage.RU.failed)
        assertEquals("Не понял", VoiceLanguage.RU.notUnderstood)
        assertEquals("Какой заряд батареи?", VoiceLanguage.RU.testPhrase)
        assertEquals(
            "Заряд батареи семьдесят два процента, запас хода около трёхсот десяти километров. Включаю подогрев руля.",
            VoiceLanguage.RU.previewPhrase,
        )
        assertEquals("Русский", VoiceLanguage.RU.nativeName)
        assertEquals("Russian", VoiceLanguage.RU.promptName)

        assertEquals("English", VoiceLanguage.EN.nativeName)
        assertEquals("English", VoiceLanguage.EN.promptName)

        assertEquals("es", VoiceLanguage.ES.code)
        assertEquals("Español", VoiceLanguage.ES.nativeName)
        assertEquals("Spanish", VoiceLanguage.ES.promptName)
        assertTrue(VoiceLanguage.ES.offline)
        assertEquals("Listo", VoiceLanguage.ES.done)
        assertEquals("No funcionó", VoiceLanguage.ES.failed)
        assertEquals("No entendí", VoiceLanguage.ES.notUnderstood)
    }

    @Test
    fun `ZH is recognized on the head unit and speaks Simplified Chinese`() {
        assertEquals("zh", VoiceLanguage.ZH.code)
        assertEquals("简体中文", VoiceLanguage.ZH.nativeName)
        assertEquals("Chinese", VoiceLanguage.ZH.promptName)
        assertTrue(VoiceLanguage.ZH.offline)
        assertEquals("已完成", VoiceLanguage.ZH.done)
        assertEquals("没能执行", VoiceLanguage.ZH.failed)
        assertEquals("没听懂", VoiceLanguage.ZH.notUnderstood)
        assertEquals("已完成", VoiceLanguage.ZH.outcome("Готово"))
        assertEquals("已完成", VoiceLanguage.ZH.outcome("Выполняю"))
        assertEquals("没能执行", VoiceLanguage.ZH.outcome("Ошибка"))
        assertNull(VoiceLanguage.ZH.outcome("车外5度"))
        assertTrue(VoiceText.isQuestion(VoiceLanguage.ZH.testPhrase))
    }

    @Test
    fun `every language testPhrase including Arabic is a question`() {
        assertTrue(VoiceText.isQuestion(VoiceLanguage.AR.testPhrase))
        VoiceLanguage.entries.forEach { lang ->
            assertTrue("${lang.name}.testPhrase is not a question: ${lang.testPhrase}", VoiceText.isQuestion(lang.testPhrase))
        }
    }

    @Test
    fun `outcome maps canonical Russian keys for DE and RU and returns null for free text`() {
        assertEquals(VoiceLanguage.DE.done, VoiceLanguage.DE.outcome("Готово"))
        assertEquals(VoiceLanguage.DE.done, VoiceLanguage.DE.outcome("Выполняю"))
        assertEquals(VoiceLanguage.DE.failed, VoiceLanguage.DE.outcome("Не получилось"))
        assertEquals(VoiceLanguage.DE.failed, VoiceLanguage.DE.outcome("Ошибка"))
        assertEquals(VoiceLanguage.DE.notUnderstood, VoiceLanguage.DE.outcome("Не понял"))
        assertNull(VoiceLanguage.DE.outcome("Снаружи 5 градусов"))

        assertEquals("Готово", VoiceLanguage.RU.outcome("Готово"))
        assertEquals(VoiceLanguage.RU.done, VoiceLanguage.RU.outcome("Выполняю"))
        assertEquals(VoiceLanguage.RU.failed, VoiceLanguage.RU.outcome("Не получилось"))
        assertEquals(VoiceLanguage.RU.failed, VoiceLanguage.RU.outcome("Ошибка"))
        assertEquals(VoiceLanguage.RU.notUnderstood, VoiceLanguage.RU.outcome("Не понял"))
        assertNull(VoiceLanguage.RU.outcome("Снаружи 5 градусов"))
    }

    @Test
    fun `outcomePhrases returns persona phrases for Russian and language outcomes otherwise`() {
        assertEquals(
            AgentPersona.NAVIGATOR.phrases(VoiceGender.MALE),
            VoiceLanguage.RU.outcomePhrases(AgentPersona.NAVIGATOR, VoiceGender.MALE),
        )
        assertEquals(
            listOf(VoiceLanguage.DE.done, VoiceLanguage.DE.failed, VoiceLanguage.DE.notUnderstood),
            VoiceLanguage.DE.outcomePhrases(AgentPersona.SNARKY, VoiceGender.FEMALE),
        )
    }
}
