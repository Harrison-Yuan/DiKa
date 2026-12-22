package com.dika.app.ui.settings

import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import org.junit.Assert.assertEquals
import org.junit.Test

class LanguageNeedsTest {

    private val sense = AsrModelSpec.SENSEVOICE_ZH.id
    private val small = AsrModelSpec.PARAFORMER_ZH_SMALL.id
    private val whisper = AsrModelSpec.WHISPER_MULTILINGUAL.id

    @Test
    fun `ZH accepts SenseVoice or Paraformer and checks VAD when the offline voice is ready`() {
        assertEquals(
            emptyList<LanguageNeed>(),
            languageNeeds(
                language = VoiceLanguage.ZH,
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
                asrReady = setOf(small),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )
        // Missing recognition model: only the model row, never a separate VAD row.
        assertEquals(
            listOf(LanguageNeed.RECOGNITION_MODEL),
            languageNeeds(
                language = VoiceLanguage.ZH,
                asrReady = emptySet(),
                vadReady = false,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )
        // Model ready but the shared VAD is not.
        assertEquals(
            listOf(LanguageNeed.SPEECH_DETECTOR),
            languageNeeds(
                language = VoiceLanguage.ZH,
                asrReady = setOf(small),
                vadReady = false,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )
    }

    @Test
    fun `EN uses the same bilingual archive as Chinese`() {
        // SenseVoice counts as ready for EN too: it is the upgrade archive of the same target.
        assertEquals(
            emptyList<LanguageNeed>(),
            languageNeeds(
                language = VoiceLanguage.EN,
                asrReady = setOf(sense),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )
        assertEquals(
            listOf(LanguageNeed.RECOGNITION_MODEL),
            languageNeeds(
                language = VoiceLanguage.EN,
                asrReady = emptySet(),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )
        assertEquals(
            emptyList<LanguageNeed>(),
            languageNeeds(
                language = VoiceLanguage.EN,
                asrReady = setOf(small),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = setOf("aishell3-m"),
            ),
        )
    }

    @Test
    fun `other languages require the multilingual Whisper archive`() {
        for (lang in listOf(VoiceLanguage.PL, VoiceLanguage.RO, VoiceLanguage.UK, VoiceLanguage.KK,
            VoiceLanguage.UZ, VoiceLanguage.AR, VoiceLanguage.DE, VoiceLanguage.TR, VoiceLanguage.RU, VoiceLanguage.ES)) {
            assertEquals(
                lang.name,
                listOf(LanguageNeed.RECOGNITION_MODEL),
                languageNeeds(
                    language = lang,
                    asrReady = setOf(sense, small),
                    vadReady = true,
                    ttsSource = TtsRouter.OFFLINE,
                    ttsVoice = "aishell3-m",
                    ttsReady = setOf("aishell3-m"),
                ),
            )
            assertEquals(
                lang.name,
                emptyList<LanguageNeed>(),
                languageNeeds(
                    language = lang,
                    asrReady = setOf(whisper),
                    vadReady = true,
                    ttsSource = TtsRouter.OFFLINE,
                    ttsVoice = "aishell3-m",
                    ttsReady = setOf("aishell3-m"),
                ),
            )
        }
    }

    @Test
    fun `offline voice missing or wrong language asks for a voice download`() {
        assertEquals(
            listOf(LanguageNeed.VOICE),
            languageNeeds(
                language = VoiceLanguage.ZH,
                asrReady = setOf(small),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            ),
        )
        // Non-Chinese languages have no offline voice at all, so no voice row is asked for.
        assertEquals(
            emptyList<LanguageNeed>(),
            languageNeeds(
                language = VoiceLanguage.DE,
                asrReady = setOf(whisper),
                vadReady = true,
                ttsSource = TtsRouter.OFFLINE,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            ),
        )
    }

    @Test
    fun `minimax source never asks for a voice download`() {
        assertEquals(
            emptyList<LanguageNeed>(),
            languageNeeds(
                language = VoiceLanguage.ZH,
                asrReady = setOf(small),
                vadReady = true,
                ttsSource = OnlineVoiceCatalog.MINIMAX,
                ttsVoice = "aishell3-m",
                ttsReady = emptySet(),
            ),
        )
    }
}
