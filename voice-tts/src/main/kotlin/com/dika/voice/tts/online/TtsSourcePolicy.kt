package com.dika.voice.tts.online


import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.VoiceGender

/**
 * Resolves the runtime TTS source for [stored], [gender] and [language]: retires the removed
 * OpenRouter sources (Gemini, Seed) and any source that cannot speak [language] back to the
 * offline voices. Pure; never writes preferences.
 */
fun effectiveTtsSource(
    stored: String,
    gender: VoiceGender,
    language: VoiceLanguage,
): String = when {
    stored == OnlineVoiceCatalog.MINIMAX && OnlineVoiceCatalog.supports(stored, language) -> stored
    else -> TtsRouter.OFFLINE
}
