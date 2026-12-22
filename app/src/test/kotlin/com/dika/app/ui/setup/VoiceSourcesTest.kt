package com.dika.app.ui.setup


import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import org.junit.Assert.assertEquals
import org.junit.Test
import com.dika.voice.core.VoiceGender

class VoiceSourcesTest {

    @Test
    fun `non-Chinese languages offer only the MiniMax online source`() {
        val minimaxOnly = listOf(OnlineVoiceCatalog.MINIMAX)
        for (lang in listOf(VoiceLanguage.RU, VoiceLanguage.EN, VoiceLanguage.DE, VoiceLanguage.KK, VoiceLanguage.UZ)) {
            assertEquals(lang.name, minimaxOnly, ttsSourcesFor(lang, VoiceGender.MALE))
            assertEquals(lang.name, minimaxOnly, ttsSourcesFor(lang, VoiceGender.FEMALE))
        }
    }

    @Test
    fun `Chinese offers the offline AISHELL3 voices beside MiniMax`() {
        val expected = listOf(TtsRouter.OFFLINE, OnlineVoiceCatalog.MINIMAX)
        assertEquals(expected, ttsSourcesFor(VoiceLanguage.ZH, VoiceGender.MALE))
        assertEquals(expected, ttsSourcesFor(VoiceLanguage.ZH, VoiceGender.FEMALE))
    }
}
