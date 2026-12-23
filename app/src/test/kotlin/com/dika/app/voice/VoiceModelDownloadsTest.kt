package com.dika.app.voice

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.tts.TtsModelManager

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass") // one holder, many download, delete and migration sequences
class VoiceModelDownloadsTest {

    private fun TestScope.buildHolder(
        tts: TtsModelManager = mockk(relaxed = true),
        gigaAm: AsrModelManager = mockk(relaxed = true),
        continuousAsr: ContinuousAsr = mockk(relaxed = true),
        asrManager: (AsrModelSpec) -> AsrModelManager = { gigaAm },
    ): VoiceModelDownloads = VoiceModelDownloads(
        tts = tts,
        gigaAm = gigaAm,
        continuousAsr = continuousAsr,
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        asrManager = asrManager,
    )

    private fun TestScope.buildSenseHolder(
        tts: TtsModelManager = mockk(relaxed = true),
        senseManager: AsrModelManager = mockk(relaxed = true),
        smallManager: AsrModelManager = mockk(relaxed = true),
        continuousAsr: ContinuousAsr = mockk(relaxed = true),
    ): VoiceModelDownloads = buildHolder(
        tts = tts,
        gigaAm = smallManager,
        continuousAsr = continuousAsr,
        asrManager = { spec ->
            when (spec) {
                AsrModelSpec.SENSEVOICE_ZH -> senseManager
                AsrModelSpec.PARAFORMER_ZH_SMALL -> smallManager
                else -> mockk(relaxed = true)
            }
        },
    )

    @Test
    fun `downloadTts success marks voice ready and clears its progress`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        val female = TtsVoiceCatalog.byId("aishell3-16")
        coEvery { tts.download(female, any()) } returns Result.success(Unit)
        every { tts.isReady(female) } returns true

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.downloadTts("aishell3-16")
        advanceUntilIdle()

