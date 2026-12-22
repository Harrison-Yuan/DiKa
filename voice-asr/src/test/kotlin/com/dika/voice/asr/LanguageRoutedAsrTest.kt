package com.dika.voice.asr

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.asr.ContinuousAsrEvent
import com.dika.voice.asr.LanguageRoutedAsr

class LanguageRoutedAsrTest {

    private class RecordingAsr(
        private val ready: Boolean = true,
        private val warm: Boolean = true,
        private val event: ContinuousAsrEvent? = null,
    ) : ContinuousAsr {
        var isReadyCalls = 0
        var isWarmCalls = 0
        var warmUpCalls = 0
        var transcribeCalls = 0
        var releaseCalls = 0

        override fun isReady(): Boolean {
            isReadyCalls++
            return ready
        }

        override fun isWarm(): Boolean {
            isWarmCalls++
            return warm
        }

        override fun warmUp() {
            warmUpCalls++
        }

        override fun transcribe(pcm: Flow<ShortArray>): Flow<ContinuousAsrEvent> {
            transcribeCalls++
            return if (event != null) flowOf(event) else flowOf()
        }

        override fun release() {
            releaseCalls++
        }
    }

    @Test
    fun `routes isReady, isWarm, warmUp and transcribe to engine for current language spec`() = runTest {
        var currentLanguage = VoiceLanguage.ZH
        val engines = mutableMapOf<AsrModelSpec, RecordingAsr>()
        val router = LanguageRoutedAsr({ currentLanguage }) { spec ->
            engines.getOrPut(spec) {
                RecordingAsr(event = ContinuousAsrEvent.Utterance("from-${spec.id}"))
            }
        }

        suspend fun exercise(): List<ContinuousAsrEvent> {
            assertTrue(router.isReady())
            assertTrue(router.isWarm())
            router.warmUp()
            return router.transcribe(flowOf(ShortArray(160))).toList()
        }

        assertEquals(listOf(ContinuousAsrEvent.Utterance("from-paraformer-zh-small")), exercise())
        val zhEn = engines.getValue(AsrModelSpec.PARAFORMER_ZH_SMALL)
        assertEquals(1, zhEn.isReadyCalls)
        assertEquals(1, zhEn.isWarmCalls)
        assertEquals(1, zhEn.warmUpCalls)
        assertEquals(1, zhEn.transcribeCalls)

        currentLanguage = VoiceLanguage.EN
        assertEquals(listOf(ContinuousAsrEvent.Utterance("from-paraformer-zh-small")), exercise())
        assertEquals(2, zhEn.isReadyCalls)
        assertEquals(2, zhEn.isWarmCalls)
        assertEquals(2, zhEn.warmUpCalls)
        assertEquals(2, zhEn.transcribeCalls)

        // Every language outside zh/en shares the one multilingual Whisper engine.
        listOf(VoiceLanguage.DE, VoiceLanguage.KK, VoiceLanguage.AR, VoiceLanguage.RU).forEachIndexed { idx, lang ->
            currentLanguage = lang
            assertEquals(listOf(ContinuousAsrEvent.Utterance("from-whisper-tiny")), exercise())
            val whisper = engines.getValue(AsrModelSpec.WHISPER_MULTILINGUAL)
            assertEquals(idx + 1, whisper.isReadyCalls)
            assertEquals(idx + 1, whisper.isWarmCalls)
            assertEquals(idx + 1, whisper.warmUpCalls)
            assertEquals(idx + 1, whisper.transcribeCalls)
        }
    }

