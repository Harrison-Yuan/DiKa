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
    /** Legacy slot id kept so stored selectors/backups keep working; it now points at DeepSeek. */
    const val ID_OPENROUTER = "openrouter"
    const val ID_CUSTOM = "custom"

    /** Domestic built-in endpoint (previously OpenRouter, which needed a VPN in China). */
    const val OPENROUTER_BASE_URL = "https://api.deepseek.com/v1"

    /** Default built-in model: DeepSeek's fast general chat model. */
    const val DEFAULT_OPENROUTER_MODEL = "deepseek-chat"
}

/** Resolves the configured connection slots; implemented in the app over settings storage. */
interface LlmConnectionProvider {
    suspend fun get(id: String): LlmConnection?
    suspend fun configured(): List<LlmConnection>
    suspend fun primary(): LlmConnection?
    suspend fun fallback(): LlmConnection?
}
