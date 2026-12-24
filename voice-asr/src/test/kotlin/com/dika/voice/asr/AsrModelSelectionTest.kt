package com.dika.voice.asr

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrModelSelectionTest {

    private fun modelsWith(target: AsrModelManager, upgrade: AsrModelManager) = AsrModels { spec ->
        if (spec == AsrModelSpec.SENSEVOICE_ZH) upgrade else target
    }

    @Test
    fun `readiness checks the running model and download targets the default`() = runTest {
        val small = mockk<AsrModelManager>(relaxed = true)
        val sense = mockk<AsrModelManager>(relaxed = true)
        every { small.isReady() } returnsMany listOf(false, true)
        coEvery { small.download(any()) } returns Result.success(Unit)
        val models = modelsWith(small, sense)

        assertFalse(recognitionReadyFor(models))
        assertTrue(recognitionReadyFor(models))
        // The upgrade archive is probed first (once per check), but the download still targets the default.
        verify(exactly = 2) { sense.isReady() }
        verify(exactly = 0) { sense.isVadReady() }

        val result = downloadRecognitionFor(models) { _: AsrModelManager.Phase, _: Int -> }

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { small.download(any()) }
        coVerify(exactly = 0) { sense.download(any()) }
        coVerify(exactly = 0) { small.downloadVad(any()) }
    }
}
