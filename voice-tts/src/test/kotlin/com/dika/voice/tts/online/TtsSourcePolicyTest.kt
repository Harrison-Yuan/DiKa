package com.dika.voice.tts.online


import com.dika.voice.core.VoiceLanguage
import org.junit.Assert.assertEquals
import org.junit.Test
import com.dika.voice.core.VoiceGender

class TtsSourcePolicyTest {

    @Test
    fun `minimax stays minimax for every language`() {
        VoiceLanguage.entries.forEach { lang ->
            assertEquals(
                lang.name,
                OnlineVoiceCatalog.MINIMAX,
                effectiveTtsSource(OnlineVoiceCatalog.MINIMAX, VoiceGender.MALE, lang),
            )
            assertEquals(
                lang.name,
                OnlineVoiceCatalog.MINIMAX,
                effectiveTtsSource(OnlineVoiceCatalog.MINIMAX, VoiceGender.FEMALE, lang),
            )
        }
    }

    @Test
    fun `edge stays edge for every language`() {
        VoiceLanguage.entries.forEach { lang ->
            assertEquals(
                lang.name,
                OnlineVoiceCatalog.EDGE,
                effectiveTtsSource(OnlineVoiceCatalog.EDGE, VoiceGender.MALE, lang),
            )
            assertEquals(
                lang.name,
                OnlineVoiceCatalog.EDGE,
                effectiveTtsSource(OnlineVoiceCatalog.EDGE, VoiceGender.FEMALE, lang),
            )
        }
    }

    @Test
    fun `the system engine stays selected for every language`() {
        VoiceLanguage.entries.forEach { lang ->
            assertEquals(
                lang.name,
                OnlineVoiceCatalog.SYSTEM,
                effectiveTtsSource(OnlineVoiceCatalog.SYSTEM, VoiceGender.MALE, lang),
            )
            assertEquals(
                lang.name,
                OnlineVoiceCatalog.SYSTEM,
                effectiveTtsSource(OnlineVoiceCatalog.SYSTEM, VoiceGender.FEMALE, lang),
            )
        }
    }

    @Test
    fun `offline stays offline for every language`() {
        VoiceLanguage.entries.forEach { lang ->
            assertEquals(
                lang.name,
                TtsRouter.OFFLINE,
                effectiveTtsSource(TtsRouter.OFFLINE, VoiceGender.MALE, lang),
            )
        }
    }

    @Test
    fun `retired OpenRouter sources fall back to offline`() {
        VoiceLanguage.entries.forEach { lang ->
            assertEquals(
                lang.name,
                TtsRouter.OFFLINE,
                effectiveTtsSource("gemini", VoiceGender.MALE, lang),
            )
            assertEquals(
                lang.name,
                TtsRouter.OFFLINE,
                effectiveTtsSource("seed", VoiceGender.FEMALE, lang),
            )
        }
    }

    @Test
    fun `unknown stored source falls back to offline`() {
        assertEquals(TtsRouter.OFFLINE, effectiveTtsSource("openai", VoiceGender.MALE, VoiceLanguage.ZH))
        assertEquals(TtsRouter.OFFLINE, effectiveTtsSource("whatever", VoiceGender.FEMALE, VoiceLanguage.ZH))
    }
}
