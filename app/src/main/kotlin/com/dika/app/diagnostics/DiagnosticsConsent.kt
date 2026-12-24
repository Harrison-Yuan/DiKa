package com.dika.app.diagnostics

import android.content.Context
import com.dika.app.data.repository.SettingsRepository

/**
 * The one gate every diagnostic upload consults.
 *
 * Before this, [SettingsRepository.isLogUploadAutoEnabled] governed only [LogUploader]'s recorded
 * logs. [BootScribe]'s four report kinds (boot / wake / window / mic-probe) posted to the same site
 * while reading nothing -- so a driver who turned "auto upload" off still had vehicle state leaving
 * the car. The cause was structural, not careless: the repository is Room-backed and its getter
 * suspends, while BootScribe runs on a plain daemon thread it starts before anything else.
 *
 * The stored answer stays in Room (one source of truth) and is mirrored into SharedPreferences on
 * every read and every change, which is what the non-suspend callers read. [DEFAULT_ALLOWED] is the
 * same value the stored key defaults to, so a unit that never touched the switch behaves identically
 * either way; the only window where the mirror can lag is an edit made outside the app.
 */
object DiagnosticsConsent {
    private const val MIRROR_PREFS = "diagnostics_consent"
    private const val KEY_ALLOWED = "upload_allowed"

    /** Matches `getString(KEY_LOG_UPLOAD_AUTO, "true")` in SettingsRepository. */
    internal const val DEFAULT_ALLOWED = true

    /** Authoritative read (Room), refreshing the mirror for the non-suspend callers. */
    suspend fun refresh(settings: SettingsRepository, context: Context): Boolean {
        val allowed = settings.isLogUploadAutoEnabled()
        runCatching {
            mirror(context).edit().putBoolean(KEY_ALLOWED, allowed).apply()
        }
        return allowed
    }

    /** Non-suspend read for BootScribe's daemon thread and any other reporter without a coroutine. */
    fun uploadsAllowed(context: Context): Boolean =
        runCatching { mirror(context).getBoolean(KEY_ALLOWED, DEFAULT_ALLOWED) }.getOrDefault(DEFAULT_ALLOWED)

    private fun mirror(context: Context) =
        context.applicationContext.getSharedPreferences(MIRROR_PREFS, Context.MODE_PRIVATE)
}
