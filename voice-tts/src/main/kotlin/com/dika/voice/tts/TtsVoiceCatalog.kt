package com.dika.voice.tts

import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.VoiceGender

/** One downloadable offline TTS voice. [id] is the pref value + UI key.
 *  [modelDirId] is the on-disk dir under filesDir/tts/<modelDirId> and the
 *  archive filename -- several voices can share one [modelDirId] (a
 *  multispeaker archive), selected apart by [speakerId] at synthesis time.
 *  Every archive this build ships is a [TtsModelKind.VITS_LEXICON] model that phonemizes through
 *  its own lexicon.txt instead of espeak-ng-data, and needs number/date/phone rule FSTs to read
 *  digits out in words.
 *  [archiveRevision] goes up when [url] starts serving a different archive: an
 *  install holding an older revision fetches the new one (TtsModelManager.isOutdated).
 *  Voices sharing a [modelDirId] share one revision.
 *  Every voice of a multi-speaker archive is labeled by its speaker number, so [labelRes] is a
 *  template formatted with [speakerId] and the voice pages name a voice the same way the listening
 *  notes did. */
data class TtsVoice(
    val id: String,
    val labelRes: Int,
    val url: String,
    val gender: VoiceGender,
    val modelDirId: String,
    val speakerId: Int,
    val sizeMb: Int,
    val archiveRevision: Int = 1,
    val kind: TtsModelKind = TtsModelKind.VITS_LEXICON,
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

/** The offline TTS voices offered in Settings: the five numbered speakers of the Chinese AISHELL-3
 *  archive that survived a listening pass over all 174 of them. A fresh install gets [defaultFor];
 *  non-Chinese interface languages are served by the online voices
 *  (see [com.dika.voice.tts.online.OnlineVoiceCatalog]). */
object TtsVoiceCatalog {
    /** The voice a corrupted or retired pref value falls back to -- including the retired 小川/小艾 ids
     *  (aishell3-m, aishell3-f) that installs made before this pick still carry. This fork ships Chinese
     *  head units only, so a broken value returns to a Chinese voice: no pref value can reach a voice
     *  this build no longer offers. */
    const val DEFAULT_ID = "aishell3-1"

    /** The offline voice of a fresh install, whatever [language] it speaks: always 编号 1. A language
     *  with no local voice at all is served by the online voices
     *  (see [com.dika.voice.tts.online.OnlineVoiceCatalog]) rather than by a foreign offline one. */
    @Suppress("UnusedParameter") // part of the public catalog API; default is language-independent
    fun defaultFor(language: VoiceLanguage): TtsVoice = byId(DEFAULT_ID)

    /** 8 kHz multi-speaker Chinese VITS (174 speakers, 30 MB): the smallest offline Chinese voice
     *  that sherpa-onnx ships, and the only one fast enough for a DiLink 3/4 head unit
     *  (RTF 0.22 on two Cortex-A76 cores; Matcha-zh needs a second model and 130 MB). */
    private const val AISHELL3_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-icefall-zh-aishell3.tar.bz2"
    private const val AISHELL3_DIR = "vits-icefall-zh-aishell3"
    private const val AISHELL3_SIZE_MB = 30

    /** The five speakers kept out of the archive's 174, picked by ear over a render of every one of them
     *  with the settings-page phrase. The gender is that same render's measured fundamental (a cut at
     *  185 Hz, which splits 36 of the 174 as male and agrees with the corpus annotation on 172 of 174):
     *  258 Hz for sid 1, 267 for sid 6, 258 for sid 16, 148 for sid 32 and 136 for sid 69. Both genders
     *  stay represented on purpose -- [byGender] being empty for one of them is what hides the offline
     *  source from an assistant of that gender. */
    private val AISHELL3_KEEP = mapOf(
        1 to VoiceGender.FEMALE,
        6 to VoiceGender.FEMALE,
        16 to VoiceGender.FEMALE,
        32 to VoiceGender.MALE,
        69 to VoiceGender.MALE,
    )

    /** Piper zh_CN single-speaker VITS voices (22.05 kHz) from the same k2-fsa release. The int8
     *  archives are ~13 MB each and carry the same lexicon + rule-FST frontend as AISHELL-3, so
     *  they run through the existing [TtsModelKind.VITS_LEXICON] path unchanged. */
    private const val PIPER_XIAOYA_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-zh_CN-xiao_ya-medium-int8.tar.bz2"
    private const val PIPER_CHAOWEN_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-zh_CN-chaowen-medium-int8.tar.bz2"
    private const val PIPER_XIAOYA_DIR = "vits-piper-zh_CN-xiao_ya-medium-int8"
    private const val PIPER_CHAOWEN_DIR = "vits-piper-zh_CN-chaowen-medium-int8"
    private const val PIPER_SIZE_MB = 13

    private val PIPER_VOICES = listOf(
        TtsVoice(
            id = "piper-xiaoya",
            labelRes = R.string.settings_tts_voice_piper_xiaoya,
            url = PIPER_XIAOYA_URL,
            gender = VoiceGender.FEMALE,
            modelDirId = PIPER_XIAOYA_DIR,
            speakerId = 0,
            sizeMb = PIPER_SIZE_MB,
            languages = setOf("zh"),
        ),
        TtsVoice(
            id = "piper-chaowen",
            labelRes = R.string.settings_tts_voice_piper_chaowen,
            url = PIPER_CHAOWEN_URL,
            gender = VoiceGender.MALE,
            modelDirId = PIPER_CHAOWEN_DIR,
            speakerId = 0,
            sizeMb = PIPER_SIZE_MB,
            languages = setOf("zh"),
        ),
    )

    /** All five AISHELL-3 speakers share one 30 MB archive (only the sid differs, so [DEFAULT_ID]
     *  leads the list, which [counterpart] also reaches for when leaving a male voice); each Piper
     *  voice downloads its own single-speaker archive in parallel. */
    val ALL: List<TtsVoice> = AISHELL3_KEEP.map { (speakerId, gender) ->
        TtsVoice(
            id = "aishell3-$speakerId",
            labelRes = R.string.settings_tts_voice_numbered,
            url = AISHELL3_URL,
            gender = gender,
            modelDirId = AISHELL3_DIR,
            speakerId = speakerId,
            sizeMb = AISHELL3_SIZE_MB,
            languages = setOf("zh"),
        )
    } + PIPER_VOICES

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
