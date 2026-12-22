package com.dika.app.agent

import android.util.Log
import com.dika.app.data.repository.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One-time migration off retired connection setups: moves a saved z.ai key into the custom
 * connection slot when custom is not already fully configured, redirects primary/fallback
 * selectors away from the retired z.ai and Google-direct ids, clears their legacy keys, and drops
 * an OpenRouter key/model left behind by the built-in slot that now points at DeepSeek. Safe to
 * run on every startup (and after restoring an older backup, which restarts the process).
 */
@Singleton
class LlmConnectionMigration @Inject constructor(
    private val settingsRepository: SettingsRepository,
) {
    suspend fun run() {
        val zaiKey = settingsRepository.getString(SettingsRepository.KEY_ZAI_API_KEY, "")
        val googleKey = settingsRepository.getString(LEGACY_GOOGLE_API_KEY, "")
        val googleModel = settingsRepository.getString(LEGACY_GOOGLE_MODEL, "")
        val primary = settingsRepository.getString(SettingsRepository.KEY_AGENT_PRIMARY_CONN, "")
        val fallback = settingsRepository.getString(SettingsRepository.KEY_AGENT_FALLBACK_CONN, "")
        val openRouterKey = settingsRepository.getString(SettingsRepository.KEY_OPENROUTER_API_KEY, "")
        // The built-in slot now points at DeepSeek: an OpenRouter key ("sk-or-...") and its model
        // ids can never work there. Clearing them makes the UI ask for a DeepSeek key again, and
        // saving that key fills the default model.
        val staleOpenRouter = openRouterKey.startsWith(LEGACY_OPENROUTER_KEY_PREFIX)
        val zaiTouched = zaiKey.isNotBlank() || primary == LEGACY_ZAI_ID || fallback == LEGACY_ZAI_ID
        val googleTouched = googleKey.isNotBlank() || googleModel.isNotBlank() ||
            primary == LEGACY_GOOGLE_ID || fallback == LEGACY_GOOGLE_ID
        if (!zaiTouched && !googleTouched && !staleOpenRouter) return

        val migrateIntoCustom = zaiKey.isNotBlank() && !isCustomSlotConfigured()
        val updates = buildMap {
            if (migrateIntoCustom) {
                put(SettingsRepository.KEY_CUSTOM_NAME, ZAI_LABEL)
                put(SettingsRepository.KEY_CUSTOM_BASE_URL, ZAI_BASE_URL)
                put(SettingsRepository.KEY_CUSTOM_API_KEY, zaiKey)
                put(SettingsRepository.KEY_CUSTOM_MODEL, ZAI_MODEL)
                put(SettingsRepository.KEY_CUSTOM_EXTRA_JSON, ZAI_EXTRA_JSON)
            }
            val zaiReplacement = if (migrateIntoCustom) LlmConnectionResolver.ID_CUSTOM else ""
            if (primary == LEGACY_ZAI_ID) put(SettingsRepository.KEY_AGENT_PRIMARY_CONN, zaiReplacement)
            if (fallback == LEGACY_ZAI_ID) put(SettingsRepository.KEY_AGENT_FALLBACK_CONN, zaiReplacement)
            if (zaiKey.isNotEmpty()) put(SettingsRepository.KEY_ZAI_API_KEY, "")
            // A retired primary/fallback selection is cleared, not rewritten: an empty primary falls
            // back to the built-in slot in LlmConnectionResolver.
            if (primary == LEGACY_GOOGLE_ID) put(SettingsRepository.KEY_AGENT_PRIMARY_CONN, "")
            if (fallback == LEGACY_GOOGLE_ID) put(SettingsRepository.KEY_AGENT_FALLBACK_CONN, "")
            if (googleKey.isNotEmpty()) put(LEGACY_GOOGLE_API_KEY, "")
            if (googleModel.isNotEmpty()) put(LEGACY_GOOGLE_MODEL, "")
            if (staleOpenRouter) {
                put(SettingsRepository.KEY_OPENROUTER_API_KEY, "")
                put(SettingsRepository.KEY_OPENROUTER_MODEL, "")
            }
        }
        settingsRepository.setStrings(updates)
        val summary = when {
            migrateIntoCustom -> "migrated legacy z.ai connection into custom slot"
            zaiKey.isNotBlank() -> "cleared legacy z.ai key and selectors (custom slot already configured)"
            zaiTouched -> "cleared stale legacy z.ai selectors"
            googleTouched -> "cleared retired Google-direct key, model and selectors"
            else -> "cleared legacy OpenRouter key and model (built-in slot now uses DeepSeek)"
        }
        Log.i(TAG, summary)
    }

    private suspend fun isCustomSlotConfigured(): Boolean {
        val url = settingsRepository.getString(SettingsRepository.KEY_CUSTOM_BASE_URL, "")
        val key = settingsRepository.getString(SettingsRepository.KEY_CUSTOM_API_KEY, "")
        val model = settingsRepository.getString(SettingsRepository.KEY_CUSTOM_MODEL, "")
        return url.isNotBlank() && key.isNotBlank() && model.isNotBlank()
    }

    companion object {
        private const val TAG = "LlmConnectionMigration"
        private const val LEGACY_ZAI_ID = "zai"
        private const val LEGACY_GOOGLE_ID = "google"
        /** History key names of the retired Google-direct slot: its SettingsRepository constants are
         *  gone, so the literals live here only to wipe leftovers from an old install or backup. */
        private const val LEGACY_GOOGLE_API_KEY = "google_api_key"
        private const val LEGACY_GOOGLE_MODEL = "google_model"
        private const val LEGACY_OPENROUTER_KEY_PREFIX = "sk-or-"
        const val ZAI_LABEL = "z.ai"
        const val ZAI_BASE_URL = "https://api.z.ai/api/paas/v4"
        const val ZAI_MODEL = "glm-4.7-flash"
        const val ZAI_EXTRA_JSON = """{"thinking":{"type":"disabled"}}"""
    }
}
