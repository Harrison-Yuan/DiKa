@file:Suppress("MatchingDeclarationName") // the LanguageNeed enum plus the top-level languageNeeds helper

package com.dika.app.ui.settings

import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.online.TtsRouter

/** What is still missing on disk or in settings for the selected assistant language to work. */
enum class LanguageNeed {
    RECOGNITION_MODEL,
    SPEECH_DETECTOR,
    LLM_KEY,
    VOICE,
}

/** Reports what needs to be downloaded or configured before [language] is ready to use. */
@Suppress("LongParameterList")
fun languageNeeds(
    language: VoiceLanguage,
    llmConfigured: Boolean,
    asrReady: Set<String>,
    vadReady: Boolean,
    ttsSource: String,
    ttsVoice: String,
    ttsReady: Set<String>,
): List<LanguageNeed> = buildList {
    val asrSpec = AsrModelSpec.runnableForLanguage(language) { it.id in asrReady }
    if (asrSpec.id !in asrReady) {
        add(LanguageNeed.RECOGNITION_MODEL)
    } else if (!vadReady) {
        // ASR model download bundles VAD, so ask for VAD alone only when no ASR model download is pending.
        add(LanguageNeed.SPEECH_DETECTOR)
    }
    // Languages without a built-in phrase table send every phrase to the agent, so they need an LLM key.
    if (!language.offline && !llmConfigured) {
        add(LanguageNeed.LLM_KEY)
    }
    if (ttsSource == TtsRouter.OFFLINE && TtsVoiceCatalog.ALL.any { it.speaks(language) }) {
        val voice = TtsVoiceCatalog.byId(ttsVoice)
        if (!voice.speaks(language) || voice.id !in ttsReady) {
            add(LanguageNeed.VOICE)
        }
    }
}
