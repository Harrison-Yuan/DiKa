package com.dika.voice.tts.online


import com.dika.voice.core.VoiceLanguage
import org.junit.Assert.assertEquals
import org.junit.Test
import com.dika.voice.core.VoiceGender

class TtsSourcePolicyTest {

    @Test
    fun `seed falls back to gemini when no seed voice of that gender speaks the language`() {
        assertEquals(OnlineVoiceCatalog.GEMINI, effectiveTtsSource(OnlineVoiceCatalog.SEED, VoiceGender.MALE, VoiceLanguage.KK))
        assertEquals(OnlineVoiceCatalog.GEMINI, effectiveTtsSource(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE, VoiceLanguage.UZ))
        assertEquals(OnlineVoiceCatalog.SEED, effectiveTtsSource(OnlineVoiceCatalog.SEED, VoiceGender.MALE, VoiceLanguage.RU))
        assertEquals(OnlineVoiceCatalog.SEED, effectiveTtsSource(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE, VoiceLanguage.DE))
        assertEquals(OnlineVoiceCatalog.SEED, effectiveTtsSource(OnlineVoiceCatalog.SEED, VoiceGender.MALE, VoiceLanguage.EN))
    }

    @Test
    fun `minimax falls back to gemini for non-Russian languages and stays minimax for Russian`() {
        assertEquals(OnlineVoiceCatalog.GEMINI, effectiveTtsSource("minimax", VoiceGender.MALE, VoiceLanguage.EN))
        assertEquals(OnlineVoiceCatalog.GEMINI, effectiveTtsSource("minimax", VoiceGender.FEMALE, VoiceLanguage.EN))
        assertEquals("minimax", effectiveTtsSource("minimax", VoiceGender.MALE, VoiceLanguage.RU))
        assertEquals("minimax", effectiveTtsSource("minimax", VoiceGender.FEMALE, VoiceLanguage.RU))
    }

    @Test
    fun `offline stays offline only for languages an offline voice speaks`() {
        // The catalog ships the Chinese AISHELL-3 pair only, so every other language goes online.
        assertEquals(TtsRouter.OFFLINE, effectiveTtsSource(TtsRouter.OFFLINE, VoiceGender.MALE, VoiceLanguage.ZH))
        assertEquals(TtsRouter.OFFLINE, effectiveTtsSource(TtsRouter.OFFLINE, VoiceGender.FEMALE, VoiceLanguage.ZH))
        VoiceLanguage.entries.filter { it != VoiceLanguage.ZH }.forEach { lang ->
            assertEquals(
                lang.name,
                OnlineVoiceCatalog.GEMINI,
                effectiveTtsSource(TtsRouter.OFFLINE, VoiceGender.MALE, lang),
            )
            assertEquals(
                lang.name,
                OnlineVoiceCatalog.GEMINI,
                effectiveTtsSource(TtsRouter.OFFLINE, VoiceGender.FEMALE, lang),
            )
        }
    }

    @Test
    fun `gemini stays gemini for every language`() {
        VoiceLanguage.entries.forEach { lang ->
            assertEquals(
                OnlineVoiceCatalog.GEMINI,
                effectiveTtsSource(OnlineVoiceCatalog.GEMINI, VoiceGender.MALE, lang),
            )
            assertEquals(
                OnlineVoiceCatalog.GEMINI,
                effectiveTtsSource(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE, lang),
            )
        }
    }
}
