package com.dika.voice.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** HTTP-level failure from a model endpoint; [code] lets callers tell auth/limit/server errors apart. */
class LlmHttpException(val code: Int) : IOException("LLM HTTP $code")

/** Raw LLM transport used by [LlmAgentBackend]; the app adapts its OpenRouter client to it. */
interface LlmTransport {
    /** Fire-and-forget connection warm-up for [baseUrl]. */
    fun prewarm(baseUrl: String)

    suspend fun chatRaw(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        messages: JSONArray,
        tools: JSONArray?,
        extras: JSONObject? = null,
    ): Result<JSONObject>

    suspend fun chatStream(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        messages: JSONArray,
        tools: JSONArray?,
        extras: JSONObject? = null,
        onDelta: (String) -> Unit,
    ): Result<JSONObject>
}
