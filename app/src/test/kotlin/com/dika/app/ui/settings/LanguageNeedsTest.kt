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

    @Suppress("LongParameterList")
    private fun needs(
        language: VoiceLanguage,
        asrReady: Set<String>,
        vadReady: Boolean = true,
        llmConfigured: Boolean = true,
        ttsSource: String = TtsRouter.OFFLINE,
        ttsVoice: String = "aishell3-32",
        ttsReady: Set<String> = setOf("aishell3-32"),
    ): List<LanguageNeed> = languageNeeds(
        language = language,
        llmConfigured = llmConfigured,
        asrReady = asrReady,
        vadReady = vadReady,
        ttsSource = ttsSource,
        ttsVoice = ttsVoice,
        ttsReady = ttsReady,
    )

    @Test
    fun `ZH accepts SenseVoice or Paraformer and checks VAD when the offline voice is ready`() {
        assertEquals(emptyList<LanguageNeed>(), needs(VoiceLanguage.ZH, setOf(sense)))
        assertEquals(emptyList<LanguageNeed>(), needs(VoiceLanguage.ZH, setOf(small)))
        // Missing recognition model: only the model row, never a separate VAD row.
        assertEquals(
            listOf(LanguageNeed.RECOGNITION_MODEL),
            needs(VoiceLanguage.ZH, emptySet(), vadReady = false),
        )
        // Model ready but the shared VAD is not.
        assertEquals(
            listOf(LanguageNeed.SPEECH_DETECTOR),
            needs(VoiceLanguage.ZH, setOf(small), vadReady = false),
        )
    }

    @Test
    fun `EN uses the same bilingual archive as Chinese`() {
        // SenseVoice counts as ready for EN too: it is the upgrade archive of the same target.
        assertEquals(emptyList<LanguageNeed>(), needs(VoiceLanguage.EN, setOf(sense)))
        assertEquals(
            listOf(LanguageNeed.RECOGNITION_MODEL),
            needs(VoiceLanguage.EN, emptySet()),
        )
        assertEquals(emptyList<LanguageNeed>(), needs(VoiceLanguage.EN, setOf(small)))
    }

    @Test
    fun `other languages use the same bilingual archive`() {
        val all = listOf(VoiceLanguage.PL, VoiceLanguage.RO, VoiceLanguage.UK, VoiceLanguage.KK,
            VoiceLanguage.UZ, VoiceLanguage.AR, VoiceLanguage.DE, VoiceLanguage.TR, VoiceLanguage.RU, VoiceLanguage.ES)
        for (lang in all) {
            assertEquals(
                lang.name,
                emptyList<LanguageNeed>(),
                needs(lang, setOf(sense)),
            )
            assertEquals(
                lang.name,
                emptyList<LanguageNeed>(),
                needs(lang, setOf(small)),
            )
            assertEquals(
                lang.name,
                listOf(LanguageNeed.RECOGNITION_MODEL),
                needs(lang, emptySet()),
            )
        }
    }

    @Test
    fun `languages without a phrase table ask for an LLM key only when no connection is set`() {
        val agentOnly = listOf(VoiceLanguage.PL, VoiceLanguage.RO, VoiceLanguage.UK, VoiceLanguage.KK,
            VoiceLanguage.UZ, VoiceLanguage.AR, VoiceLanguage.DE, VoiceLanguage.TR)
        for (lang in agentOnly) {
            assertEquals(
                lang.name,
                listOf(LanguageNeed.LLM_KEY),
                needs(lang, setOf(small), llmConfigured = false),
            )
            assertEquals(
                lang.name,
                listOf(LanguageNeed.RECOGNITION_MODEL, LanguageNeed.LLM_KEY),
                needs(lang, emptySet(), llmConfigured = false),
            )
        }
        // RU and ES have offline phrase tables, so they work without a key.
        for (lang in listOf(VoiceLanguage.RU, VoiceLanguage.ES)) {
            assertEquals(lang.name, emptyList<LanguageNeed>(), needs(lang, setOf(small), llmConfigured = false))
        }
    }

    @Test
    fun `offline voice missing or wrong language asks for a voice download`() {
        assertEquals(
            listOf(LanguageNeed.VOICE),
            needs(VoiceLanguage.ZH, setOf(small), ttsReady = emptySet()),
        )
        // Non-Chinese languages have no offline voice at all, so no voice row is asked for.
        assertEquals(
            emptyList<LanguageNeed>(),
            needs(VoiceLanguage.DE, setOf(small), ttsReady = emptySet()),
        )
    }

    // 离线音色是 TtsRouter 断网/超时时唯一的回落，所以选在线源也仍然提醒下载它；一旦盘上有音色就不再提醒。
    // 没有任何离线音色的语言（德语）无论选哪个源都不该出现语音行。
    @Test
    fun `an online source asks for the offline pack as its no-network fallback`() {
        for (source in listOf(OnlineVoiceCatalog.MINIMAX, OnlineVoiceCatalog.EDGE, OnlineVoiceCatalog.SYSTEM)) {
            assertEquals(
                source,
                listOf(LanguageNeed.VOICE),
                needs(VoiceLanguage.ZH, setOf(small), ttsSource = source, ttsReady = emptySet()),
            )
            assertEquals(
                source,
                emptyList<LanguageNeed>(),
                needs(VoiceLanguage.ZH, setOf(small), ttsSource = source, ttsReady = setOf("aishell3-1")),
            )
            assertEquals(
                source,
                emptyList<LanguageNeed>(),
                needs(VoiceLanguage.DE, setOf(small), ttsSource = source, ttsReady = emptySet()),
            )
        }
    }
}
