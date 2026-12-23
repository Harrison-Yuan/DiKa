package com.dika.voice.tts

import com.dika.voice.core.VoiceGender

/**
 * 内置语音包的 pack 描述，与外部导入的 voice.json 使用同一套 [VoicePack] 协议。
 *
 * 五个 AISHELL-3 编号来自同一个 174 说话人归档的试听筛选结果（保留 1/6/16/32/69）：
 * 下载落在同一个目录、只有 speakerId 不同，所以提供五个音色仍然只需要一次 30 MB 下载。
 */
object BuiltinVoicePacks {
    /** 损坏或已退役的 pref 值回落到这个音色（见 [VoiceRepository.byId]）。 */
    const val DEFAULT_ID = "aishell3-1"

    /** 8 kHz 多说话人中文 VITS（174 speakers, 30 MB）：sherpa-onnx 最小的离线中文音色，
     *  也是唯一能在 DiLink 3/4 车机上跑得动的（双 Cortex-A76 上 RTF 0.22）。 */
    private const val AISHELL3_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-icefall-zh-aishell3.tar.bz2"
    private const val AISHELL3_DIR = "vits-icefall-zh-aishell3"
    private const val AISHELL3_SIZE_MB = 30

    /** 按试听保留的说话人及其实测基频（185 Hz 为分界：男声 148/136 Hz，女声 258/267/258 Hz）。 */
    private val AISHELL3_KEEP = linkedMapOf(
        1 to VoiceGender.FEMALE,
        6 to VoiceGender.FEMALE,
        16 to VoiceGender.FEMALE,
        32 to VoiceGender.MALE,
        69 to VoiceGender.MALE,
    )

    val ALL: List<VoicePack> = AISHELL3_KEEP.map { (speakerId, gender) ->
        VoicePack(
            id = "aishell3-$speakerId",
            labelRes = R.string.settings_tts_voice_numbered,
            url = AISHELL3_URL,
            gender = gender,
            modelDirId = AISHELL3_DIR,
            speakerId = speakerId,
            sizeMb = AISHELL3_SIZE_MB,
            kind = TtsModelKind.VITS_LEXICON,
            languages = setOf("zh"),
            displayName = "编号 $speakerId",
            speakerIds = AISHELL3_KEEP.keys.toList(),
        )
    }
}
