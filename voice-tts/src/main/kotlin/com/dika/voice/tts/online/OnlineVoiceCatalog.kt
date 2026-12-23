package com.dika.voice.tts.online

import com.dika.voice.core.VoiceLanguage

/**
 * Catalog of online TTS sources offered in Settings. Gemini and Seed were served through
 * OpenRouter, which needs a VPN in China, so MiniMax (its own key, domestic API), Microsoft Edge
 * (keyless Read Aloud) and the head unit's own TTS engine (keyless, offline) are the voices.
 */
object OnlineVoiceCatalog {
    const val MINIMAX = "minimax"
    const val EDGE = "edge"
    const val SYSTEM = "system"

    /** Every online source, in the order the voice picker lists them. */
    val ALL: List<String> = listOf(MINIMAX, EDGE, SYSTEM)

    /** True when [source] is an online voice able to speak [language]. SYSTEM is listed for every
     *  language and the engine's own answer (configured()) decides at synthesis time. */
    fun supports(source: String, language: VoiceLanguage): Boolean = when (source) {
        MINIMAX -> language in MINIMAX_LANGUAGES
        EDGE -> EdgeTtsVoices.supports(language)
        SYSTEM -> true
        else -> false
    }

    /** True when selecting [source] requires a stored API key. */
    fun requiresKey(source: String): Boolean = source == MINIMAX

    /** Languages the MiniMax speech-2.8-turbo voices are offered for. */
    private val MINIMAX_LANGUAGES: Set<VoiceLanguage> = VoiceLanguage.entries.toSet()
}
