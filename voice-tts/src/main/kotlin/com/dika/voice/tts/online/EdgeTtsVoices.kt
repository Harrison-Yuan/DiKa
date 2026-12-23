package com.dika.voice.tts.online

import com.dika.voice.core.VoiceGender
import com.dika.voice.core.VoiceLanguage

/** Edge Read Aloud voice per assistant language and gender. A language is offered only when both
 *  genders have a neural voice, so switching the assistant gender never leaves a gap. */
object EdgeTtsVoices {

    private val FEMALE: Map<VoiceLanguage, String> = mapOf(
        VoiceLanguage.RU to "ru-RU-SvetlanaNeural",
        VoiceLanguage.EN to "en-US-AriaNeural",
        VoiceLanguage.ES to "es-ES-ElviraNeural",
        VoiceLanguage.ZH to "zh-CN-XiaoxiaoNeural",
        VoiceLanguage.PL to "pl-PL-ZofiaNeural",
        VoiceLanguage.RO to "ro-RO-AlinaNeural",
        VoiceLanguage.UK to "uk-UA-PolinaNeural",
        VoiceLanguage.KK to "kk-KZ-AigulNeural",
        VoiceLanguage.UZ to "uz-UZ-MadinaNeural",
        VoiceLanguage.AR to "ar-SA-ZariyahNeural",
        VoiceLanguage.DE to "de-DE-TanjaNeural",
        VoiceLanguage.TR to "tr-TR-EmelNeural",
    )

    private val MALE: Map<VoiceLanguage, String> = mapOf(
        VoiceLanguage.RU to "ru-RU-DmitryNeural",
        VoiceLanguage.EN to "en-US-GuyNeural",
        VoiceLanguage.ES to "es-ES-AlvaroNeural",
        VoiceLanguage.ZH to "zh-CN-YunxiNeural",
        VoiceLanguage.PL to "pl-PL-MarekNeural",
        VoiceLanguage.RO to "ro-RO-EmilNeural",
        VoiceLanguage.UK to "uk-UA-OstapNeural",
        VoiceLanguage.KK to "kk-KZ-DauletNeural",
        VoiceLanguage.UZ to "uz-UZ-SardorNeural",
        VoiceLanguage.AR to "ar-SA-HamedNeural",
        VoiceLanguage.DE to "de-DE-ChristophNeural",
        VoiceLanguage.TR to "tr-TR-AhmetNeural",
    )

    private val SUPPORTED: Set<VoiceLanguage> = FEMALE.keys intersect MALE.keys

    fun supports(language: VoiceLanguage): Boolean = language in SUPPORTED

    fun voiceFor(language: VoiceLanguage, gender: VoiceGender): String? {
        val map = if (gender == VoiceGender.MALE) MALE else FEMALE
        return map[language]
    }
}
