package com.dika.app.voice

import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.VoiceGender
import com.dika.voice.agent.AgentPersona

/** Phrases to precache for online TTS: persona pools for Russian, or this language's outcomes. */
fun VoiceLanguage.outcomePhrases(persona: AgentPersona, gender: VoiceGender = VoiceGender.MALE): List<String> =
    if (this == VoiceLanguage.RU) persona.phrases(gender) else listOf(done, failed, notUnderstood)
