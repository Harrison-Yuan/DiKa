package com.dika.voice.tts.online

import com.dika.voice.tts.TtsEngine
import com.dika.voice.tts.VendorVoiceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.BlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 已导入的外部语音包作为回复语音时的路由：它替 sherpa 离线内核出声，失败整段回落到离线内核，
 * 而一个在线源被选中时它必须完全让路。
 */
class TtsRouterVendorTest {

    private class Delegate : TtsEngine {
        val speakCalls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val pcm: MutableList<Pair<FloatArray, Int>> = Collections.synchronizedList(mutableListOf())
        val enqueued: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var stopCalls = 0
        @Volatile var ready = true

        override fun isReady() = ready
        override fun speak(text: String): Boolean { speakCalls += text; return true }
        override fun stop() { stopCalls++ }
        override val speaking: StateFlow<Boolean> = MutableStateFlow(false)
        override fun playPcm(samples: FloatArray, sampleRate: Int): Boolean {
            pcm += samples to sampleRate
            return true
        }

        override fun playPcmStream(chunks: BlockingQueue<FloatArray>, sampleRate: Int): Boolean {
            var chunk = chunks.poll(2, TimeUnit.SECONDS)
            while (chunk != null && chunk.isNotEmpty()) chunk = chunks.poll(2, TimeUnit.SECONDS)
            return true
        }

        override fun startQueue(): TtsEngine.SpeechQueue = object : TtsEngine.SpeechQueue {
            override fun enqueue(text: String): Boolean { enqueued += text; return true }
            override fun finish() = Unit
            override suspend fun awaitPlayed() = Unit
        }
    }

    private class Source(
        var owned: Boolean = true,
        var rate: Int = 24_000,
        var result: Result<FloatArray> = Result.success(floatArrayOf(1f, 2f, 3f)),
    ) : VendorVoiceSource {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var cancels = 0

        override fun owns(voiceId: String) = owned
        override fun sampleRate(voiceId: String) = rate
        override suspend fun synthesize(voiceId: String, text: String): FloatArray {
            calls += text
            return result.getOrThrow()
        }

        override fun cancel() { cancels++ }
    }

    /** A configured online source answers, so the imported voice must not be consulted at all. */
    private class Cloud(override val id: String = "edge") : OnlineTtsBackend {
        override suspend fun configured() = true
        override suspend fun voiceIdentity(gender: com.dika.voice.core.VoiceGender) = "edge|m"
        override suspend fun synthesize(text: String, gender: com.dika.voice.core.VoiceGender) =
            com.dika.voice.core.AudioChunk(floatArrayOf(9f), 24_000)
    }

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun awaitIdle(scope: CoroutineScope) = runBlocking {
        withTimeout(5_000) { scope.coroutineContext.job.children.toList().joinAll() }
    }

    private fun router(
        delegate: TtsEngine,
        scope: CoroutineScope,
        vendor: VendorVoiceSource?,
        voiceId: String = "multitts-vcstts-xiaotuantuan",
        source: String = TtsRouter.OFFLINE,
        failures: MutableList<Boolean> = Collections.synchronizedList(mutableListOf()),
    ) = TtsRouter(
        delegate = delegate,
        backends = listOf(Cloud()),
        selectedSource = { source },
        scope = scope,
        vendorVoice = { vendor },
        selectedVoiceId = { voiceId },
        onVendorFailure = { spokenOffline -> failures += spokenOffline },
    )

    @Test
    fun `an imported voice speaks through the vendor kernel at its own rate`() {
        val delegate = Delegate()
        val scope = testScope()
        val vendor = Source()
        assertTrue(router(delegate, scope, vendor).speak("你好"))
        awaitIdle(scope)
        assertEquals(listOf("你好"), vendor.calls.toList())
        assertEquals(1, delegate.pcm.size)
        assertEquals(24_000, delegate.pcm[0].second)
        assertTrue("the sherpa voice must stay silent", delegate.speakCalls.isEmpty())
    }

    @Test
    fun `a failed vendor synthesis falls back to the local voice and is reported once`() {
        val delegate = Delegate()
        val scope = testScope()
        val reported = Collections.synchronizedList(mutableListOf<Boolean>())
        val vendor = Source(result = Result.failure(IOException("empty")))
        router(delegate, scope, vendor, failures = reported).speak("你好")
        awaitIdle(scope)
        assertEquals(listOf("你好"), delegate.speakCalls.toList())
        assertEquals(listOf(true), reported)
    }

    @Test
    fun `a synthesis that returns no samples is a failure, not silence`() {
        val delegate = Delegate()
        val scope = testScope()
        val vendor = Source(result = Result.success(FloatArray(0)))
        router(delegate, scope, vendor).speak("你好")
        awaitIdle(scope)
        assertTrue("empty audio must never be played", delegate.pcm.isEmpty())
        assertEquals(listOf("你好"), delegate.speakCalls.toList())
    }

    @Test
    fun `an online source keeps precedence over the imported voice`() {
        val delegate = Delegate()
        val scope = testScope()
        val vendor = Source()
        router(delegate, scope, vendor, source = "edge").speak("你好")
        awaitIdle(scope)
        assertTrue("the imported voice must not be synthesized while Edge answers", vendor.calls.isEmpty())
    }

    @Test
    fun `a voice the pack does not own stays on the sherpa path`() {
        val delegate = Delegate()
        val scope = testScope()
        val vendor = Source(owned = false)
        router(delegate, scope, vendor).speak("你好")
        awaitIdle(scope)
        assertTrue(vendor.calls.isEmpty())
        assertEquals(listOf("你好"), delegate.speakCalls.toList())
    }

    @Test
    fun `isReady answers for the imported voice even with no local model`() {
        val delegate = Delegate().apply { ready = false }
        assertTrue(router(delegate, testScope(), Source()).isReady())
        assertFalse(router(delegate, testScope(), null).isReady())
    }

    @Test
    fun `stop cancels the blocking vendor call`() {
        val delegate = Delegate()
        val vendor = Source()
        router(delegate, testScope(), vendor).stop()
        assertEquals(1, vendor.cancels)
        assertEquals(1, delegate.stopCalls)
    }

    @Test
    fun `a queued reply hands the rest of itself to the local voice after one failed sentence`() {
        val delegate = Delegate()
        val scope = testScope()
        val vendor = Source(result = Result.failure(IOException("empty")))
        val reported = Collections.synchronizedList(mutableListOf<Boolean>())
        val queue = checkNotNull(router(delegate, scope, vendor, failures = reported).startQueue())
        listOf("第一句", "第二句", "第三句").forEach { queue.enqueue(it) }
        queue.finish()
        runBlocking { withTimeout(10_000) { queue.awaitPlayed() } }
        awaitIdle(scope)
        assertEquals("only the first sentence asks the SDK", listOf("第一句"), vendor.calls.toList())
        // 失败的那一句本身也补读：司机听到的是完整回答，只是换了音色。
        assertEquals(listOf("第一句", "第二句", "第三句"), delegate.enqueued.toList())
        assertEquals(listOf(true), reported)
    }
}
