package com.dika.app.di

import android.content.Context
import android.content.SharedPreferences
import com.dika.app.data.settings.voiceSettingsRepositoryOf
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Test

class VoiceModuleGateTest {

    /** Empty prefs file: every read returns the default the caller passes. */
    private fun emptyPrefsContext(): Context {
        val prefs = mockk<SharedPreferences>(relaxed = true) {
            every { getBoolean(any(), any()) } answers { secondArg() }
        }
        return mockk(relaxed = true) {
            every { getSharedPreferences("voice", Context.MODE_PRIVATE) } returns prefs
        }
    }

    @Test fun `close after command is off on a fresh install`() {
        val repo = voiceSettingsRepositoryOf(emptyPrefsContext())
        assertFalse(VoiceModule.provideVoiceGate(repo).closeAfterCommand())
    }
}
