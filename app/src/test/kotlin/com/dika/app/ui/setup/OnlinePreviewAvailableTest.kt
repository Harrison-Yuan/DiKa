package com.dika.app.ui.setup

import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.online.OnlineVoiceCatalog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlinePreviewAvailableTest {

    @Test
    fun `MiniMax preview requires MiniMax key for every language`() {
        for (lang in VoiceLanguage.entries) {
            assertFalse(
                lang.name,
                onlinePreviewAvailable(OnlineVoiceCatalog.MINIMAX, lang, minimaxKeySet = false),
            )
            assertTrue(
                lang.name,
                onlinePreviewAvailable(OnlineVoiceCatalog.MINIMAX, lang, minimaxKeySet = true),
            )
        }
    }

    @Test
    fun `Edge preview needs no key for every language`() {
        for (lang in VoiceLanguage.entries) {
            assertTrue(
                lang.name,
                onlinePreviewAvailable(OnlineVoiceCatalog.EDGE, lang, minimaxKeySet = false),
            )
        }
    }

    @Test
    fun `system engine preview needs no key for every language`() {
        for (lang in VoiceLanguage.entries) {
            assertTrue(
                lang.name,
                onlinePreviewAvailable(OnlineVoiceCatalog.SYSTEM, lang, minimaxKeySet = false),
            )
        }
    }

    @Test
    fun `retired and unknown sources never allow preview`() {
        for (source in listOf("", "unknown", "offline", "gemini", "seed")) {
            assertFalse(onlinePreviewAvailable(source, VoiceLanguage.RU, minimaxKeySet = true))
            assertFalse(onlinePreviewAvailable(source, VoiceLanguage.EN, minimaxKeySet = true))
        }
    }
}
