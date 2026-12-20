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
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.asr.AsrModels
import com.dika.voice.asr.downloadRecognitionFor
import com.dika.voice.asr.recognitionReadyFor

class AsrModelSelectionTest {

    private fun modelsWith(target: AsrModelManager, upgrade: AsrModelManager) = AsrModels { spec ->
        if (spec == AsrModelSpec.SENSEVOICE_ZH) upgrade else target
    }

    @Test
    fun `english checks the running model only and downloads the bilingual paraformer`() = runTest {
        val small = mockk<AsrModelManager>(relaxed = true)
        val sense = mockk<AsrModelManager>(relaxed = true)
        every { small.isReady() } returnsMany listOf(false, true)
        coEvery { small.download(any()) } returns Result.success(Unit)
        val models = modelsWith(small, sense)

        assertFalse(recognitionReadyFor(VoiceLanguage.EN, models))
        assertTrue(recognitionReadyFor(VoiceLanguage.EN, models))
        // The upgrade archive is probed first (once per check), but the download still targets the default.
        verify(exactly = 2) { sense.isReady() }
        verify(exactly = 0) { sense.isVadReady() }

        val result = downloadRecognitionFor(VoiceLanguage.EN, models) { _: AsrModelManager.Phase, _: Int -> }

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { small.download(any()) }
        coVerify(exactly = 0) { sense.download(any()) }
        coVerify(exactly = 0) { small.downloadVad(any()) }
    }

    @Test
    fun `chinese checks the running model only and downloads the bilingual paraformer`() = runTest {
        val small = mockk<AsrModelManager>(relaxed = true)
        val sense = mockk<AsrModelManager>(relaxed = true)
        coEvery { small.download(any()) } returns Result.success(Unit)
        val models = modelsWith(small, sense)

        every { small.isReady() } returns false
        assertFalse(recognitionReadyFor(VoiceLanguage.ZH, models))

        every { small.isReady() } returns true
        assertTrue(recognitionReadyFor(VoiceLanguage.ZH, models))

        val result = downloadRecognitionFor(VoiceLanguage.ZH, models) { _: AsrModelManager.Phase, _: Int -> }

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { small.download(any()) }
        coVerify(exactly = 0) { sense.download(any()) }
        coVerify(exactly = 0) { small.downloadVad(any()) }
    }

    @Test
    fun `cloud-only language checks vad readiness and downloads vad only`() = runTest {
        val sense = mockk<AsrModelManager>(relaxed = true)
        val vad = mockk<AsrModelManager>(relaxed = true)
        every { vad.isVadReady() } returnsMany listOf(false, true)
        coEvery { vad.downloadVad(any()) } returns Result.success(Unit)
        // The VAD owner is the manager of the default archive.
        val models = AsrModels { spec -> if (spec == AsrModelSpec.SENSEVOICE_ZH) sense else vad }

        assertFalse(recognitionReadyFor(VoiceLanguage.PL, models))
        assertTrue(recognitionReadyFor(VoiceLanguage.PL, models))
        verify(exactly = 0) { sense.isReady() }
        verify(exactly = 0) { vad.isReady() }

        val result = downloadRecognitionFor(VoiceLanguage.PL, models) { _: AsrModelManager.Phase, _: Int -> }

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { vad.downloadVad(any()) }
        coVerify(exactly = 0) { vad.download(any()) }
        coVerify(exactly = 0) { sense.download(any()) }
    }
}