    @Test
    fun `caches engines per spec and releases previous engine exactly once on language switch`() = runTest {
        var currentLanguage = VoiceLanguage.ZH
        val factoryCounts = mutableMapOf<AsrModelSpec, Int>()
        val engines = mutableMapOf<AsrModelSpec, RecordingAsr>()
        val router = LanguageRoutedAsr({ currentLanguage }) { spec ->
            factoryCounts[spec] = (factoryCounts[spec] ?: 0) + 1
            engines.getOrPut(spec) { RecordingAsr() }
        }

        // ZH and EN share the one bilingual archive.
        router.warmUp()
        router.transcribe(flowOf(ShortArray(160))).toList()
        val small = engines.getValue(AsrModelSpec.PARAFORMER_ZH_SMALL)
        assertEquals(1, factoryCounts[AsrModelSpec.PARAFORMER_ZH_SMALL])
        assertEquals(0, small.releaseCalls)

        currentLanguage = VoiceLanguage.EN
        router.warmUp()
        assertEquals(1, factoryCounts[AsrModelSpec.PARAFORMER_ZH_SMALL])
        assertEquals(0, small.releaseCalls)

        // Switch to PL (Whisper): releases the zh/en engine once and creates the Whisper engine once
        currentLanguage = VoiceLanguage.PL
        router.warmUp()
        assertEquals(1, small.releaseCalls)

        router.transcribe(flowOf(ShortArray(160))).toList()
        router.isReady()
        val whisper = engines.getValue(AsrModelSpec.WHISPER_MULTILINGUAL)
        assertEquals(1, factoryCounts[AsrModelSpec.WHISPER_MULTILINGUAL])
        assertEquals(1, small.releaseCalls)
        assertEquals(0, whisper.releaseCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `does not release active engine while transcribe flow is still collecting`() = runTest {
        var currentLanguage = VoiceLanguage.ZH
        val aStarted = CompletableDeferred<Unit>()
        val engineA = object : ContinuousAsr {
            var releaseCalls = 0
            override fun isReady(): Boolean = true
            override fun transcribe(pcm: Flow<ShortArray>): Flow<ContinuousAsrEvent> = flow {
                aStarted.complete(Unit)
                pcm.collect { }
            }
            override fun release() {
                releaseCalls++
            }
        }
        val engineB = RecordingAsr()
        val router = LanguageRoutedAsr({ currentLanguage }) { spec ->
            when (spec) {
                AsrModelSpec.PARAFORMER_ZH_SMALL -> engineA
                AsrModelSpec.WHISPER_MULTILINGUAL -> engineB
                else -> error("unexpected spec $spec")
            }
        }

        val pcm = Channel<ShortArray>(Channel.UNLIMITED)
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            router.transcribe(pcm.receiveAsFlow()).toList()
        }
        aStarted.await()

        currentLanguage = VoiceLanguage.PL
        router.warmUp()

        assertEquals(0, engineA.releaseCalls)
        assertEquals(0, engineB.releaseCalls)

        pcm.close()
        collectJob.join()

        assertEquals(1, engineA.releaseCalls)
        assertEquals(0, engineB.releaseCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `language switch stops forwarding frames to the previous session and completes returned flow`() = runTest {
        var currentLanguage = VoiceLanguage.PL
        val whisperSubscribed = CompletableDeferred<Unit>()
        val receivedFrames = mutableListOf<ShortArray>()
        val whisperEngine = object : ContinuousAsr {
            override fun isReady(): Boolean = true
            override fun transcribe(pcm: Flow<ShortArray>): Flow<ContinuousAsrEvent> = flow {
                whisperSubscribed.complete(Unit)
                pcm.collect { receivedFrames += it }
            }
        }
        val localEngine = RecordingAsr()
        val router = LanguageRoutedAsr({ currentLanguage }) { spec ->
            if (spec == AsrModelSpec.WHISPER_MULTILINGUAL) whisperEngine else localEngine
        }

        val pcm = MutableSharedFlow<ShortArray>(extraBufferCapacity = 8)
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            router.transcribe(pcm).toList()
        }
        whisperSubscribed.await()

        pcm.emit(shortArrayOf(1))
        pcm.emit(shortArrayOf(2))
        assertEquals(2, receivedFrames.size)

        currentLanguage = VoiceLanguage.ZH
        pcm.emit(shortArrayOf(3))
        pcm.emit(shortArrayOf(4))

        withTimeout(2_000L) { collectJob.join() }
        assertEquals(2, receivedFrames.size)
    }

    @Test
    fun `transcribe for ZH uses the target engine when runnable returns the target`() = runTest {
        val smallEngine = RecordingAsr(event = ContinuousAsrEvent.Utterance("from-small"))
        val senseEngine = RecordingAsr(event = ContinuousAsrEvent.Utterance("from-sense"))
        val router = LanguageRoutedAsr(
            language = { VoiceLanguage.ZH },
            runnable = { AsrModelSpec.PARAFORMER_ZH_SMALL },
            engineFor = { spec ->
                when (spec) {
                    AsrModelSpec.PARAFORMER_ZH_SMALL -> smallEngine
                    AsrModelSpec.SENSEVOICE_ZH -> senseEngine
                    else -> error("unexpected spec $spec")
                }
            },
        )

        val events = router.transcribe(flowOf(ShortArray(160))).toList()

        assertEquals(listOf(ContinuousAsrEvent.Utterance("from-small")), events)
        assertEquals(1, smallEngine.transcribeCalls)
        assertEquals(0, senseEngine.transcribeCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `mid-session runnable switch from the target to the upgrade keeps the session alive and releases the old one`() = runTest {
        var currentRunnable: AsrModelSpec = AsrModelSpec.PARAFORMER_ZH_SMALL
        val smallSubscribed = CompletableDeferred<Unit>()
        val receivedFrames = mutableListOf<ShortArray>()
        val smallEngine = object : ContinuousAsr {
            var releaseCalls = 0
            override fun isReady(): Boolean = true
            override fun transcribe(pcm: Flow<ShortArray>): Flow<ContinuousAsrEvent> = flow {
                smallSubscribed.complete(Unit)
                pcm.collect { receivedFrames += it }
            }
            override fun release() {
                releaseCalls++
            }
        }
        val senseEngine = RecordingAsr(event = ContinuousAsrEvent.Utterance("from-sense"))
        val router = LanguageRoutedAsr(
            language = { VoiceLanguage.ZH },
            runnable = { currentRunnable },
            engineFor = { spec ->
                when (spec) {
                    AsrModelSpec.PARAFORMER_ZH_SMALL -> smallEngine
                    AsrModelSpec.SENSEVOICE_ZH -> senseEngine
                    else -> error("unexpected spec $spec")
                }
            },
        )

        val pcm = Channel<ShortArray>(Channel.UNLIMITED)
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            router.transcribe(pcm.receiveAsFlow()).toList()
        }
        smallSubscribed.await()

        pcm.send(shortArrayOf(1))
        pcm.send(shortArrayOf(2))
        assertEquals(2, receivedFrames.size)

        // SenseVoice finishes downloading mid-session: the open small-paraformer session must keep
        // receiving frames until pcm ends.
        currentRunnable = AsrModelSpec.SENSEVOICE_ZH
        pcm.send(shortArrayOf(3))
        pcm.send(shortArrayOf(4))
        assertEquals(4, receivedFrames.size)
        assertTrue(collectJob.isActive)
        assertEquals(0, smallEngine.releaseCalls)

        pcm.close()
        withTimeout(2_000L) { collectJob.join() }

        val nextEvents = router.transcribe(flowOf(shortArrayOf(5))).toList()
        assertEquals(listOf(ContinuousAsrEvent.Utterance("from-sense")), nextEvents)
        assertEquals(1, senseEngine.transcribeCalls)
        assertEquals(1, smallEngine.releaseCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `language switch from a local model to another model still stops forwarding frames`() = runTest {
        var currentLanguage = VoiceLanguage.ZH
        val smallSubscribed = CompletableDeferred<Unit>()
        val receivedFrames = mutableListOf<ShortArray>()
        val smallEngine = object : ContinuousAsr {
            override fun isReady(): Boolean = true
            override fun transcribe(pcm: Flow<ShortArray>): Flow<ContinuousAsrEvent> = flow {
                smallSubscribed.complete(Unit)
                pcm.collect { receivedFrames += it }
            }
        }
        val whisperEngine = RecordingAsr()
        val router = LanguageRoutedAsr(
            language = { currentLanguage },
            runnable = { lang: VoiceLanguage ->
                if (lang == VoiceLanguage.ZH) AsrModelSpec.PARAFORMER_ZH_SMALL else AsrModelSpec.WHISPER_MULTILINGUAL
            },
            engineFor = { spec ->
                if (spec == AsrModelSpec.WHISPER_MULTILINGUAL) whisperEngine else smallEngine
            },
        )

        val pcm = MutableSharedFlow<ShortArray>(extraBufferCapacity = 8)
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            router.transcribe(pcm).toList()
        }
        smallSubscribed.await()

        pcm.emit(shortArrayOf(1))
        pcm.emit(shortArrayOf(2))
        assertEquals(2, receivedFrames.size)

        currentLanguage = VoiceLanguage.PL
        pcm.emit(shortArrayOf(3))
        pcm.emit(shortArrayOf(4))

        withTimeout(2_000L) { collectJob.join() }
        assertEquals(2, receivedFrames.size)
    }
}
