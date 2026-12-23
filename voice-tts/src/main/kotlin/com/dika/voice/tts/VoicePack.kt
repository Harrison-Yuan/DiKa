package com.dika.voice.tts

import com.dika.voice.core.VoiceGender
import com.dika.voice.core.VoiceLanguage

/**
 * 语音包契约：一个可选中离线音色 = 一份 pack 描述（解包后的 voice.json）+ 模型与前端文件。
 * 内置 AISHELL-3 编号与后续导入的外部语音包都只以这种形式存在；
 * 模型族之间的差异由 [TtsModelFamily] 描述，不写进本数据类。
 */
data class VoicePack(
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
    /** 显示名（voice.json 的 name）；为空时 UI 继续用 [labelRes] + [speakerId]。 */
    val displayName: String = "",
    /** 多说话人归档中的全部 speakerId；单说话人时即 [speakerId]。 */
    val speakerIds: List<Int> = listOf(speakerId),
    /** 前端文件布局覆盖项；null 字段回退到所属 [TtsModelFamily] 的默认文件名。 */
    val frontend: VoiceFrontend = VoiceFrontend(),
) {
    fun speaks(language: VoiceLanguage): Boolean = language.code in languages
}

/** 语音包的前端资源布局；null 表示沿用模型族默认值。 */
data class VoiceFrontend(
    val model: String? = null,
    val tokens: String? = null,
    val lexicon: String? = null,
    val dictDir: String? = null,
    val dataDir: String? = null,
    val fsts: List<String>? = null,
)

/** 兼容旧调用方的名字；M1 起统一指向 [VoicePack]。 */
typealias TtsVoice = VoicePack
