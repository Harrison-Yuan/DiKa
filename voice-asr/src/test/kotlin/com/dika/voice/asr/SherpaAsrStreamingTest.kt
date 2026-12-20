package com.dika.voice.asr

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.ContinuousAsrEvent
import com.dika.voice.asr.SherpaAsrEngine

class SherpaAsrStreamingTest {

    private class FakeVad : VadHandle {
        var frame = 0
        private var pending: FloatArray? = null

        override fun acceptWaveform(samples: FloatArray) {
            frame++
            // 5 speech frames (500 ms), then the 6th frame ends speech and yields the segment.
            if (frame == 6) pending = samples
        }

        override fun isSpeechDetected() = frame in 1..5
        override fun empty() = pending == null
        override fun front() = pending!!
        override fun pop() { pending = null }
        override fun close() = Unit
    }

    private class ScriptedRecognizer(private val texts: List<String>) : RecognizerHandle {
        val decodedSamples = mutableListOf<FloatArray>()
        private var call = 0
        override fun decode(samples: FloatArray): String {
            decodedSamples += samples
            return texts.getOrElse(call++) { texts.last() }
        }
        override fun close() = Unit
    }

    private fun manager() = mockk<AsrModelManager> { every { isReady() } returns true }

    @Test fun `partial decode emits growing transcripts while speech is in progress`() = runTest {
        val recognizer = ScriptedRecognizer(listOf("открой", "открой окно", "открой окно"))
        val engine = SherpaAsrEngine(
            modelManager = manager(),
            recognizerFactory = { recognizer },
            vadFactory = { FakeVad() },
            partialDecodeMs = 200,
        )
        val events = engine.transcribe(List(6) { ShortArray(1600) }.asFlow()).toList()

        val partials = events.filterIsInstance<ContinuousAsrEvent.PartialTranscript>().map { it.text }
        assertEquals(listOf("открой", "открой окно"), partials)
        assertEquals(listOf("открой окно"), events.filterIsInstance<ContinuousAsrEvent.Utterance>().map { it.text })
        // Partial decodes see the accumulated 200 ms and 400 ms buffers; the final segment is the VAD slice.
        assertEquals(3200, recognizer.decodedSamples[0].size)
        assertEquals(6400, recognizer.decodedSamples[1].size)
        assertEquals(1600, recognizer.decodedSamples[2].size)
    }

    @Test fun `unchanged partial text is not emitted twice`() = runTest {
        val recognizer = ScriptedRecognizer(listOf("открой", "открой", "открой окно"))
        val engine = SherpaAsrEngine(
            modelManager = manager(),
            recognizerFactory = { recognizer },
            vadFactory = { FakeVad() },
            partialDecodeMs = 200,
        )
        val events = engine.transcribe(List(6) { ShortArray(1600) }.asFlow()).toList()

        assertEquals(listOf("открой"), events.filterIsInstance<ContinuousAsrEvent.PartialTranscript>().map { it.text })
        assertEquals(listOf("открой окно"), events.filterIsInstance<ContinuousAsrEvent.Utterance>().map { it.text })
    }

    @Test fun `partials are disabled by default and in cloud mode`() = runTest {
        val offlineRecognizer = ScriptedRecognizer(listOf("привет"))
        val offline = SherpaAsrEngine(manager(), { offlineRecognizer }, { FakeVad() })
        val offlineEvents = offline.transcribe(List(6) { ShortArray(1600) }.asFlow()).toList()
        assertTrue(offlineEvents.none { it is ContinuousAsrEvent.PartialTranscript })
        assertEquals(1, offlineRecognizer.decodedSamples.size)

        var cloudCalls = 0
        val cloud = SherpaAsrEngine(
            modelManager = mockk<AsrModelManager>(relaxed = true) { every { isVadReady() } returns true },
            recognizerFactory = { error("cloud mode must not build a recognizer") },
            vadFactory = { FakeVad() },
            cloudDecode = { cloudCalls++; Result.success("привет") },
            partialDecodeMs = 200,
        )
        val cloudEvents = cloud.transcribe(List(6) { ShortArray(1600) }.asFlow()).toList()
        assertTrue(cloudEvents.none { it is ContinuousAsrEvent.PartialTranscript })
        assertEquals(1, cloudCalls)
    }
}
