package com.dika.voice.tts.online

import com.dika.voice.core.VoiceLanguage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineVoiceCatalogTest {

    @Test
    fun `MiniMax is the only online source and supports every language`() {
        VoiceLanguage.entries.forEach { language ->
            assertTrue(language.name, OnlineVoiceCatalog.supports(OnlineVoiceCatalog.MINIMAX, language))
        }
        assertFalse(OnlineVoiceCatalog.supports("gemini", VoiceLanguage.RU))
        assertFalse(OnlineVoiceCatalog.supports("seed", VoiceLanguage.RU))
        assertFalse(OnlineVoiceCatalog.supports("offline", VoiceLanguage.ZH))
    }
}
