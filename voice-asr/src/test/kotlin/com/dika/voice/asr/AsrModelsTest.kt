package com.dika.voice.asr

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.asr.AsrModels

class AsrModelsTest {

    private fun modelsWith(senseReady: Boolean, smallReady: Boolean): AsrModels {
        val sense = mockk<AsrModelManager>(relaxed = true).also {
            every { it.isReady() } returns senseReady
        }
        val small = mockk<AsrModelManager>(relaxed = true).also {
            every { it.isReady() } returns smallReady
        }
        return AsrModels { spec -> if (spec == AsrModelSpec.SENSEVOICE_ZH) sense else small }
    }

    @Test
    fun `runnableSpec for ZH prefers SenseVoice once it is ready`() {
        assertEquals(
            AsrModelSpec.SENSEVOICE_ZH,
            modelsWith(senseReady = true, smallReady = false).runnableSpec(VoiceLanguage.ZH),
        )
        assertEquals(
            AsrModelSpec.SENSEVOICE_ZH,
            modelsWith(senseReady = true, smallReady = true).runnableSpec(VoiceLanguage.ZH),
        )
    }

    @Test
    fun `runnableSpec for ZH runs the small paraformer until SenseVoice arrives`() {
        assertEquals(
            AsrModelSpec.PARAFORMER_ZH_SMALL,
            modelsWith(senseReady = false, smallReady = true).runnableSpec(VoiceLanguage.ZH),
        )
        assertEquals(
            AsrModelSpec.PARAFORMER_ZH_SMALL,
            modelsWith(senseReady = false, smallReady = false).runnableSpec(VoiceLanguage.ZH),
        )
    }

    @Test
    fun `runnableSpec for EN uses the same bilingual two-tier as ZH`() {
        assertEquals(
            AsrModelSpec.SENSEVOICE_ZH,
            modelsWith(senseReady = true, smallReady = false).runnableSpec(VoiceLanguage.EN),
        )
        assertEquals(
            AsrModelSpec.PARAFORMER_ZH_SMALL,
            modelsWith(senseReady = false, smallReady = true).runnableSpec(VoiceLanguage.EN),
        )
        assertEquals(
            AsrModelSpec.PARAFORMER_ZH_SMALL,
            modelsWith(senseReady = false, smallReady = false).runnableSpec(VoiceLanguage.EN),
        )
    }

    @Test
    fun `runnableSpec uses the multilingual Whisper archive outside Chinese and English`() {
        val models = modelsWith(senseReady = true, smallReady = true)
        assertEquals(AsrModelSpec.WHISPER_MULTILINGUAL, models.runnableSpec(VoiceLanguage.PL))
        assertEquals(AsrModelSpec.WHISPER_MULTILINGUAL, models.runnableSpec(VoiceLanguage.DE))
        assertEquals(AsrModelSpec.WHISPER_MULTILINGUAL, models.runnableSpec(VoiceLanguage.RU))
    }
}
