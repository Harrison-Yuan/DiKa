package com.dika.voice.agent

/** One OpenAI-compatible LLM connection resolved from settings. */
data class LlmConnection(
    val id: String,
    val label: String,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    /** Raw JSON object merged into every request body; only the custom slot fills it (#167). */
    val extraJson: String = "",
)

/** Connection ids and defaults shared by the resolver, the backend and the UI. */
object LlmConnectionIds {
    const val ID_OPENROUTER = "openrouter"
    const val ID_CUSTOM = "custom"
    const val OPENROUTER_BASE_URL = "https://openrouter.ai/api/v1"

    /** Default for new users only: the Lite tier, cheapest and fastest of the current line,
     *  which is what the voice path is tuned for. */
    const val DEFAULT_OPENROUTER_MODEL = "google/gemini-3.5-flash-lite"
}

/** Resolves the configured connection slots; implemented in the app over settings storage. */
interface LlmConnectionProvider {
    suspend fun get(id: String): LlmConnection?
    suspend fun configured(): List<LlmConnection>
    suspend fun primary(): LlmConnection?
    suspend fun fallback(): LlmConnection?
}
