package com.dika.voice.core

/** 一次会话的触发来源。 */
sealed interface VoiceTrigger {
    data class KeyPress(val atMs: Long) : VoiceTrigger
    data class WakeWord(val preRoll: ShortArray, val atMs: Long) : VoiceTrigger
    data class Automation(val atMs: Long) : VoiceTrigger
}

/** 一次语音轮次的上下文；跨模块传递，不在各层重新读取配置。 */
data class TurnContext(
    val config: VoiceConfig,
    val startedAtMs: Long,
)

/** 16 kHz 单声道 PCM16 音频帧。 */
class AudioFrame(
    val samples: ShortArray,
    val capturedAtMs: Long,
)

/** 识别侧事件，与现有 ContinuousAsrEvent 对齐。 */
sealed interface TranscriptEvent {
    data object SpeechStart : TranscriptEvent
    data class Partial(val text: String) : TranscriptEvent
    data class Final(val text: String) : TranscriptEvent
    data class SilenceTick(val silentMs: Long) : TranscriptEvent
    data class Failed(val reason: String) : TranscriptEvent
}
