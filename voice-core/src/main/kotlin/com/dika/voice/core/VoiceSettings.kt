package com.dika.voice.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** "voice" SharedPreferences 文件中的全部配置键。 */
object VoiceSettingsKeys {
    const val PREFS_NAME = "voice"

    const val VOICE_ENABLED = "voice_enabled"
    const val VOICE_KEYCODE = "voice_keycode"
    const val VOICE_COMPANIONS = "voice_keycode_companions"
    const val TTS_ENABLED = "tts_enabled"
    const val CLOSE_AFTER_COMMAND = "close_after_command"
    const val LANGUAGE = "voice_language"
    const val TTS_VOICE = "tts_voice"
    const val TTS_SOURCE = "tts_source"
    const val TTS_RATE = "tts_rate"
    const val TTS_LIVELINESS = "tts_liveliness"
    const val AGENT_NAME = "agent_name"
    const val AGENT_PERSONA = "agent_persona"
    const val AGENT_GENDER = "agent_gender"
    const val WAKE_WORD_ENABLED = "wake_word_enabled"
    const val WAKE_WORD_ID = "wake_word_id"
    const val WAKE_WORD_FOLLOW_NAME = "wake_word_follow_name"
    const val DISABLE_NATIVE_ASSISTANT = "disable_native_assistant"

    const val DEFAULT_LANGUAGE = "zh"
    /**
     * 首装/从未改过时的语音源：微软 Edge 在线语音（= 常量 `OnlineVoiceCatalog.EDGE`，voice-tts 模块，
     * voice-core 不能反向依赖，所以这里只能是字面量）。选它而不是「离线」：离线中文模型只有 8 kHz，
     * 而 Edge 是 24 kHz 且不需要任何密钥或付费账号；断网/超时由 TtsRouter 逐条回落离线音色，
     * 所以语音页仍然会把那 30 MB 的离线音色作为兜底提示下载。
     */
    const val DEFAULT_TTS_SOURCE = "edge"
    const val LEGACY_TTS_SOURCE = "openai"
    /** Online voice sources that went with OpenRouter and must be rewritten on read. */
    const val LEGACY_GEMINI_TTS_SOURCE = "gemini"
    const val LEGACY_SEED_TTS_SOURCE = "seed"
    val LEGACY_TTS_SOURCES = setOf(LEGACY_TTS_SOURCE, LEGACY_GEMINI_TTS_SOURCE, LEGACY_SEED_TTS_SOURCE)
    const val DEFAULT_SPEECH_RATE = 1.0f

    /**
     * 「活人感」滑杆的中位。50 不是随手取的：TtsTuning 把 noiseScale/noiseScaleW 的曲线中心放在这里，
     * 对应的正是 VITS 作者发布默认值（0.667 / 0.8）。旧的 33 会把两个值压到 ~0.4，发音时长被压短，
     * 8 kHz 的中文模型听着就是囫囵吞字（车主反馈 2026-12-23）。
     */
    const val DEFAULT_LIVELINESS = 50
    const val DEFAULT_WAKE_WORD_ENABLED = false

    /** 改名即改唤醒词：默认跟随助手名字，选预设词时关掉。 */
    const val DEFAULT_WAKE_WORD_FOLLOW_NAME = true
}

/** 配置存储端口；Android 端由 SharedPreferences("voice") 实现，测试用内存实现。 */
interface VoiceKeyValueStore {
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getString(key: String, default: String?): String?
    fun getFloat(key: String, default: Float): Float
    fun getInt(key: String, default: Int): Int

    fun putBoolean(key: String, value: Boolean)
    fun putString(key: String, value: String)
    fun putFloat(key: String, value: Float)
    fun putInt(key: String, value: Int)

    /** 任意类型写入，供备份/预设恢复等透传键使用。 */
    fun putRaw(key: String, value: Any)

    /** 监听任意键变化；返回取消监听的句柄。 */
    fun observe(onChange: () -> Unit): AutoCloseable
}

/**
 * 语音配置的同步读写门面：负责键名、默认值和旧值迁移的唯一映射。
 * 无协程/Flow 依赖，可在无障碍服务和每帧读取路径上直接使用。
 */
class VoiceSettings(private val store: VoiceKeyValueStore) {

