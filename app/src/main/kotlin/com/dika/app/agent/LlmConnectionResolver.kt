package com.dika.app.agent

import com.dika.app.data.repository.SettingsRepository
import com.dika.voice.agent.LlmConnection
import com.dika.voice.agent.LlmConnectionIds
import com.dika.voice.agent.LlmConnectionProvider
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resolves the two connection slots (OpenRouter / custom) from the settings table.
 * A connection is "configured" when every field it needs is non-blank.
 */
@Singleton
class LlmConnectionResolver @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : LlmConnectionProvider {
    /** Returns the connection if fully configured, else null. */
    override suspend fun get(id: String): LlmConnection? = when (id) {
        ID_OPENROUTER -> {
            val key = str(SettingsRepository.KEY_OPENROUTER_API_KEY)
            val model = str(SettingsRepository.KEY_OPENROUTER_MODEL)
            if (key.isBlank() || model.isBlank()) null
            else LlmConnection(ID_OPENROUTER, "OpenRouter", OPENROUTER_BASE_URL, key, model)
        }
        ID_CUSTOM -> {
            val url = str(SettingsRepository.KEY_CUSTOM_BASE_URL).trim().trimEnd('/')
            val key = str(SettingsRepository.KEY_CUSTOM_API_KEY)
            val model = str(SettingsRepository.KEY_CUSTOM_MODEL)
            if (url.isBlank() || key.isBlank() || model.isBlank()) null
            else LlmConnection(
                ID_CUSTOM,
                str(SettingsRepository.KEY_CUSTOM_NAME).ifBlank { DEFAULT_CUSTOM_LABEL },
                url, key, model,
                str(SettingsRepository.KEY_CUSTOM_EXTRA_JSON),
            )
        }
        else -> null
    }

    override suspend fun configured(): List<LlmConnection> =
        listOf(ID_OPENROUTER, ID_CUSTOM).mapNotNull { get(it) }

    /**
     * The chosen primary slot, or — when it is unset or not fully configured — the first
     * configured slot. Users who fill in only the custom connection rarely open the
     * primary selector (#172), so the agent must not report "not configured" while a
     * usable connection exists.
     */
    override suspend fun primary(): LlmConnection? = get(primaryId()) ?: configured().firstOrNull()

    /** Fallback connection, or null when unset, unconfigured, or same as primary. */
    override suspend fun fallback(): LlmConnection? {
        val id = str(SettingsRepository.KEY_AGENT_FALLBACK_CONN)
        if (id.isBlank() || id == primary()?.id) return null
        return get(id)
    }

    private suspend fun primaryId(): String =
        str(SettingsRepository.KEY_AGENT_PRIMARY_CONN).ifBlank { ID_OPENROUTER }

    private suspend fun str(key: String): String = settingsRepository.getString(key, "")

    companion object {
        const val ID_OPENROUTER = LlmConnectionIds.ID_OPENROUTER
        const val ID_CUSTOM = LlmConnectionIds.ID_CUSTOM
        const val OPENROUTER_BASE_URL = LlmConnectionIds.OPENROUTER_BASE_URL
        /** Default for new users only: the Lite tier, cheapest and fastest of the current line,
         *  which is what the voice path is tuned for. */
        const val DEFAULT_OPENROUTER_MODEL = LlmConnectionIds.DEFAULT_OPENROUTER_MODEL
        // Selector label when the user left the custom connection unnamed. Matches the Chinese
        // settings title (自定义连接): this build ships for Chinese owners, and the label is what the
        // voice path reads back, so a leftover Russian word would be spoken to a Chinese driver.
        internal const val DEFAULT_CUSTOM_LABEL = "自定义"
    }
}
