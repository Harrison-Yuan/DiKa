package com.dika.voice.tts

import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.VoiceGender

/** One downloadable offline TTS voice. [id] is the pref value + UI key.
 *  [modelDirId] is the on-disk dir under filesDir/tts/<modelDirId> and the
 *  archive filename -- several voices can share one [modelDirId] (a
 *  multispeaker archive), selected apart by [speakerId] at synthesis time.
 *  Every archive this build ships is a VITS model that phonemizes through its own lexicon.txt
 *  instead of espeak-ng-data (the Chinese AISHELL-3 model), and needs number/date/phone rule FSTs
 *  to read digits out in words.
 *  [archiveRevision] goes up when [url] starts serving a different archive: an
 *  install holding an older revision fetches the new one (TtsModelManager.isOutdated).
 *  Voices sharing a [modelDirId] share one revision. */
data class TtsVoice(
    val id: String,
    val labelRes: Int,
    val url: String,
    val gender: VoiceGender,
    val modelDirId: String,
    val speakerId: Int,
    val sizeMb: Int,
    val archiveRevision: Int = 1,
    val languages: Set<String> = setOf("zh"),
) {
    fun speaks(language: VoiceLanguage): Boolean = language.code in languages
}

/** Short label of the languages [voice] speaks, for the offline voice list (e.g. "简体中文",
 *  "Русский / English +7"). Kept here so every screen names a pack the same way. */
fun TtsVoice.displayLanguages(): String {
    val names = languages.mapNotNull { code -> VoiceLanguage.entries.firstOrNull { it.code == code }?.nativeName }
    return when {
        names.isEmpty() -> languages.joinToString(" / ")
        names.size <= 2 -> names.joinToString(" / ")
        else -> names.take(2).joinToString(" / ") + " +${names.size - 2}"
    }
}

/** The language a selected offline voice should synthesize in: the assistant language when the
 *  voice supports it, otherwise the voice's own first language. This lets a locally installed pack
 *  of another language be selected from the voice page without changing the assistant language. */
fun TtsVoice.effectiveLanguage(requested: VoiceLanguage): VoiceLanguage =
    if (speaks(requested)) {
        requested
    } else {
        VoiceLanguage.entries.firstOrNull { it.code in languages } ?: requested
    }

/** The offline TTS voices offered in Settings: 2 speakers (Xiaochuan, Xiaoai) of the Chinese
 *  AISHELL-3 archive. A fresh install gets [defaultFor]; non-Chinese interface languages are served
 *  by the online voices (see [com.dika.voice.tts.online.OnlineVoiceCatalog]). */
object TtsVoiceCatalog {
    /** The voice a corrupted or retired pref value falls back to. This fork ships Chinese head
     *  units only, and every retired id belonged to a foreign install, so a broken value returns to
     *  the Chinese male voice -- no pref value can reach a voice this build no longer offers. */
    const val DEFAULT_ID = "aishell3-m"

    /** The offline voice of a fresh install, whatever [language] it speaks: always the Chinese male
     *  speaker. A language with no local voice at all is served by the online voices
     *  (see [com.dika.voice.tts.online.OnlineVoiceCatalog]) rather than by a foreign offline one. */
    @Suppress("UnusedParameter") // part of the public catalog API; default is language-independent
    fun defaultFor(language: VoiceLanguage): TtsVoice = byId(DEFAULT_ID)

    /** 8 kHz multi-speaker Chinese VITS (174 speakers, 30 MB): the smallest offline Chinese voice
     *  that sherpa-onnx ships, and the only one fast enough for a DiLink 3/4 head unit
     *  (RTF 0.22 on two Cortex-A76 cores; Matcha-zh needs a second model and 130 MB). */
    private const val AISHELL3_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-icefall-zh-aishell3.tar.bz2"
    /** Speakers of the AISHELL-3 archive, of which 36 of the 174 trained ones are male. sherpa-onnx
     *  ships no sid -> gender table, but the corpus does: `spk-info.txt` of the AISHELL/AISHELL-3
     *  release annotates gender per SSB id and the model's own `speakers.txt` maps sid -> SSB, so no
     *  listening test is needed. sid 0 is SSB0005 (female), sid 40 is SSB0375 (male), and sid 66, whose
     *  voice the upstream samples use, is SSB0594 and therefore female as well. Synthesized pitch backs
     *  the table up on 172 of 174 ids (a pitch-only cut at 185 Hz): 254 Hz for sid 0, 286 Hz for sid 66
     *  and 136 Hz for sid 40, which is also the steadiest of the 36 male voices. */
    private const val AISHELL3_SPEAKER_FEMALE = 0
    private const val AISHELL3_SPEAKER_MALE = 40

    val ALL: List<TtsVoice> = listOf(
        // Both are speakers of one AISHELL-3 archive: the download lands in the same directory and
        // only the sid differs.
        TtsVoice(
            id = "aishell3-m", labelRes = R.string.settings_tts_voice_aishell3_m, url = AISHELL3_URL,
            gender = VoiceGender.MALE,
            modelDirId = "vits-icefall-zh-aishell3", speakerId = AISHELL3_SPEAKER_MALE, sizeMb = 30,
            languages = setOf("zh"),
        ),
        TtsVoice(
            id = "aishell3-f", labelRes = R.string.settings_tts_voice_aishell3_f, url = AISHELL3_URL,
            gender = VoiceGender.FEMALE,
            modelDirId = "vits-icefall-zh-aishell3", speakerId = AISHELL3_SPEAKER_FEMALE, sizeMb = 30,
            languages = setOf("zh"),
        ),
    )

    /** Unknown/corrupted pref value -- including any retired foreign id -- falls back to the
     *  default voice. This IS the prefs migration. */
    fun byId(id: String): TtsVoice =
        ALL.firstOrNull { it.id == id } ?: ALL.first { it.id == DEFAULT_ID }

    fun byGender(gender: VoiceGender): List<TtsVoice> = ALL.filter { it.gender == gender }

    fun byGender(gender: VoiceGender, language: VoiceLanguage): List<TtsVoice> =
        ALL.filter { it.gender == gender && it.speaks(language) }

    /** The other-gender speaker of the same archive; falls back to the first catalog voice of the
     *  other gender. */
    fun counterpart(voice: TtsVoice): TtsVoice =
        ALL.firstOrNull { it.modelDirId == voice.modelDirId && it.gender != voice.gender }
            ?: ALL.first { it.gender != voice.gender }

    /** Other-gender speaker of the same archive that speaks [language], else the first
     *  other-gender speaker that speaks [language], else the language-agnostic counterpart. */
    fun counterpart(voice: TtsVoice, language: VoiceLanguage): TtsVoice =
        ALL.firstOrNull { it.modelDirId == voice.modelDirId && it.gender != voice.gender && it.speaks(language) }
            ?: ALL.firstOrNull { it.gender != voice.gender && it.speaks(language) }
            ?: counterpart(voice)
}
