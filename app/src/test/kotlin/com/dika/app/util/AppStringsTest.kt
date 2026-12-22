package com.dika.app.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dika.app.R
import com.dika.app.data.local.LocalePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The application context stays on the system locale (en-US under Robolectric, English on the
 * car); [AppStrings] must answer in the language stored in [LocalePreferences] instead.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AppStringsTest {
    private val app: Context = ApplicationProvider.getApplicationContext()
    private val locale = LocalePreferences(app)
    private val strings = AppStrings(app)

    @Test fun `answers in the app language, not the system one`() {
        locale.setLanguage("ru")
        assertEquals("Язык", strings.get(R.string.settings_language_title))
        assertEquals("Language", app.getString(R.string.settings_language_title))
    }

    @Test fun `a language switch applies on the next call`() {
        locale.setLanguage("ru")
        assertEquals("Язык", strings.get(R.string.settings_language_title))
        locale.setLanguage("zh")
        assertEquals("语言", strings.get(R.string.settings_language_title))
        assertEquals("语言", strings.context.getString(R.string.settings_language_title))
        locale.setLanguage("en")
        assertEquals("Language", strings.get(R.string.settings_language_title))
    }

    @Test fun `format args are applied in the app language`() {
        locale.setLanguage("zh")
        assertEquals(
            "dika_backup.zip，1.2 MB",
            strings.get(R.string.settings_config_saved_file, "dika_backup.zip", "1.2"),
        )
    }

    @Test fun `a lookup without args keeps a literal percent sign`() {
        locale.setLanguage("ru")
        assertTrue(strings.get(R.string.tech_hint_remain_kwh).contains("100 %"))
    }
}
