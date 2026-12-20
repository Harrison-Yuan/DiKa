package com.dika.app.ui.settings

import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageNeedsTest {

    private val sense = AsrModelSpec.SENSEVOICE_ZH.id
    private val small = AsrModelSpec.PARAFORMER_ZH_SMALL.id

    @Suppress("LongMethod") // one table of ready-state combinations for Chinese
    @Test
    fun `ZH accepts SenseVoice or Paraformer and checks VAD when the offline voice is ready`() {
        assertEquals(
            emptyList<LanguageNeed>(),
            languageNeeds(
                language = VoiceLanguage.ZH,
                openRouterKeySet = false,
                asrReady = setOf(sense),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )

        assertEquals(
            emptyList<LanguageNeed>(),
            languageNeeds(
                language = VoiceLanguage.ZH,
                openRouterKeySet = false,
                asrReady = setOf(small),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )

        assertEquals(
            listOf(LanguageNeed.RECOGNITION_MODEL),
            languageNeeds(
                language = VoiceLanguage.ZH,
                openRouterKeySet = false,
                asrReady = emptySet(),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )

        assertEquals(
            listOf(LanguageNeed.SPEECH_DETECTOR),
            languageNeeds(
                language = VoiceLanguage.ZH,
                openRouterKeySet = false,
                asrReady = setOf(small),
                vadReady = false,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )

        assertEquals(
            listOf(LanguageNeed.SPEECH_DETECTOR),
            languageNeeds(
                language = VoiceLanguage.ZH,
                openRouterKeySet = false,
                asrReady = setOf(sense),
                vadReady = false,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )
    }

    @Test
    fun `EN has no offline voice so an offline source never asks for a local pack`() {
        assertEquals(
            listOf(LanguageNeed.RECOGNITION_MODEL),
            languageNeeds(
                language = VoiceLanguage.EN,
                openRouterKeySet = false,
                asrReady = emptySet(),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            ),
        )

        assertEquals(
            emptyList<LanguageNeed>(),
            languageNeeds(
                language = VoiceLanguage.EN,
                openRouterKeySet = false,
                asrReady = setOf(small),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )
    }

    @Test
    fun `DE requires VAD and OpenRouter key when missing and never requires RECOGNITION_MODEL`() {
        assertEquals(
            emptyList<LanguageNeed>(),
            languageNeeds(
                language = VoiceLanguage.DE,
                openRouterKeySet = true,
                asrReady = emptySet(),
                vadReady = true,
                ttsSource = OnlineVoiceCatalog.GEMINI,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            ),
        )

        assertEquals(
            listOf(LanguageNeed.SPEECH_DETECTOR, LanguageNeed.OPENROUTER_KEY),
            languageNeeds(
                language = VoiceLanguage.DE,
                openRouterKeySet = false,
                asrReady = emptySet(),
                vadReady = false,
                ttsSource = OnlineVoiceCatalog.GEMINI,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            ),
        )

        assertEquals(
            listOf(LanguageNeed.SPEECH_DETECTOR, LanguageNeed.OPENROUTER_KEY),
            languageNeeds(
                language = VoiceLanguage.DE,
                openRouterKeySet = false,
                // Even a ready Chinese model does not stand in for German: there is no local
                // recognition archive for it in this build.
                asrReady = setOf(small, sense),
                vadReady = false,
                ttsSource = OnlineVoiceCatalog.GEMINI,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            ),
        )
    }

    @Test
    fun `KK with offline source and missing key never lists VOICE for non-Kazakh offline voice`() {
        assertEquals(
            listOf(LanguageNeed.OPENROUTER_KEY),
            languageNeeds(
                language = VoiceLanguage.KK,
                openRouterKeySet = false,
                asrReady = emptySet(),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            ),
        )

        assertEquals(
            listOf(LanguageNeed.SPEECH_DETECTOR, LanguageNeed.OPENROUTER_KEY),
            languageNeeds(
                language = VoiceLanguage.KK,
                openRouterKeySet = false,
                asrReady = emptySet(),
                vadReady = false,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            ),
        )
    }

    @Test
    fun `gemini and seed ttsSources never yield VOICE`() {
        val sources = listOf(OnlineVoiceCatalog.GEMINI, OnlineVoiceCatalog.SEED)
        for (source in sources) {
            assertEquals(
                emptyList<LanguageNeed>(),
                languageNeeds(
                    language = VoiceLanguage.RU,
                    openRouterKeySet = true,
                    asrReady = setOf(small),
                    vadReady = true,
                    ttsSource = source,
                    ttsVoice = "aishell3-m",
                    ttsReady = emptySet(),
                ),
            )
            assertEquals(
                emptyList<LanguageNeed>(),
                languageNeeds(
                    language = VoiceLanguage.EN,
                    openRouterKeySet = true,
                    asrReady = setOf(small),
                    vadReady = true,
                    ttsSource = source,
                    ttsVoice = "aishell3-m",
                    ttsReady = emptySet(),
                ),
            )
            assertEquals(
                emptyList<LanguageNeed>(),
                languageNeeds(
                    language = VoiceLanguage.DE,
                    openRouterKeySet = true,
                    asrReady = emptySet(),
                    vadReady = true,
                    ttsSource = source,
                    ttsVoice = "aishell3-m",
                    ttsReady = emptySet(),
                ),
            )
        }
    }

    @Test
    fun `cloud languages require the OpenRouter key once without duplicating it`() {
        for (source in listOf(OnlineVoiceCatalog.GEMINI, OnlineVoiceCatalog.SEED)) {
            val ruNeeds = languageNeeds(
                language = VoiceLanguage.RU,
                openRouterKeySet = false,
                asrReady = setOf(small),
                vadReady = true,
                ttsSource = source,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            )
            assertTrue("expected OPENROUTER_KEY for RU with $source, got $ruNeeds", LanguageNeed.OPENROUTER_KEY in ruNeeds)

            val plNeeds = languageNeeds(
                language = VoiceLanguage.PL,
                openRouterKeySet = false,
                asrReady = emptySet(),
                vadReady = true,
                ttsSource = source,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            )
            assertEquals(1, plNeeds.count { it == LanguageNeed.OPENROUTER_KEY })
        }
    }

    @Test
    fun `offline source with a voiced language requires VOICE only while the selected voice is not ready`() {
        val missing = languageNeeds(
            language = VoiceLanguage.ZH,
            openRouterKeySet = false,
            asrReady = setOf(small),
            vadReady = true,
            ttsSource = TtsRouter.OFFLINE,
            ttsVoice = "aishell3-m",
            ttsReady = emptySet(),
        )
        assertTrue("expected VOICE for an unready Chinese voice, got $missing", LanguageNeed.VOICE in missing)

        val unknownLanguage = languageNeeds(
            language = VoiceLanguage.EN,
            openRouterKeySet = false,
            asrReady = setOf(small),
            vadReady = true,
            ttsSource = TtsRouter.OFFLINE,
            ttsVoice = "aishell3-m",
            ttsReady = setOf("aishell3-m"),
        )
        assertTrue("expected no VOICE for EN without an offline voice, got $unknownLanguage", LanguageNeed.VOICE !in unknownLanguage)
    }
}
