package com.dika.voice.tts

import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.VoiceGender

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

/**
 * 兼容旧调用方的静态门面：实际数据与选择语义都在 [VoiceRepository]（内置的 5 个 AISHELL-3
 * 编号已改为 [BuiltinVoicePacks] 的 pack 描述）。M2 接入本地导入包后，调用方逐步改为直接持有
 * 含导入包的 [VoiceRepository]。
 */
object TtsVoiceCatalog {
    /** 损坏或退役的 pref 值回落的音色。 */
    const val DEFAULT_ID = BuiltinVoicePacks.DEFAULT_ID

    val repository: VoiceRepository = VoiceRepository()

    val ALL: List<TtsVoice> get() = repository.all

    fun defaultFor(language: VoiceLanguage): TtsVoice = repository.defaultFor(language)

    fun byId(id: String): TtsVoice = repository.byId(id)

    fun byGender(gender: VoiceGender): List<TtsVoice> = repository.byGender(gender)

    fun byGender(gender: VoiceGender, language: VoiceLanguage): List<TtsVoice> =
        repository.byGender(gender, language)

    fun counterpart(voice: TtsVoice): TtsVoice = repository.counterpart(voice)

    fun counterpart(voice: TtsVoice, language: VoiceLanguage): TtsVoice =
        repository.counterpart(voice, language)
}
