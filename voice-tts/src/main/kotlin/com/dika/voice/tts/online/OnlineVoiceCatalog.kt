package com.dika.voice.tts.online

import com.dika.voice.core.VoiceLanguage

/**
 * Catalog of online TTS sources offered in Settings. Gemini and Seed were served through
 * OpenRouter, which needs a VPN in China, so MiniMax (its own key, domestic API) is the only
 * online voice left.
 */
object OnlineVoiceCatalog {
    const val MINIMAX = "minimax"

    /** True when [source] is an online voice able to speak [language]. */
    fun supports(source: String, language: VoiceLanguage): Boolean =
        source == MINIMAX && language in MINIMAX_LANGUAGES

    /** Languages the MiniMax speech-2.8-turbo voices are offered for. */
    private val MINIMAX_LANGUAGES: Set<VoiceLanguage> = VoiceLanguage.entries.toSet()
}
