package com.dika.voice.asr

import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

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
    fun `runnableSpec prefers SenseVoice once it is ready`() {
        assertEquals(
            AsrModelSpec.SENSEVOICE_ZH,
            modelsWith(senseReady = true, smallReady = false).runnableSpec(),
        )
        assertEquals(
            AsrModelSpec.SENSEVOICE_ZH,
            modelsWith(senseReady = true, smallReady = true).runnableSpec(),
        )
    }

    @Test
    fun `runnableSpec runs the small paraformer until SenseVoice arrives`() {
        assertEquals(
            AsrModelSpec.PARAFORMER_ZH_SMALL,
            modelsWith(senseReady = false, smallReady = true).runnableSpec(),
        )
        assertEquals(
            AsrModelSpec.PARAFORMER_ZH_SMALL,
            modelsWith(senseReady = false, smallReady = false).runnableSpec(),
        )
    }
}
