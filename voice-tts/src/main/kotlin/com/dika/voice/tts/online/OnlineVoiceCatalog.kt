package com.dika.voice.tts.online

import com.dika.voice.core.VoiceLanguage

/**
 * Catalog of online TTS sources offered in Settings. Gemini and Seed were served through
 * OpenRouter, which needs a VPN in China, so MiniMax (its own key, domestic API) and Microsoft
 * Edge (keyless Read Aloud) are the online voices.
 */
object OnlineVoiceCatalog {
    const val MINIMAX = "minimax"
    const val EDGE = "edge"

    /** Every online source, in the order the voice picker lists them. */
    val ALL: List<String> = listOf(MINIMAX, EDGE)

    /** True when [source] is an online voice able to speak [language]. */
    fun supports(source: String, language: VoiceLanguage): Boolean = when (source) {
        MINIMAX -> language in MINIMAX_LANGUAGES
        EDGE -> EdgeTtsVoices.supports(language)
        else -> false
    }

    /** True when selecting [source] requires a stored API key. */
    fun requiresKey(source: String): Boolean = source == MINIMAX

    /** Languages the MiniMax speech-2.8-turbo voices are offered for. */
    private val MINIMAX_LANGUAGES: Set<VoiceLanguage> = VoiceLanguage.entries.toSet()
}
