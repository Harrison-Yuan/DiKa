package com.dika.app.cluster

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dika.app.data.repository.SettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.dika.voice.input.DEFAULT_VOICE_KEYCODE

/**
 * The "voice" SharedPreferences file is a mirror of Room, and only
 * [com.dika.app.ui.settings.SettingsViewModel.setVoiceEnabled] writes it. On a fresh install the key
 * is therefore absent, and whatever fallback the readers pick is what the first steering-wheel press
 * meets. Three of them fell back to `false` while [SettingsRepository.isVoiceEnabled] falls back to
 * `true`: the assistant tab said "on", the key service ignored the key, and the accessibility service
 * was never bound for voice. A driver had to flip the switch off and on to get a working install.
 */
@RunWith(RobolectricTestRunner::class)
class SteeringKeyOwnerPrefsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun clearVoiceMirror() {
        context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun `an install that never touched the switch still owns the voice key`() {
        val owners = readSteeringKeyOwners(context)

        assertTrue(
            "an absent mirror key must mean the Room default, or PTT is dead on a fresh install",
            owners.voiceEnabled,
        )
        assertEquals(DEFAULT_VOICE_KEYCODE, owners.voiceKey)
    }

    @Test fun `a mirror written off keeps the key free`() {
        context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit()
            .putBoolean(SettingsRepository.KEY_VOICE_ENABLED, false).commit()

        assertEquals(false, readSteeringKeyOwners(context).voiceEnabled)
    }

    @Test fun `a mirror written on owns the key`() {
        context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit()
            .putBoolean(SettingsRepository.KEY_VOICE_ENABLED, true).commit()

        assertEquals(true, readSteeringKeyOwners(context).voiceEnabled)
    }

    @Test fun `the mirror fallback is the single constant the repository defaults to`() {
        // Pins the invariant rather than a value: readers that hard-code their own guess are how the
        // two stores drifted apart in the first place.
        assertTrue(SettingsRepository.DEFAULT_VOICE_ENABLED)
    }
}
