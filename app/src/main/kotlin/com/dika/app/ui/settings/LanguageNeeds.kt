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
    // 这门语言有离线音色可用时，才谈得上「语音包缺失」。
    val offlineSpeakers = TtsVoiceCatalog.ALL.filter { it.speaks(language) }
    if (offlineSpeakers.isNotEmpty()) {
        val need = if (ttsSource == TtsRouter.OFFLINE) {
            // 离线音色在说话：选中的那个必须能讲这门语言，而且真的在盘上。
            val voice = TtsVoiceCatalog.byId(ttsVoice)
            !voice.speaks(language) || voice.id !in ttsReady
        } else {
            // 在线音色在说话：盘上一个离线音色都没有，断网/超时就没有任何东西可回落，
            // 回复只剩字幕。所以即便默认源是 Edge，这里仍然提醒下载那 30 MB 兜底。
            offlineSpeakers.none { it.id in ttsReady }
        }
        if (need) {
            add(LanguageNeed.VOICE)
        }
    }
}
