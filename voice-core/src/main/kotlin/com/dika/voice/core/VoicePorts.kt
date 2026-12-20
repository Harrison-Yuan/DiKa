package com.dika.voice.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** 触发源（方向盘按键、唤醒词、自动化）统一出口。 */
interface VoiceTriggerSource {
    val triggers: Flow<VoiceTrigger>
}

/** 麦克风会话：独占采集、媒体 duck/焦点、回声策略都由实现内部管理。 */
interface AudioSession {
    fun open(preRoll: ShortArray? = null, maxDurationMs: Long = Long.MAX_VALUE): Flow<AudioFrame>
    fun close()
}

/** 本地或云端识别器的统一接口。 */
interface SpeechRecognizer {
    fun isReady(): Boolean
    fun transcribe(frames: Flow<AudioFrame>): Flow<TranscriptEvent>
    fun warmUp() {}
    fun release() {}
}

/** 合成结果：单声道 float PCM 与采样率。 */
class AudioChunk(
    val samples: FloatArray,
    val sampleRate: Int,
)

/** 本地或云端 TTS 合成器统一接口，只负责文本 -> 音频，不负责播放。 */
interface SpeechSynthesizer {
    fun isReady(): Boolean
    suspend fun synthesize(text: String, language: LanguageCode): Result<AudioChunk>

    suspend fun synthesizeStream(
        text: String,
        language: LanguageCode,
        onChunk: suspend (FloatArray) -> Unit,
    ): Result<Unit> = synthesize(text, language).map { chunk ->
        if (chunk.samples.isNotEmpty()) onChunk(chunk.samples)
    }
}

/** 音频播放出口：AudioTrack 生命周期、打断、可听判定由实现内部管理。 */
interface AudioPlayer {
    val speaking: StateFlow<Boolean>
    fun play(chunk: AudioChunk): Boolean
    fun stop()
    fun audible(): Boolean = speaking.value
}

/** 会话使用的“说话/流式队列”出口，内部组合合成器与播放器。 */
interface SpeechOutput {
    val speaking: StateFlow<Boolean>
    fun isReady(): Boolean
    fun speak(text: String): Boolean
    fun startQueue(): SpeechQueue?
    fun stop()
    fun audible(): Boolean = speaking.value
    fun warmUp() {}
    fun reload() {}
    fun prewarmNetwork() {}

    interface SpeechQueue {
        fun enqueue(text: String): Boolean
        fun finish()
        suspend fun awaitPlayed() {}
    }
}

enum class AgentErrorCode {
    NOT_CONFIGURED,
    NO_CONNECTION,
    BAD_KEY,
    RATE_LIMIT,
    SERVER_UNAVAILABLE,
    NO_FUNDS,
    MODEL_NOT_FOUND,
    BAD_REQUEST,
    INTERRUPTED,
    EMPTY_REPLY,
    LOOP,
    TOO_MANY_TOOL_ROUNDS,
    BUSY,
    UNKNOWN,
}

data class ToolOutcome(val name: String, val ok: Boolean)

sealed interface AgentOutcome {
    data class Answer(val text: String, val tools: List<ToolOutcome> = emptyList()) : AgentOutcome
    data object Disabled : AgentOutcome
    data class Error(val code: AgentErrorCode, val detail: String? = null) : AgentOutcome
}

/** Agent 能力出口；错误用枚举表达，不再依赖本地化文案做匹配。 */
interface AgentService {
    suspend fun isConfigured(): Boolean
    suspend fun prewarm() {}
    suspend fun ask(
        text: String,
        onFiller: ((String) -> Unit)? = null,
        onSentence: ((String) -> Unit)? = null,
    ): AgentOutcome
    suspend fun noteAction(text: String) {}
    suspend fun expectsFollowUp(): Boolean = false
}
