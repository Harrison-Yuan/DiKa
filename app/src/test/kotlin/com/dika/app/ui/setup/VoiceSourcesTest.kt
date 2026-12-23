package com.dika.app.ui.setup


import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceSourcesTest {

    @Test
    fun `non-Chinese languages offer the online sources`() {
        val online = listOf(OnlineVoiceCatalog.MINIMAX, OnlineVoiceCatalog.EDGE, OnlineVoiceCatalog.SYSTEM)
        for (lang in listOf(VoiceLanguage.RU, VoiceLanguage.EN, VoiceLanguage.DE, VoiceLanguage.KK, VoiceLanguage.UZ)) {
            assertEquals(lang.name, online, ttsSourcesFor(lang))
        }
    }

    @Test
    fun `Chinese offers the offline voices beside all online sources`() {
        val expected = listOf(
            TtsRouter.OFFLINE,
            OnlineVoiceCatalog.MINIMAX,
            OnlineVoiceCatalog.EDGE,
            OnlineVoiceCatalog.SYSTEM,
        )
        assertEquals(expected, ttsSourcesFor(VoiceLanguage.ZH))
    }
}
