package com.dika.app.ui.setup


import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import org.junit.Assert.assertEquals
import org.junit.Test
import com.dika.voice.core.VoiceGender

class VoiceSourcesTest {

    @Test
    fun `non-Chinese RU EN DE offer the online sources without an offline voice`() {
        assertEquals(
            listOf(OnlineVoiceCatalog.GEMINI, OnlineVoiceCatalog.SEED, "minimax"),
            ttsSourcesFor(VoiceLanguage.RU, VoiceGender.MALE),
        )
        assertEquals(
            listOf(OnlineVoiceCatalog.GEMINI, OnlineVoiceCatalog.SEED, "minimax"),
            ttsSourcesFor(VoiceLanguage.RU, VoiceGender.FEMALE),
        )
        val onlineNoMinimax = listOf(OnlineVoiceCatalog.GEMINI, OnlineVoiceCatalog.SEED)
        assertEquals(onlineNoMinimax, ttsSourcesFor(VoiceLanguage.EN, VoiceGender.MALE))
        assertEquals(onlineNoMinimax, ttsSourcesFor(VoiceLanguage.EN, VoiceGender.FEMALE))
        assertEquals(onlineNoMinimax, ttsSourcesFor(VoiceLanguage.DE, VoiceGender.MALE))
        assertEquals(onlineNoMinimax, ttsSourcesFor(VoiceLanguage.DE, VoiceGender.FEMALE))
    }

    @Test
    fun `Chinese offers the offline AISHELL3 voices beside the online sources`() {
        val expected = listOf(
            TtsRouter.OFFLINE,
            OnlineVoiceCatalog.GEMINI,
            OnlineVoiceCatalog.SEED,
        )
        assertEquals(expected, ttsSourcesFor(VoiceLanguage.ZH, VoiceGender.MALE))
        assertEquals(expected, ttsSourcesFor(VoiceLanguage.ZH, VoiceGender.FEMALE))
    }

    @Test
    fun `KK and UZ offer only gemini`() {
        val geminiOnly = listOf(OnlineVoiceCatalog.GEMINI)
        assertEquals(geminiOnly, ttsSourcesFor(VoiceLanguage.KK, VoiceGender.MALE))
        assertEquals(geminiOnly, ttsSourcesFor(VoiceLanguage.KK, VoiceGender.FEMALE))
        assertEquals(geminiOnly, ttsSourcesFor(VoiceLanguage.UZ, VoiceGender.MALE))
        assertEquals(geminiOnly, ttsSourcesFor(VoiceLanguage.UZ, VoiceGender.FEMALE))
    }
}
