package com.dika.voice.tts.online

import com.dika.voice.core.VoiceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineVoiceCatalogTest {

    @Test
    fun `MiniMax and Edge support every language`() {
        VoiceLanguage.entries.forEach { language ->
            assertTrue(language.name, OnlineVoiceCatalog.supports(OnlineVoiceCatalog.MINIMAX, language))
            assertTrue(language.name, OnlineVoiceCatalog.supports(OnlineVoiceCatalog.EDGE, language))
        }
        assertFalse(OnlineVoiceCatalog.supports("gemini", VoiceLanguage.RU))
        assertFalse(OnlineVoiceCatalog.supports("seed", VoiceLanguage.RU))
        assertFalse(OnlineVoiceCatalog.supports("offline", VoiceLanguage.ZH))
    }

    @Test
    fun `both online sources are listed and only MiniMax needs a key`() {
        assertEquals(listOf(OnlineVoiceCatalog.MINIMAX, OnlineVoiceCatalog.EDGE), OnlineVoiceCatalog.ALL)
        assertTrue(OnlineVoiceCatalog.requiresKey(OnlineVoiceCatalog.MINIMAX))
        assertFalse(OnlineVoiceCatalog.requiresKey(OnlineVoiceCatalog.EDGE))
    }
}