    fun read(): VoiceConfig {
        val language = store.getString(VoiceSettingsKeys.LANGUAGE, null)
            ?.takeIf { it.isNotBlank() } ?: VoiceSettingsKeys.DEFAULT_LANGUAGE
        val source = normalizeSource()
        return VoiceConfig(
            voiceEnabled = store.getBoolean(VoiceSettingsKeys.VOICE_ENABLED, true),
            ttsEnabled = store.getBoolean(VoiceSettingsKeys.TTS_ENABLED, true),
            closeAfterCommand = store.getBoolean(VoiceSettingsKeys.CLOSE_AFTER_COMMAND, false),
            language = LanguageCode(language),
            agentName = store.getString(VoiceSettingsKeys.AGENT_NAME, "") ?: "",
            personaId = store.getString(VoiceSettingsKeys.AGENT_PERSONA, null),
            gender = if (store.getString(VoiceSettingsKeys.AGENT_GENDER, "m") == "f") {
                VoiceGender.FEMALE
            } else {
                VoiceGender.MALE
            },
            offlineVoiceId = store.getString(VoiceSettingsKeys.TTS_VOICE, null),
            onlineVoiceSource = source,
            speechRate = store.getFloat(VoiceSettingsKeys.TTS_RATE, VoiceSettingsKeys.DEFAULT_SPEECH_RATE),
            liveliness = store.getInt(VoiceSettingsKeys.TTS_LIVELINESS, VoiceSettingsKeys.DEFAULT_LIVELINESS),
            voiceKeycode = store.getInt(VoiceSettingsKeys.VOICE_KEYCODE, 0),
            voiceCompanionsCsv = store.getString(VoiceSettingsKeys.VOICE_COMPANIONS, "") ?: "",
            wakeWordEnabled = store.getBoolean(VoiceSettingsKeys.WAKE_WORD_ENABLED, VoiceSettingsKeys.DEFAULT_WAKE_WORD_ENABLED),
            wakeWordId = store.getString(VoiceSettingsKeys.WAKE_WORD_ID, null),
            wakeWordFollowsName = store.getBoolean(
                VoiceSettingsKeys.WAKE_WORD_FOLLOW_NAME,
                VoiceSettingsKeys.DEFAULT_WAKE_WORD_FOLLOW_NAME,
            ),
            nativeAssistantDisabled = store.getBoolean(VoiceSettingsKeys.DISABLE_NATIVE_ASSISTANT, false),
        )
    }

    private fun normalizeSource(): String {
        val raw = store.getString(VoiceSettingsKeys.TTS_SOURCE, null)
        if (raw in VoiceSettingsKeys.LEGACY_TTS_SOURCES) {
            // 已移除的旧后端（openai / OpenRouter 的 gemini、seed）：读到时顺手重写，保证后续读取和备份都是新值。
            store.putString(VoiceSettingsKeys.TTS_SOURCE, VoiceSettingsKeys.DEFAULT_TTS_SOURCE)
            return VoiceSettingsKeys.DEFAULT_TTS_SOURCE
        }
        return raw?.takeIf { it.isNotBlank() } ?: VoiceSettingsKeys.DEFAULT_TTS_SOURCE
    }

    fun setVoiceEnabled(enabled: Boolean) = store.putBoolean(VoiceSettingsKeys.VOICE_ENABLED, enabled)
    fun setTtsEnabled(enabled: Boolean) = store.putBoolean(VoiceSettingsKeys.TTS_ENABLED, enabled)
    fun setCloseAfterCommand(enabled: Boolean) =
        store.putBoolean(VoiceSettingsKeys.CLOSE_AFTER_COMMAND, enabled)
    fun setLanguage(code: String) = store.putString(VoiceSettingsKeys.LANGUAGE, code)
    fun setAgentName(name: String) = store.putString(VoiceSettingsKeys.AGENT_NAME, name)
    fun setPersonaId(id: String) = store.putString(VoiceSettingsKeys.AGENT_PERSONA, id)
    fun setGender(gender: VoiceGender) =
        store.putString(VoiceSettingsKeys.AGENT_GENDER, if (gender == VoiceGender.FEMALE) "f" else "m")
    fun setOfflineVoiceId(voiceId: String) = store.putString(VoiceSettingsKeys.TTS_VOICE, voiceId)
    fun setTtsSource(source: String) = store.putString(VoiceSettingsKeys.TTS_SOURCE, source)
    fun setSpeechRate(rate: Float) = store.putFloat(VoiceSettingsKeys.TTS_RATE, rate)
    fun setLiveliness(value: Int) = store.putInt(VoiceSettingsKeys.TTS_LIVELINESS, value)
    fun setVoiceKeycode(keycode: Int) = store.putInt(VoiceSettingsKeys.VOICE_KEYCODE, keycode)
    fun setVoiceCompanionsCsv(csv: String) = store.putString(VoiceSettingsKeys.VOICE_COMPANIONS, csv)
    fun setWakeWordEnabled(enabled: Boolean) =
        store.putBoolean(VoiceSettingsKeys.WAKE_WORD_ENABLED, enabled)
    /**
     * 选一条预设唤醒词。同时关掉「跟随助手名字」：这两键是一件事，分开写会让读侧看到
     * 「跟随名字 + 旧预设 id」的中间态，唤醒词会闪一下才落到 driver 刚点的那条。
     */
    fun setWakeWordPreset(id: String) {
        store.putBoolean(VoiceSettingsKeys.WAKE_WORD_FOLLOW_NAME, false)
        store.putString(VoiceSettingsKeys.WAKE_WORD_ID, id)
    }

