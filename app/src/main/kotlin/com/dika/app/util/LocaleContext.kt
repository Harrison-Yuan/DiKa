package com.dika.app.util

import android.content.Context
import android.content.res.Configuration
import com.dika.app.Region
import com.dika.app.data.local.LocalePreferences
import java.util.Locale

/**
 * Returns a [Context] configured with the app's user-selected language
 * ([LocalePreferences]), falling back to the region language — matching
 * `MainActivity.attachBaseContext` / `MainActivity.DEFAULT_LANG`.
 *
 * Use for any locale-sensitive formatting or `getString` performed OFF the
 * Activity context (e.g. from a ViewModel holding `@ApplicationContext`, which
 * is NOT localized and stays on the head unit's system locale — often zh/en).
 *
 * Build on demand; do NOT cache the result — the application context keeps the
 * old locale after a language switch, so a cached localized context would go stale.
 */
fun Context.appLocalizedContext(): Context = localizedContext(appLanguageTag())

/**
 * The stored language tag (region language when nothing is stored). Legacy tags are migrated to
 * the region language once at startup ([com.dika.app.DiKaApp.bootstrapLocale]), so the raw value is
 * already normalized before any UI or resource lookup runs.
 */
internal fun Context.appLanguageTag(): String =
    LocalePreferences(this).getLanguage() ?: Region.UI_LANGUAGE

internal fun Context.localizedContext(lang: String): Context {
    val config = Configuration(resources.configuration).apply {
        setLocale(Locale.forLanguageTag(lang))
    }
    return createConfigurationContext(config)
}

