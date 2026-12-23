package com.dika.voice.core

import kotlinx.coroutines.flow.StateFlow

/** 语言代码，与现有 VoiceLanguage.code 一致（如 "zh" / "ru"）。 */
@JvmInline
value class LanguageCode(val value: String) {
    init {
        require(value.isNotBlank()) { "language code must not be blank" }
    }
}

enum class VoiceGender { MALE, FEMALE }

/**
 * 语音链路统一配置快照。
 * 各模块只读这一份配置，不再自行读取 SharedPreferences。
 */
data class VoiceConfig(
    val voiceEnabled: Boolean = true,
    val ttsEnabled: Boolean = true,
    val closeAfterCommand: Boolean = false,
    val language: LanguageCode = LanguageCode("zh"),
    val agentName: String = "",
    val personaId: String? = null,
    val gender: VoiceGender = VoiceGender.MALE,
    val offlineVoiceId: String? = null,
    val onlineVoiceSource: String = VoiceSettingsKeys.DEFAULT_TTS_SOURCE,
    val speechRate: Float = 1.0f,
    val liveliness: Int = 50,
    val voiceKeycode: Int = 0,
    val voiceCompanionsCsv: String = "",
    val wakeWordEnabled: Boolean = false,
    val wakeWordId: String? = null,

    /** 唤醒词跟随助手名字：改名即改唤醒词，名字拼不出来时回退 [wakeWordId]。 */
    val wakeWordFollowsName: Boolean = true,
    val nativeAssistantDisabled: Boolean = false,
) {
}

/** 配置的唯一读取口；具体实现由设置模块提供。 */
interface VoiceConfigSource {
    val config: StateFlow<VoiceConfig>
}
