package com.dika.app.cluster

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dika.app.data.settings.voiceSettingsOf
import com.dika.voice.core.VoiceSettingsKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.dika.voice.input.DEFAULT_VOICE_KEYCODE

/**
 * The "voice" SharedPreferences file is the single voice config store, and only
 * [com.dika.voice.core.VoiceSettingsRepository] writes it. On a fresh install the key is absent,
 * and whatever fallback the readers pick is what the first steering-wheel press meets. All readers
 * must fall back to `true`: the assistant tab and the key service share that default now.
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
            .putBoolean(VoiceSettingsKeys.VOICE_ENABLED, false).commit()

        assertEquals(false, readSteeringKeyOwners(context).voiceEnabled)
    }

    @Test fun `a mirror written on owns the key`() {
        context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit()
            .putBoolean(VoiceSettingsKeys.VOICE_ENABLED, true).commit()

        assertEquals(true, readSteeringKeyOwners(context).voiceEnabled)
    }

    @Test fun `an absent voice switch defaults to enabled`() {
        assertTrue(voiceSettingsOf(context).read().voiceEnabled)
    }
}
