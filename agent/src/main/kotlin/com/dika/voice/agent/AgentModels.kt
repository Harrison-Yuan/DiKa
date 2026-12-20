package com.dika.voice.agent

/** One tool invocation requested by the model. [arguments] is the raw JSON string. */
data class AgentToolCall(val id: String, val name: String, val arguments: String)

/** Chat message in OpenRouter wire vocabulary. */
sealed interface AgentMessage {
    data class System(val content: String) : AgentMessage
    data class User(val content: String) : AgentMessage
    data class Assistant(val content: String?, val toolCalls: List<AgentToolCall> = emptyList()) : AgentMessage
    data class Tool(val toolCallId: String, val content: String) : AgentMessage
}

/** One model turn: final text and/or requested tool calls. [finishReason] is the provider's
 *  stop reason (stop / length / tool_calls / …), null when it said nothing. */
data class AgentReply(
    val content: String?,
    val toolCalls: List<AgentToolCall>,
    val finishReason: String? = null,
)
