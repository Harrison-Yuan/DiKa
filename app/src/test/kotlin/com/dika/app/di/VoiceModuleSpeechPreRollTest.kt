package com.dika.app.di

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dika.voice.models.ModelLoadGuard
import com.dika.voice.asr.AsrModels
import com.dika.voice.asr.SherpaAsrEngine
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.asr.OpenRouterSttClient
import com.dika.app.data.settings.voiceSettingsRepositoryOf
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.dika.voice.asr.LanguageRoutedAsr

@RunWith(RobolectricTestRunner::class)
class VoiceModuleSpeechPreRollTest {
    private fun configuredDuration(): Int {
        val engine = VoiceModule.provideContinuousAsr(mockk<AsrModelManager>(), mockk<ModelLoadGuard>())
        return engine.javaClass.getDeclaredField("preRollMs").apply { isAccessible = true }.getInt(engine)
    }

    @Test @Config(sdk = [29]) fun `Android 10 production provider enables fixed 400 ms`() {
        assertEquals(400, configuredDuration())
    }

    @Test @Config(sdk = [31, 34]) fun `Android 12 and 14 production providers also enable 400 ms pre-roll`() {
        assertEquals(400, configuredDuration())
    }

    @Test @Config(sdk = [32]) fun `cloud STT production provider enables 400 ms pre-roll on Android 12`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
            .edit()
            .putString(VoiceLanguage.PREF_KEY, VoiceLanguage.PL.code)
            .commit()
        val models = mockk<AsrModels> {
            every { runnableSpec(any()) } returns null
            every { vadManager() } returns mockk(relaxed = true)
        }
        val routed = VoiceModule.provideContinuousAsr(
            models,
            mockk<ModelLoadGuard>(),
            mockk<OpenRouterSttClient>(relaxed = true),
            voiceSettingsRepositoryOf(ctx),
        )
        // Trigger LanguageRoutedAsr engine resolution for the null-spec cloud branch.
        routed.requiresWarmBeforeListening()
        val engines = routed.javaClass.getDeclaredField("engines").apply { isAccessible = true }.get(routed) as Map<*, *>
        val cloudEngine = engines[null] as SherpaAsrEngine
        val preRollMs = cloudEngine.javaClass.getDeclaredField("preRollMs").apply { isAccessible = true }.getInt(cloudEngine)
        assertEquals(400, preRollMs)
    }
}
