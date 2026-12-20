package com.dika.voice.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.VoiceGender

class TtsVoiceCatalogTest {

    // Every offline archive this build ships is an upstream k2-fsa release asset: no voice points
    // at a repacked foreign model, so nothing depends on a third-party release.
    @Test fun `every voice is served from the upstream k2-fsa release`() {
        TtsVoiceCatalog.ALL.forEach { v ->
            assertTrue("${v.id} -> ${v.url}", v.url.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/"))
        }
    }

    // A revision above 1 makes every install with that voice downloaded fetch it again:
    // only voices whose archive really changed may carry one.
    @Test fun `every voice stays on archive revision 1`() {
        TtsVoiceCatalog.ALL.forEach { v -> assertEquals(v.id, 1, v.archiveRevision) }
    }

    @Test fun `catalog offers only the chinese aishell3 pair`() {
        assertEquals(listOf("aishell3-m", "aishell3-f"), TtsVoiceCatalog.ALL.map { it.id })
    }

    // A retired id belonged to a foreign install (including the removed mark/sofia voices), so it
    // lands back on the Chinese voice; an install that never picked one gets the same Chinese
    // default whatever its assistant language.
    @Test fun `retired ids and every language fall back to the chinese default`() {
        listOf("mark", "sofia", "artem", "denis", "dmitri", "alena", "ruslan", "irina", "garbage").forEach { id ->
            assertEquals(id, "aishell3-m", TtsVoiceCatalog.byId(id).id)
        }
        assertEquals("aishell3-m", TtsVoiceCatalog.DEFAULT_ID)
        assertEquals(TtsVoiceCatalog.DEFAULT_ID, TtsModelManager.DEFAULT_VOICE_ID)
        VoiceLanguage.entries.forEach { lang ->
            assertEquals(lang.name, "aishell3-m", TtsVoiceCatalog.defaultFor(lang).id)
        }
        assertTrue(TtsVoiceCatalog.defaultFor(VoiceLanguage.DEFAULT).speaks(VoiceLanguage.DEFAULT))
    }

    @Test fun `counterpart swaps gender between the chinese pair`() {
        assertEquals("aishell3-f", TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-m")).id)
        assertEquals("aishell3-m", TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-f")).id)
    }

    @Test fun `every catalog voice speaks Chinese`() {
        TtsVoiceCatalog.ALL.forEach { v ->
            assertFalse("${v.id} is Russian-only", v.languages == setOf("ru"))
            assertTrue("${v.id} speaks Chinese", v.speaks(VoiceLanguage.ZH))
        }
    }

    @Test fun `voice languages are Chinese only`() {
        listOf("aishell3-m", "aishell3-f").forEach { id ->
            val v = TtsVoiceCatalog.byId(id)
            assertEquals(id, setOf("zh"), v.languages)
            assertTrue(v.speaks(VoiceLanguage.ZH))
            assertFalse(v.speaks(VoiceLanguage.EN))
        }
    }

    @Test fun `every language a voice claims matches the Chinese archive`() {
        for (voice in TtsVoiceCatalog.ALL) {
            for (code in voice.languages) {
                assertEquals("${voice.id}/$code", "zh", code)
            }
        }
    }

    @Test fun `chinese voices share the aishell3 archive and differ only by speaker`() {
        val female = TtsVoiceCatalog.byId("aishell3-f")
        val male = TtsVoiceCatalog.byId("aishell3-m")
        assertEquals(female.url, male.url)
        assertEquals(female.modelDirId, male.modelDirId)
        assertEquals("vits-icefall-zh-aishell3", female.modelDirId)
        assertNotEquals(female.speakerId, male.speakerId)
        // The corpus annotates gender per speaker: SSB0005 is female, SSB0375 male, and SSB0594, whose
        // sid 66 the upstream samples use, is female again. Measured pitch agrees (254 / 136 / 286 Hz).
        assertEquals(0, female.speakerId)
        assertEquals(40, male.speakerId)
        assertEquals(30, female.sizeMb)
        assertTrue(female.speaks(VoiceLanguage.ZH))
        assertFalse(female.speaks(VoiceLanguage.RU))
    }

    @Test fun `byGender filters by language while preserving catalog order`() {
        assertEquals(
            listOf("aishell3-m"),
            TtsVoiceCatalog.byGender(VoiceGender.MALE).map { it.id },
        )
        assertEquals(
            listOf("aishell3-f"),
            TtsVoiceCatalog.byGender(VoiceGender.FEMALE).map { it.id },
        )
        assertEquals(listOf("aishell3-m"), TtsVoiceCatalog.byGender(VoiceGender.MALE, VoiceLanguage.ZH).map { it.id })
        assertEquals(listOf("aishell3-f"), TtsVoiceCatalog.byGender(VoiceGender.FEMALE, VoiceLanguage.ZH).map { it.id })
        assertTrue(TtsVoiceCatalog.byGender(VoiceGender.MALE, VoiceLanguage.EN).isEmpty())
        assertTrue(TtsVoiceCatalog.byGender(VoiceGender.FEMALE, VoiceLanguage.EN).isEmpty())
        assertTrue(TtsVoiceCatalog.byGender(VoiceGender.MALE, VoiceLanguage.KK).isEmpty())
        assertTrue(TtsVoiceCatalog.byGender(VoiceGender.FEMALE, VoiceLanguage.UZ).isEmpty())
    }

    @Test fun `counterpart picks opposite-gender voice speaking the language or falls back when none speaks it`() {
        assertEquals("aishell3-f", TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-m"), VoiceLanguage.ZH).id)
        assertEquals("aishell3-m", TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-f"), VoiceLanguage.ZH).id)
        assertEquals(
            TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-m")),
            TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-m"), VoiceLanguage.KK),
        )
    }

    @Test fun `effective language and display name follow the chinese pack`() {
        val male = TtsVoiceCatalog.byId("aishell3-m")
        assertEquals(VoiceLanguage.ZH, male.effectiveLanguage(VoiceLanguage.ZH))
        assertEquals(VoiceLanguage.ZH, male.effectiveLanguage(VoiceLanguage.EN))
        assertEquals("简体中文", male.displayLanguages())
    }
}
