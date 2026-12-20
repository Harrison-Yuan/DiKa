package com.dika.voice.core

/** 会话对外状态，UI / Overlay 只订阅这一条流。 */
sealed interface VoiceState {
    data object Idle : VoiceState
    data object Listening : VoiceState
    data object Thinking : VoiceState
    data object Speaking : VoiceState
    data class Done(val transcript: String) : VoiceState
    data class Blocked(val reason: String) : VoiceState
    data class NotUnderstood(val transcript: String) : VoiceState
    data class AgentAnswer(val text: String) : VoiceState
}

/** 会话事件流：UI、语音日志、Trace 都作为订阅者，不再由编排层直接回调多个模块。 */
sealed interface VoiceEvent {
    data class TurnStarted(val trigger: VoiceTrigger) : VoiceEvent
    data class Heard(val transcript: String) : VoiceEvent
    data class PartialTranscript(val text: String) : VoiceEvent
    data class Responded(val text: String) : VoiceEvent
    data class Failed(val reason: String) : VoiceEvent
    data class StateChanged(val state: VoiceState) : VoiceEvent
}
