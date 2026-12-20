package com.dika.app.ui.setup


import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import org.junit.Assert.assertEquals
import org.junit.Test
import com.dika.voice.core.VoiceGender

class VoiceSourcesTest {

    @Test
    fun `RU offers offline gemini seed minimax in VoiceChooser tile order`() {
        val expected = listOf(
            TtsRouter.OFFLINE,
            OnlineVoiceCatalog.GEMINI,
            OnlineVoiceCatalog.SEED,
            "minimax",
        )
        assertEquals(expected, ttsSourcesFor(VoiceLanguage.RU, VoiceGender.MALE))
        assertEquals(expected, ttsSourcesFor(VoiceLanguage.RU, VoiceGender.FEMALE))
    }

    @Test
    fun `EN and DE omit minimax while KK and UZ offer only gemini`() {
        val offlineAndOnlineNoMinimax = listOf(
            TtsRouter.OFFLINE,
            OnlineVoiceCatalog.GEMINI,
            OnlineVoiceCatalog.SEED,
        )
        assertEquals(offlineAndOnlineNoMinimax, ttsSourcesFor(VoiceLanguage.EN, VoiceGender.MALE))
        assertEquals(offlineAndOnlineNoMinimax, ttsSourcesFor(VoiceLanguage.EN, VoiceGender.FEMALE))
        assertEquals(offlineAndOnlineNoMinimax, ttsSourcesFor(VoiceLanguage.DE, VoiceGender.MALE))
        assertEquals(offlineAndOnlineNoMinimax, ttsSourcesFor(VoiceLanguage.DE, VoiceGender.FEMALE))

        val geminiOnly = listOf(OnlineVoiceCatalog.GEMINI)
        assertEquals(geminiOnly, ttsSourcesFor(VoiceLanguage.KK, VoiceGender.MALE))
        assertEquals(geminiOnly, ttsSourcesFor(VoiceLanguage.KK, VoiceGender.FEMALE))
        assertEquals(geminiOnly, ttsSourcesFor(VoiceLanguage.UZ, VoiceGender.MALE))
        assertEquals(geminiOnly, ttsSourcesFor(VoiceLanguage.UZ, VoiceGender.FEMALE))
    }
}
