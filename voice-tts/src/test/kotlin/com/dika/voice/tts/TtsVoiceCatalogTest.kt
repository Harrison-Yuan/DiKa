package com.dika.voice.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // Five speakers out of the archive's 174 survived a listening pass. They are numbered by their sid,
    // which is how they were picked, and one 30 MB download serves all of them.
    @Test fun `catalog ships the five speakers that passed the listening pass`() {
        assertEquals(
            listOf("aishell3-1", "aishell3-6", "aishell3-16", "aishell3-32", "aishell3-69"),
            TtsVoiceCatalog.ALL.map { it.id },
        )
        assertEquals(listOf(1, 6, 16, 32, 69), TtsVoiceCatalog.ALL.map { it.speakerId })
        TtsVoiceCatalog.ALL.forEach { v ->
            assertEquals(v.id, "vits-icefall-zh-aishell3", v.modelDirId)
            assertEquals(v.id, 30, v.sizeMb)
            assertEquals(v.id, R.string.settings_tts_voice_numbered, v.labelRes)
            assertEquals(v.id, "aishell3-${v.speakerId}", v.id)
            assertEquals(v.id, TtsModelKind.VITS_LEXICON, v.kind)
        }
        assertEquals(
            "one download for the whole list", 1, TtsVoiceCatalog.ALL.map { it.modelDirId }.distinct().size,
        )
    }

    // A retired id belonged either to a foreign install (the removed mark/sofia voices) or to the
    // speaker pick this build replaced (aishell3-m, aishell3-f), so it lands back on 编号 1; an install
    // that never picked one gets the same Chinese default whatever its assistant language.
    @Test fun `retired ids and every language fall back to the chinese default`() {
        listOf(
            "mark", "sofia", "artem", "denis", "dmitri", "alena", "ruslan", "irina",
            "aishell3-m", "aishell3-f", "aishell3-0", "aishell3-40", "garbage",
        ).forEach { id ->
            assertEquals(id, "aishell3-1", TtsVoiceCatalog.byId(id).id)
        }
        assertEquals("aishell3-1", TtsVoiceCatalog.DEFAULT_ID)
        assertEquals(TtsVoiceCatalog.DEFAULT_ID, TtsModelManager.DEFAULT_VOICE_ID)
        VoiceLanguage.entries.forEach { lang ->
            assertEquals(lang.name, "aishell3-1", TtsVoiceCatalog.defaultFor(lang).id)
        }
        assertTrue(TtsVoiceCatalog.defaultFor(VoiceLanguage.DEFAULT).speaks(VoiceLanguage.DEFAULT))
    }

    @Test fun `counterpart swaps gender between speakers of the archive`() {
        assertEquals("aishell3-32", TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-1")).id)
        assertEquals("aishell3-1", TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-32")).id)
    }

    @Test fun `every catalog voice speaks Chinese`() {
        TtsVoiceCatalog.ALL.forEach { v ->
            assertFalse("${v.id} is Russian-only", v.languages == setOf("ru"))
            assertTrue("${v.id} speaks Chinese", v.speaks(VoiceLanguage.ZH))
        }
    }

    @Test fun `every language a voice claims matches the Chinese archive`() {
        for (voice in TtsVoiceCatalog.ALL) {
            assertEquals(voice.id, setOf("zh"), voice.languages)
            assertTrue(voice.speaks(VoiceLanguage.ZH))
            assertFalse(voice.speaks(VoiceLanguage.EN))
            for (code in voice.languages) {
                assertEquals("${voice.id}/$code", "zh", code)
            }
        }
    }

    // The gender of every kept speaker is the measured fundamental of the shipped phrase: 258 / 267 /
    // 258 Hz for sid 1, 6 and 16 against 148 and 136 Hz for sid 32 and 69. Neither list may be empty --
    // ttsSourcesFor() hides the offline source entirely for a gender with no voice.
    @Test fun `byGender splits the five speakers and every gender keeps one`() {
        assertEquals(
            listOf("aishell3-1", "aishell3-6", "aishell3-16"),
            TtsVoiceCatalog.byGender(VoiceGender.FEMALE).map { it.id },
        )
        assertEquals(
            listOf("aishell3-32", "aishell3-69"),
            TtsVoiceCatalog.byGender(VoiceGender.MALE).map { it.id },
        )
        assertEquals(
            TtsVoiceCatalog.byGender(VoiceGender.FEMALE).map { it.id },
            TtsVoiceCatalog.byGender(VoiceGender.FEMALE, VoiceLanguage.ZH).map { it.id },
        )
        assertEquals(
            TtsVoiceCatalog.byGender(VoiceGender.MALE).map { it.id },
            TtsVoiceCatalog.byGender(VoiceGender.MALE, VoiceLanguage.ZH).map { it.id },
        )
        VoiceLanguage.entries.filter { it != VoiceLanguage.ZH }.forEach { lang ->
            assertTrue(lang.name, TtsVoiceCatalog.byGender(VoiceGender.MALE, lang).isEmpty())
            assertTrue(lang.name, TtsVoiceCatalog.byGender(VoiceGender.FEMALE, lang).isEmpty())
        }
    }

    @Test fun `counterpart picks opposite-gender voice speaking the language or falls back when none speaks it`() {
        assertEquals("aishell3-32", TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-1"), VoiceLanguage.ZH).id)
        assertEquals("aishell3-1", TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-69"), VoiceLanguage.ZH).id)
        // No Chinese voice speaks Kazakh, so the language-aware swap degrades to the plain one.
        assertEquals(
            TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-1")),
            TtsVoiceCatalog.counterpart(TtsVoiceCatalog.byId("aishell3-1"), VoiceLanguage.KK),
        )
    }

    @Test fun `effective language and display name follow the chinese pack`() {
        val first = TtsVoiceCatalog.byId("aishell3-1")
        assertEquals(VoiceLanguage.ZH, first.effectiveLanguage(VoiceLanguage.ZH))
        assertEquals(VoiceLanguage.ZH, first.effectiveLanguage(VoiceLanguage.EN))
        assertEquals("简体中文", first.displayLanguages())
    }
}