        val state = holder.state.value
        assertTrue("aishell3-16" in state.ttsReady)
        assertFalse("aishell3-16" in state.ttsProgress)
        assertFalse("aishell3-16" in state.ttsFailed)
    }

    @Test
    fun `downloadTts failure marks voice failed and not ready`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        coEvery { tts.download(any(), any()) } returns Result.failure(RuntimeException("boom"))
        every { tts.isReady(any()) } returns false

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.downloadTts("aishell3-32")
        advanceUntilIdle()

        val state = holder.state.value
        assertTrue("aishell3-32" in state.ttsFailed)
        assertFalse("aishell3-32" in state.ttsReady)
        assertFalse("aishell3-32" in state.ttsProgress)
    }

    @Test
    fun `downloadTts ignores re-entry for the same voice while in flight`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        val gate = CompletableDeferred<Unit>()
        coEvery { tts.download(any(), any()) } coAnswers {
            gate.await()
            Result.success(Unit)
        }
        every { tts.isReady(any()) } returns true

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.downloadTts("aishell3-32")
        advanceUntilIdle()
        holder.downloadTts("aishell3-32")
        advanceUntilIdle()

        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { tts.download(any(), any()) }
    }

    @Test
    fun `downloadTts marks sibling voice ready when they share a modelDirId`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        val male = TtsVoiceCatalog.byId("aishell3-32")
        coEvery { tts.download(male, any()) } returns Result.success(Unit)
        every { tts.isReady(male) } returns true

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.downloadTts("aishell3-32")
        advanceUntilIdle()

        assertTrue("aishell3-32" in holder.state.value.ttsReady)
        assertTrue("aishell3-16" in holder.state.value.ttsReady)
    }

    @Test
    fun `deleteTts during download cancels it, leaves idle state and deletes model dir once`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        val female = TtsVoiceCatalog.byId("aishell3-16")
        val gate = CompletableDeferred<Unit>()
        coEvery { tts.download(female, any()) } coAnswers {
            gate.await()
            Result.success(Unit)
        }
        every { tts.isReady(any()) } returns true

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.downloadTts("aishell3-16")
        advanceUntilIdle()
        assertTrue("aishell3-16" in holder.state.value.ttsProgress)

        holder.deleteTts("aishell3-16")
        advanceUntilIdle()

        assertFalse("aishell3-16" in holder.state.value.ttsProgress)
        assertFalse("aishell3-16" in holder.state.value.ttsReady)
        assertFalse("aishell3-16" in holder.state.value.ttsFailed)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse("aishell3-16" in holder.state.value.ttsProgress)
        assertFalse("aishell3-16" in holder.state.value.ttsReady)
        assertFalse("aishell3-16" in holder.state.value.ttsFailed)
        coVerify(exactly = 1) { tts.delete("vits-icefall-zh-aishell3") }
    }

    @Test
    fun `late tts progress callback after deleteTts is ignored`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        val gate = CompletableDeferred<Unit>()
        val progressSlot = slot<(Int) -> Unit>()
        coEvery { tts.download(any(), capture(progressSlot)) } coAnswers {
            gate.await()
            Result.success(Unit)
        }
        every { tts.isReady(any()) } returns true

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.downloadTts("aishell3-32")
        advanceUntilIdle()

        holder.deleteTts("aishell3-32")
        advanceUntilIdle()

        progressSlot.captured(55)
        assertFalse("aishell3-32" in holder.state.value.ttsProgress)

        gate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `refresh reads ttsReady and asrReady from managers`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        every { tts.isReady(any()) } returns false
        every { senseManager.isReady() } returns false

        val holder = buildSenseHolder(tts = tts, senseManager = senseManager)
        advanceUntilIdle()
        assertTrue(holder.state.value.asrReady.isEmpty())
        assertTrue(holder.state.value.ttsReady.isEmpty())

        every { senseManager.isReady() } returns true
        every { tts.isReady(TtsVoiceCatalog.byId("aishell3-16")) } returns true
        every { tts.isReady(TtsVoiceCatalog.byId("aishell3-32")) } returns true

        holder.refresh()
        advanceUntilIdle()

        assertEquals(setOf(AsrModelSpec.SENSEVOICE_ZH.id), holder.state.value.asrReady)
        assertEquals(setOf("aishell3-32", "aishell3-16"), holder.state.value.ttsReady)
    }

    @Test
    fun `refresh during downloads keeps their progress`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        val gate = CompletableDeferred<Unit>()
        every { tts.isReady(any()) } returns false
        every { senseManager.isReady() } returns false
        coEvery { tts.download(any(), any()) } coAnswers {
            gate.await()
            Result.success(Unit)
        }
        coEvery { senseManager.download(any()) } coAnswers {
            gate.await()
            Result.success(Unit)
        }

        val holder = buildSenseHolder(tts = tts, senseManager = senseManager)
        advanceUntilIdle()
        holder.downloadTts("aishell3-32")
        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        holder.refresh()
        advanceUntilIdle()

        assertTrue("aishell3-32" in holder.state.value.ttsProgress)
        assertTrue((holder.state.value.asrProgress[AsrModelSpec.SENSEVOICE_ZH.id] ?: -1) >= 0)
        gate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `downloadAsr success marks ready, resets progress and phase, clears failure and warms up asr`() = runTest {
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        val continuousAsr = mockk<ContinuousAsr>(relaxed = true)
        coEvery { senseManager.download(any()) } returns Result.success(Unit)
        every { senseManager.isReady() } returns true

        val holder = buildSenseHolder(senseManager = senseManager, continuousAsr = continuousAsr)
        advanceUntilIdle()

        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        val id = AsrModelSpec.SENSEVOICE_ZH.id
        val state = holder.state.value
        assertTrue(id in state.asrReady)
        assertFalse(id in state.asrProgress)
        assertNull(state.asrPhase[id])
        assertNull(state.asrFailure[id])
        verify(exactly = 1) { continuousAsr.warmUp() }
    }

    @Test
    fun `downloadAsr storage failure sets asrFailure and subsequent success clears it`() = runTest {
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        val mb = 1024L * 1024L
        val shortfall = AsrModelManager.InsufficientStorageException(
            requiredBytes = 500 * mb,
            availableBytes = 120 * mb,
        )
        coEvery { senseManager.download(any()) } returns Result.failure(shortfall)
        every { senseManager.isReady() } returns false

        val holder = buildSenseHolder(senseManager = senseManager)
        advanceUntilIdle()

        val id = AsrModelSpec.SENSEVOICE_ZH.id
        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        assertSame(shortfall, holder.state.value.asrFailure[id])
        assertFalse(id in holder.state.value.asrReady)
        assertFalse(id in holder.state.value.asrProgress)

        coEvery { senseManager.download(any()) } returns Result.success(Unit)
        every { senseManager.isReady() } returns true

        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        assertNull(holder.state.value.asrFailure[id])
        assertTrue(id in holder.state.value.asrReady)
    }

    @Test
    fun `downloadAsr ignores re-entry while in flight`() = runTest {
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        val gate = CompletableDeferred<Unit>()
        coEvery { senseManager.download(any()) } coAnswers {
            gate.await()
            Result.success(Unit)
        }
        every { senseManager.isReady() } returns true

        val holder = buildSenseHolder(senseManager = senseManager)
        advanceUntilIdle()

        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()
        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { senseManager.download(any()) }
    }

    @Test
    fun `deleteAsr during download cancels it, leaves idle state and deletes once`() = runTest {
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        val gate = CompletableDeferred<Unit>()
        coEvery { senseManager.download(any()) } coAnswers {
            gate.await()
            Result.success(Unit)
        }
        every { senseManager.isReady() } returns true

        val holder = buildSenseHolder(senseManager = senseManager)
        advanceUntilIdle()

        val id = AsrModelSpec.SENSEVOICE_ZH.id
        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        holder.deleteAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        val afterDelete = holder.state.value
        assertFalse(id in afterDelete.asrProgress)
        assertNull(afterDelete.asrPhase[id])
        assertFalse(id in afterDelete.asrReady)
        assertNull(afterDelete.asrFailure[id])

        gate.complete(Unit)
        advanceUntilIdle()

        val afterGate = holder.state.value
        assertFalse(id in afterGate.asrProgress)
        assertNull(afterGate.asrPhase[id])
        assertFalse(id in afterGate.asrReady)
        assertNull(afterGate.asrFailure[id])
        coVerify(exactly = 1) { senseManager.delete() }
    }

    @Test
    fun `late asr progress callback after deleteAsr is ignored`() = runTest {
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        val gate = CompletableDeferred<Unit>()
        val progressSlot = slot<(AsrModelManager.Phase, Int) -> Unit>()
        coEvery { senseManager.download(capture(progressSlot)) } coAnswers {
            gate.await()
            Result.success(Unit)
        }
        every { senseManager.isReady() } returns true

        val holder = buildSenseHolder(senseManager = senseManager)
        advanceUntilIdle()

        val id = AsrModelSpec.SENSEVOICE_ZH.id
        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        holder.deleteAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        progressSlot.captured(AsrModelManager.Phase.UNPACK, 55)

        assertFalse(id in holder.state.value.asrProgress)
        assertNull(holder.state.value.asrPhase[id])

        gate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `downloadAsr exposes reported phase and percent while in flight`() = runTest {
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        val gate = CompletableDeferred<Unit>()
        val progressSlot = slot<(AsrModelManager.Phase, Int) -> Unit>()
        coEvery { senseManager.download(capture(progressSlot)) } coAnswers {
            gate.await()
            Result.success(Unit)
        }
        every { senseManager.isReady() } returns true

        val holder = buildSenseHolder(senseManager = senseManager)
        advanceUntilIdle()

        val id = AsrModelSpec.SENSEVOICE_ZH.id
        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        progressSlot.captured(AsrModelManager.Phase.UNPACK, 94)
        assertEquals(94, holder.state.value.asrProgress[id])
        assertEquals(AsrModelManager.Phase.UNPACK, holder.state.value.asrPhase[id])

        gate.complete(Unit)
        advanceUntilIdle()

        assertNull(holder.state.value.asrPhase[id])
        assertFalse(id in holder.state.value.asrProgress)
    }

    @Test
    fun `F1 downloadTts for sibling voices sharing modelDirId calls manager once and tracks both`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        val male = TtsVoiceCatalog.byId("aishell3-32")
        val female = TtsVoiceCatalog.byId("aishell3-16")
        val gate = CompletableDeferred<Unit>()
        every { tts.isReady(any()) } returns false
        coEvery { tts.download(any(), any()) } coAnswers {
            gate.await()
            Result.success(Unit)
        }

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.downloadTts("aishell3-32")
        holder.downloadTts("aishell3-16")
        advanceUntilIdle()

        coVerify(exactly = 1) { tts.download(any(), any()) }
        assertTrue("aishell3-32" in holder.state.value.ttsProgress)
        assertTrue("aishell3-16" in holder.state.value.ttsProgress)

        every { tts.isReady(male) } returns true
        every { tts.isReady(female) } returns true
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue("aishell3-32" in holder.state.value.ttsReady)
        assertTrue("aishell3-16" in holder.state.value.ttsReady)
        assertFalse("aishell3-32" in holder.state.value.ttsProgress)
        assertFalse("aishell3-16" in holder.state.value.ttsProgress)
    }

    @Test
    fun `F2 deleteTts on sibling voice cancels shared download and leaves both not ready and idle`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        val gate = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean(false)
        every { tts.isReady(any()) } returns false
        coEvery { tts.download(any(), any()) } coAnswers {
            try {
                gate.await()
                Result.success(Unit)
            } catch (e: CancellationException) {
                cancelled.set(true)
                throw e
            }
        }

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.downloadTts("aishell3-32")
        advanceUntilIdle()

        holder.deleteTts("aishell3-16")
        advanceUntilIdle()

        assertTrue("Shared download should be cancelled when deleting sibling", cancelled.get())
        assertFalse("aishell3-32" in holder.state.value.ttsProgress)
        assertFalse("aishell3-16" in holder.state.value.ttsProgress)
        assertFalse("aishell3-32" in holder.state.value.ttsReady)
        assertFalse("aishell3-16" in holder.state.value.ttsReady)
    }

    /** One voice is on disk in an old archive revision; nothing else is downloaded. The update runs once
     *  per modelDirId, on the voice that leads the catalog for that directory -- not on every speaker
     *  that shares the archive. */
    private fun outdatedVoiceManager(): TtsModelManager = mockk<TtsModelManager>(relaxed = true).also { tts ->
        val outdated = TtsVoiceCatalog.ALL.first()
        every { tts.isReady(any()) } returns false
        every { tts.isOutdated(any()) } returns false
        every { tts.isReady(outdated) } returns true
        every { tts.isOutdated(outdated) } returns true
    }

    // The old voice keeps speaking while its new archive downloads: it stays ready the whole time, and so
    // does every other speaker of the same directory, since they share the download.
    @Test
    fun `updateOutdatedTts downloads an outdated archive once and keeps the voice ready meanwhile`() = runTest {
        val tts = outdatedVoiceManager()
        val outdated = TtsVoiceCatalog.ALL.first()
        val sibling = TtsVoiceCatalog.byId("aishell3-32").id
        val gate = CompletableDeferred<Result<Unit>>()
        coEvery { tts.download(outdated, any()) } coAnswers { gate.await() }

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.updateOutdatedTts()
        holder.updateOutdatedTts()   // a second session start while the first update still runs
        advanceUntilIdle()

        assertTrue(outdated.id in holder.state.value.ttsReady)
        assertTrue(outdated.id in holder.state.value.ttsProgress)

        gate.complete(Result.success(Unit))
        advanceUntilIdle()

        coVerify(exactly = 1) { tts.download(outdated, any()) }
        coVerify(exactly = 1) { tts.download(any(), any()) }
        val state = holder.state.value
        assertTrue(outdated.id in state.ttsReady)
        assertTrue(sibling in state.ttsReady)
        assertFalse(outdated.id in state.ttsProgress)
        assertFalse(outdated.id in state.ttsFailed)
    }

    // No network at session start must not paint a working voice red: it still speaks, and the
    // next session start tries again.
    @Test
    fun `failed update leaves the voice ready and not failed`() = runTest {
        val tts = outdatedVoiceManager()
        val outdated = TtsVoiceCatalog.ALL.first()
        coEvery { tts.download(outdated, any()) } returns Result.failure(RuntimeException("offline"))

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.updateOutdatedTts()
        advanceUntilIdle()

        val state = holder.state.value
        assertTrue(outdated.id in state.ttsReady)
        assertFalse(outdated.id in state.ttsFailed)
        assertFalse(outdated.id in state.ttsProgress)

        holder.updateOutdatedTts()
        advanceUntilIdle()
        coVerify(exactly = 2) { tts.download(outdated, any()) }
    }

    @Test
    fun `updateOutdatedTts leaves current and missing voices alone`() = runTest {
        val tts = mockk<TtsModelManager>(relaxed = true)
        every { tts.isOutdated(any()) } returns false
        every { tts.isReady(any()) } returns false
        every { tts.isReady(TtsVoiceCatalog.byId("aishell3-32")) } returns true

        val holder = buildHolder(tts = tts)
        advanceUntilIdle()

        holder.updateOutdatedTts()
        advanceUntilIdle()

        coVerify(exactly = 0) { tts.download(any(), any()) }
    }

    // --- Standalone VAD download and multi-spec ASR downloads ---

    @Test
    fun `downloadVad runs manager downloadVad and marks vadReady on success`() = runTest {
        val gigaAm = mockk<AsrModelManager>(relaxed = true)
        var vadReady = false
        every { gigaAm.isVadReady() } answers { vadReady }
        coEvery { gigaAm.downloadVad(any()) } coAnswers {
            vadReady = true
            Result.success(Unit)
        }

        val holder = buildHolder(gigaAm = gigaAm)
        advanceUntilIdle()
        assertFalse(holder.state.value.vadReady)

        holder.downloadVad()
        advanceUntilIdle()

        coVerify(exactly = 1) { gigaAm.downloadVad(any()) }
        assertTrue(holder.state.value.vadReady)
    }

    @Test
    fun `downloadAsr for English uses sense manager and reports gigaam-sense-ru-en in asrReady`() = runTest {
        val smallManager = mockk<AsrModelManager>(relaxed = true)
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        var senseReady = false
        every { senseManager.spec } returns AsrModelSpec.SENSEVOICE_ZH
        every { senseManager.isModelReady() } answers { senseReady }
        every { senseManager.isReady() } answers { senseReady }
        coEvery { senseManager.download(any()) } coAnswers {
            senseReady = true
            Result.success(Unit)
        }

        val holder = buildHolder(
            gigaAm = smallManager,
            asrManager = { spec ->
                when (spec) {
                    AsrModelSpec.SENSEVOICE_ZH -> senseManager
                    AsrModelSpec.PARAFORMER_ZH_SMALL -> smallManager
                    else -> mockk(relaxed = true)
                }
            },
        )
        advanceUntilIdle()
        assertFalse("sensevoice-zh" in holder.state.value.asrReady)

        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        coVerify(exactly = 1) { senseManager.download(any()) }
        coVerify(exactly = 0) { smallManager.download(any()) }
        assertTrue("sensevoice-zh" in holder.state.value.asrReady)
        assertFalse(AsrModelSpec.PARAFORMER_ZH_SMALL.id in holder.state.value.asrReady)
    }

    @Test
    fun `downloadVad refreshes asrReady for models already on disk`() = runTest {
        val smallManager = mockk<AsrModelManager>(relaxed = true)
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        var vadReady = false
        every { smallManager.spec } returns AsrModelSpec.PARAFORMER_ZH_SMALL
        every { senseManager.spec } returns AsrModelSpec.SENSEVOICE_ZH
        every { smallManager.isModelReady() } returns true
        every { senseManager.isModelReady() } returns true
        every { smallManager.isVadReady() } answers { vadReady }
        every { senseManager.isVadReady() } answers { vadReady }
        every { smallManager.isReady() } answers { vadReady }
        every { senseManager.isReady() } answers { vadReady }
        coEvery { smallManager.downloadVad(any()) } coAnswers {
            vadReady = true
            Result.success(Unit)
        }

        val holder = buildHolder(
            gigaAm = smallManager,
            asrManager = { spec ->
                when (spec) {
                    AsrModelSpec.SENSEVOICE_ZH -> senseManager
                    AsrModelSpec.PARAFORMER_ZH_SMALL -> smallManager
                    else -> mockk(relaxed = true)
                }
            },
        )
        advanceUntilIdle()
        assertTrue(holder.state.value.asrReady.isEmpty())

        holder.downloadVad()
        advanceUntilIdle()

        assertTrue(holder.state.value.vadReady)
        assertTrue(AsrModelSpec.PARAFORMER_ZH_SMALL.id in holder.state.value.asrReady)
        assertTrue(AsrModelSpec.SENSEVOICE_ZH.id in holder.state.value.asrReady)
    }

    @Test
    fun `downloadAsr for sense refreshes asrReady when small model was already on disk`() = runTest {
        val smallManager = mockk<AsrModelManager>(relaxed = true)
        val senseManager = mockk<AsrModelManager>(relaxed = true)
        var vadReady = false
        var senseModelReady = false
        every { smallManager.spec } returns AsrModelSpec.PARAFORMER_ZH_SMALL
        every { senseManager.spec } returns AsrModelSpec.SENSEVOICE_ZH
        every { smallManager.isModelReady() } returns true
        every { senseManager.isModelReady() } answers { senseModelReady }
        every { smallManager.isVadReady() } answers { vadReady }
        every { senseManager.isVadReady() } answers { vadReady }
        every { smallManager.isReady() } answers { vadReady }
        every { senseManager.isReady() } answers { senseModelReady && vadReady }
        coEvery { senseManager.download(any()) } coAnswers {
            senseModelReady = true
            vadReady = true
            Result.success(Unit)
        }

        val holder = buildHolder(
            gigaAm = smallManager,
            asrManager = { spec ->
                when (spec) {
                    AsrModelSpec.SENSEVOICE_ZH -> senseManager
                    AsrModelSpec.PARAFORMER_ZH_SMALL -> smallManager
                    else -> mockk(relaxed = true)
                }
            },
        )
        advanceUntilIdle()
        assertTrue(holder.state.value.asrReady.isEmpty())

        holder.downloadAsr(AsrModelSpec.SENSEVOICE_ZH)
        advanceUntilIdle()

        assertTrue(holder.state.value.vadReady)
        assertTrue(AsrModelSpec.PARAFORMER_ZH_SMALL.id in holder.state.value.asrReady)
        assertTrue(AsrModelSpec.SENSEVOICE_ZH.id in holder.state.value.asrReady)
    }
}
