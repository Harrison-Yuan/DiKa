package com.dika.voice.tts

/**
 * 已导入的外部语音包音色（MultiTTS 的 `vcstts` 等厂商引擎）在 TTS 路由里的最小契约。
 *
 * 这些音色不走 sherpa-onnx 的 [VoicePack] 链路：模型是厂商私有格式，由 app 侧的 native SDK
 * 适配器合成 PCM。[TtsEngine] 选中它们时用它代替离线内核出声，失败则回落到离线音色。
 */
interface VendorVoiceSource {
    /** [voiceId] 是否属于已导入的外部包（决定离线路径走 sherpa 还是走厂商内核）。 */
    fun owns(voiceId: String): Boolean

    /** [voiceId] 声明的采样率；未知音色回落到 [DEFAULT_VENDOR_SAMPLE_RATE]。 */
    fun sampleRate(voiceId: String): Int

    /** 用 [voiceId] 合成 [text]，返回 PCM16 单声道 float；失败抛异常。 */
    suspend fun synthesize(voiceId: String, text: String): FloatArray

    /** 打断当前合成（barge-in）：厂商内核是阻塞调用，取消必须落到 native 层。 */
    fun cancel()
}

/** 外部包音色没声明采样率时的兜底（MultiTTS 厂商引擎普遍是 24 kHz）。 */
const val DEFAULT_VENDOR_SAMPLE_RATE = 24_000
