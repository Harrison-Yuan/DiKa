package com.dika.voice.tts

import com.dika.voice.core.VoiceGender
import com.dika.voice.core.VoiceLanguage

/**
 * 运行时语音库：离线语音的唯一事实来源。
 *
 * M1 只合并内置包；M2 起把 filesDir/tts/packs 下的本地导入包按同一 [VoicePack] 协议并入
 * [all]。枚举、按语言/性别过滤、选中语音恢复与旧 id 迁移、同归档对立性别等语义都收敛在这里，
 * UI 与引擎不再各自读静态目录。
 */
class VoiceRepository(
    private val builtin: List<VoicePack> = BuiltinVoicePacks.ALL,
    private val imported: List<VoicePack> = emptyList(),
) {
    val all: List<VoicePack> = builtin + imported

    /**
     * 未知/损坏/已退役的 id（包括早期 install 的 aishell3-m/aishell3-f 等）统一回落到默认音色；
     * 这既是查询也是 pref 迁移。
     */
    fun byId(id: String): VoicePack {
        val match = all.firstOrNull { it.id == id }
        if (match != null) return match
        return all.firstOrNull { it.id == DEFAULT_ID } ?: all.first()
    }

    @Suppress("UnusedParameter") // 与旧目录 API 对齐；默认音色与语言无关
    fun defaultFor(language: VoiceLanguage): VoicePack = byId(DEFAULT_ID)

    fun byGender(gender: VoiceGender): List<VoicePack> = all.filter { it.gender == gender }

    fun byGender(gender: VoiceGender, language: VoiceLanguage): List<VoicePack> =
        all.filter { it.gender == gender && it.speaks(language) }

    /** 同一归档里另一性别的说话人；没有则回落到任意另一性别音色。 */
    fun counterpart(voice: VoicePack): VoicePack =
        all.firstOrNull { it.modelDirId == voice.modelDirId && it.gender != voice.gender }
            ?: all.firstOrNull { it.gender != voice.gender }
            ?: voice

    /** 同一归档里讲 [language] 的另一性别说话人，其次任意讲该语言的另一性别音色，最后退回 [counterpart]。 */
    fun counterpart(voice: VoicePack, language: VoiceLanguage): VoicePack =
        all.firstOrNull { it.modelDirId == voice.modelDirId && it.gender != voice.gender && it.speaks(language) }
            ?: all.firstOrNull { it.gender != voice.gender && it.speaks(language) }
            ?: counterpart(voice)

    /** 共享同一模型目录的全部音色（一次下载/删除覆盖整组）。 */
    fun archiveSiblings(voice: VoicePack): List<VoicePack> =
        all.filter { it.modelDirId == voice.modelDirId }

    companion object {
        const val DEFAULT_ID = BuiltinVoicePacks.DEFAULT_ID
    }
}
