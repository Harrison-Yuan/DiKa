package com.dika.voice.asr

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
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

class ModelRoutedAsrTest {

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
    fun `routes calls to the runnable engine and caches it across calls`() = runTest {
        var currentSpec = AsrModelSpec.PARAFORMER_ZH_SMALL
        val engines = mutableMapOf<AsrModelSpec, RecordingAsr>()
        val router = ModelRoutedAsr({ currentSpec }) { spec ->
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
        val small = engines.getValue(AsrModelSpec.PARAFORMER_ZH_SMALL)
        assertEquals(1, small.isReadyCalls)
        assertEquals(1, small.isWarmCalls)
        assertEquals(1, small.warmUpCalls)
        assertEquals(1, small.transcribeCalls)

        assertEquals(listOf(ContinuousAsrEvent.Utterance("from-paraformer-zh-small")), exercise())
        assertEquals(2, small.isReadyCalls)
        assertEquals(2, small.isWarmCalls)
        assertEquals(2, small.warmUpCalls)
        assertEquals(2, small.transcribeCalls)
    }

    @Test
    fun `caches engines per spec and releases the previous engine once on upgrade`() = runTest {
        var currentSpec = AsrModelSpec.PARAFORMER_ZH_SMALL
        val factoryCounts = mutableMapOf<AsrModelSpec, Int>()
        val engines = mutableMapOf<AsrModelSpec, RecordingAsr>()
        val router = ModelRoutedAsr({ currentSpec }) { spec ->
            factoryCounts[spec] = (factoryCounts[spec] ?: 0) + 1
            engines.getOrPut(spec) { RecordingAsr() }
        }

        router.warmUp()
        router.transcribe(flowOf(ShortArray(160))).toList()
        val small = engines.getValue(AsrModelSpec.PARAFORMER_ZH_SMALL)
        assertEquals(1, factoryCounts[AsrModelSpec.PARAFORMER_ZH_SMALL])
        assertEquals(0, small.releaseCalls)

        // SenseVoice arrives: releases the Paraformer engine once and creates the SenseVoice engine once.
        currentSpec = AsrModelSpec.SENSEVOICE_ZH
        router.warmUp()
        assertEquals(1, small.releaseCalls)

        router.transcribe(flowOf(ShortArray(160))).toList()
        router.isReady()
        val sense = engines.getValue(AsrModelSpec.SENSEVOICE_ZH)
        assertEquals(1, factoryCounts[AsrModelSpec.SENSEVOICE_ZH])
        assertEquals(1, small.releaseCalls)
        assertEquals(0, sense.releaseCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `does not release the active engine while its transcribe flow is still collecting`() = runTest {
        var currentSpec = AsrModelSpec.PARAFORMER_ZH_SMALL
        val started = CompletableDeferred<Unit>()
        val smallEngine = object : ContinuousAsr {
            var releaseCalls = 0
            override fun isReady(): Boolean = true
            override fun transcribe(pcm: Flow<ShortArray>): Flow<ContinuousAsrEvent> = flow {
                started.complete(Unit)
                pcm.collect { }
            }
            override fun release() {
                releaseCalls++
            }
        }
        val senseEngine = RecordingAsr()
        val router = ModelRoutedAsr({ currentSpec }) { spec ->
            when (spec) {
                AsrModelSpec.PARAFORMER_ZH_SMALL -> smallEngine
                AsrModelSpec.SENSEVOICE_ZH -> senseEngine
                else -> error("unexpected spec $spec")
            }
        }

        val pcm = Channel<ShortArray>(Channel.UNLIMITED)
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            router.transcribe(pcm.receiveAsFlow()).toList()
        }
        started.await()

        currentSpec = AsrModelSpec.SENSEVOICE_ZH
        router.warmUp()

        assertEquals(0, smallEngine.releaseCalls)
        assertEquals(0, senseEngine.releaseCalls)

        pcm.close()
        collectJob.join()

        assertEquals(1, smallEngine.releaseCalls)
        assertEquals(0, senseEngine.releaseCalls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `upgrade arriving mid-session keeps the session alive and switches the next session`() = runTest {
        var currentSpec: AsrModelSpec = AsrModelSpec.PARAFORMER_ZH_SMALL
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
        val router = ModelRoutedAsr({ currentSpec }) { spec ->
            when (spec) {
                AsrModelSpec.PARAFORMER_ZH_SMALL -> smallEngine
                AsrModelSpec.SENSEVOICE_ZH -> senseEngine
                else -> error("unexpected spec $spec")
            }
        }

        val pcm = Channel<ShortArray>(Channel.UNLIMITED)
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            router.transcribe(pcm.receiveAsFlow()).toList()
        }
        smallSubscribed.await()

        pcm.send(shortArrayOf(1))
        pcm.send(shortArrayOf(2))
        assertEquals(2, receivedFrames.size)

        // SenseVoice finishes downloading mid-session: the open Paraformer session must keep
        // receiving frames until pcm ends.
        currentSpec = AsrModelSpec.SENSEVOICE_ZH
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
}
