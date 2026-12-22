package com.dika.app.di

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dika.voice.models.ModelLoadGuard
import com.dika.voice.asr.AsrModels
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.asr.SherpaAsrEngine
import com.dika.voice.core.VoiceLanguage
import com.dika.app.data.settings.voiceSettingsRepositoryOf
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(org.robolectric.RobolectricTestRunner::class)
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

    @Test @Config(sdk = [32]) fun `routed production provider enables 400 ms pre-roll for the active language engine`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
            .edit()
            .putString(VoiceLanguage.PREF_KEY, VoiceLanguage.PL.code)
            .commit()
        val manager = mockk<AsrModelManager>(relaxed = true)
        val models = mockk<AsrModels> {
            every { runnableSpec(any()) } returns AsrModelSpec.WHISPER_MULTILINGUAL
            every { manager(any()) } returns manager
        }
        val routed = VoiceModule.provideContinuousAsr(
            models,
            mockk<ModelLoadGuard>(relaxed = true),
            voiceSettingsRepositoryOf(ctx),
        )
        routed.requiresWarmBeforeListening()
        val engines = routed.javaClass.getDeclaredField("engines").apply { isAccessible = true }.get(routed) as Map<*, *>
        val whisperEngine = engines[AsrModelSpec.WHISPER_MULTILINGUAL] as SherpaAsrEngine
        val preRollMs = whisperEngine.javaClass.getDeclaredField("preRollMs").apply { isAccessible = true }.getInt(whisperEngine)
        assertEquals(400, preRollMs)
        @Suppress("UNCHECKED_CAST")
        val language = whisperEngine.javaClass.getDeclaredField("language").apply { isAccessible = true }.get(whisperEngine) as () -> String
        assertEquals("pl", language())
    }
}