    fun setWakeWordFollowsName(follows: Boolean) =
        store.putBoolean(VoiceSettingsKeys.WAKE_WORD_FOLLOW_NAME, follows)
    fun setNativeAssistantDisabled(disabled: Boolean) =
        store.putBoolean(VoiceSettingsKeys.DISABLE_NATIVE_ASSISTANT, disabled)

    /** 供设置预设/恢复流程透传非 VoiceConfig 的键（如季节性解锁标记）。 */
    fun putRaw(key: String, value: Any) = store.putRaw(key, value)
}

/**
 * 响应式配置仓库：维护 [config] 的 StateFlow，自身写入后同步刷新，
 * 也通过 [VoiceKeyValueStore.observe] 感知外部写入。
 */
class VoiceSettingsRepository(
    store: VoiceKeyValueStore,
) : VoiceConfigSource {
    private val settings = VoiceSettings(store)
    private val _config = MutableStateFlow(settings.read())
    override val config: StateFlow<VoiceConfig> = _config.asStateFlow()
    private var subscription: AutoCloseable? = store.observe { refresh() }

    fun current(): VoiceConfig = _config.value

    fun read(): VoiceConfig = settings.read()

    fun refresh() {
        _config.value = settings.read()
    }

    fun close() {
        subscription?.close()
        subscription = null
    }

    fun setVoiceEnabled(enabled: Boolean) = update { settings.setVoiceEnabled(enabled) }
    fun setTtsEnabled(enabled: Boolean) = update { settings.setTtsEnabled(enabled) }
    fun setCloseAfterCommand(enabled: Boolean) = update { settings.setCloseAfterCommand(enabled) }
    fun setLanguage(code: String) = update { settings.setLanguage(code) }
    fun setAgentName(name: String) = update { settings.setAgentName(name) }
    fun setPersonaId(id: String) = update { settings.setPersonaId(id) }
    fun setGender(gender: VoiceGender) = update { settings.setGender(gender) }
    fun setOfflineVoiceId(voiceId: String) = update { settings.setOfflineVoiceId(voiceId) }
    fun setTtsSource(source: String) = update { settings.setTtsSource(source) }
    fun setSpeechRate(rate: Float) = update { settings.setSpeechRate(rate) }
    fun setLiveliness(value: Int) = update { settings.setLiveliness(value) }
    fun setVoiceKeycode(keycode: Int) = update { settings.setVoiceKeycode(keycode) }
    fun setVoiceCompanionsCsv(csv: String) = update { settings.setVoiceCompanionsCsv(csv) }
    fun setWakeWordEnabled(enabled: Boolean) = update { settings.setWakeWordEnabled(enabled) }
    fun setWakeWordPreset(id: String) = update { settings.setWakeWordPreset(id) }
    fun setWakeWordFollowsName(follows: Boolean) = update { settings.setWakeWordFollowsName(follows) }
    fun setNativeAssistantDisabled(disabled: Boolean) =
        update { settings.setNativeAssistantDisabled(disabled) }
    fun putRaw(key: String, value: Any) = update { settings.putRaw(key, value) }

    private inline fun update(write: () -> Unit) {
        write()
        refresh()
    }
}
