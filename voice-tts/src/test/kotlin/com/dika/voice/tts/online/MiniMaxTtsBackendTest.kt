package com.dika.voice.tts.online

import android.util.Log

import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import com.dika.voice.core.VoiceGender

class MiniMaxTtsBackendTest {

    private lateinit var official: MockWebServer
    private var apiKeyValue: String = "mm-test-key"
    private lateinit var backend: MiniMaxTtsBackend

    @Before fun setUp() {
        apiKeyValue = "mm-test-key"
        official = MockWebServer(); official.start()
        backend = MiniMaxTtsBackend(
            http = OkHttpClient(),
            apiKey = { apiKeyValue },
            officialBaseUrl = official.url("/").toString().trimEnd('/'),
        )
    }

    @After fun tearDown() {
        official.shutdown()
    }

    private fun stubSettings(key: String = "mm-test-key") {
        apiKeyValue = key
    }

    /** Two PCM16LE samples (1000, -1000) -- the headerless payload MiniMax's official transport hex-encodes. */
    private fun minimalPcm(): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(1000).putShort(-1000).array()

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun officialSuccessBody(audioHex: String = hex(minimalPcm())) = JSONObject().apply {
        put("data", JSONObject().put("audio", audioHex))
        put("base_resp", JSONObject().apply { put("status_code", 0); put("status_msg", "success") })
    }.toString()

    // --- configured() ---

    @Test
    fun `configured is true when the MiniMax key is set`() = runTest {
        apiKeyValue = "mm-key"
        assertTrue(backend.configured())
    }

    @Test
    fun `configured is false when the MiniMax key is blank`() = runTest {
        apiKeyValue = ""
        assertFalse(backend.configured())
    }

    // --- official transport ---

    @Test
    fun `official transport posts model, voice and pcm audio_setting to t2a_v2, decodes hex pcm`() = runTest {
        stubSettings()
        official.enqueue(MockResponse().setBody(officialSuccessBody()))

        val pcm = backend.synthesize("привет", VoiceGender.MALE)

        val req = official.takeRequest()
        assertEquals("/v1/t2a_v2", req.path)
        assertEquals("Bearer mm-test-key", req.getHeader("Authorization"))
        val sent = JSONObject(req.body.readUtf8())
        assertEquals("speech-2.8-turbo", sent.getString("model"))
        assertEquals("привет", sent.getString("text"))
        assertEquals("Russian_ReliableMan", sent.getJSONObject("voice_setting").getString("voice_id"))
        val audioSetting = sent.getJSONObject("audio_setting")
        assertEquals("pcm", audioSetting.getString("format"))
        assertEquals(24_000, audioSetting.getInt("sample_rate"))
        assertEquals(1, audioSetting.getInt("channel"))

        assertEquals(24_000, pcm.sampleRate)
        assertEquals(2, pcm.samples.size)
    }

    @Test
    fun `official transport sends language_boost for the active assistant language`() = runTest {
        stubSettings()
        var language = com.dika.voice.core.VoiceLanguage.RU
        val b = MiniMaxTtsBackend(
            http = OkHttpClient(),
            apiKey = { apiKeyValue },
            language = { language },
            officialBaseUrl = official.url("/").toString().trimEnd('/'),
        )
        official.enqueue(MockResponse().setBody(officialSuccessBody()))
        official.enqueue(MockResponse().setBody(officialSuccessBody()))
        official.enqueue(MockResponse().setBody(officialSuccessBody()))

        b.synthesize("Заряд 80 процентов", VoiceGender.MALE)
        language = com.dika.voice.core.VoiceLanguage.DE
        b.synthesize("Akku bei 80 Prozent", VoiceGender.MALE)
        language = com.dika.voice.core.VoiceLanguage.KK
        b.synthesize("Батарея заряды", VoiceGender.MALE)

        assertEquals("Russian", JSONObject(official.takeRequest().body.readUtf8()).getString("language_boost"))
        assertEquals("German", JSONObject(official.takeRequest().body.readUtf8()).getString("language_boost"))
        assertFalse(JSONObject(official.takeRequest().body.readUtf8()).has("language_boost"))
    }

    @Test
    fun `languageBoost maps every assistant language`() {
        assertEquals("Chinese", MiniMaxTtsBackend.languageBoost(com.dika.voice.core.VoiceLanguage.ZH))
        assertEquals("English", MiniMaxTtsBackend.languageBoost(com.dika.voice.core.VoiceLanguage.EN))
        assertEquals("Ukrainian", MiniMaxTtsBackend.languageBoost(com.dika.voice.core.VoiceLanguage.UK))
        assertEquals("Arabic", MiniMaxTtsBackend.languageBoost(com.dika.voice.core.VoiceLanguage.AR))
        assertEquals(null, MiniMaxTtsBackend.languageBoost(com.dika.voice.core.VoiceLanguage.UZ))
    }

    @Test
    fun `official transport uses the female voice for FEMALE gender`() = runTest {
        stubSettings()
        official.enqueue(MockResponse().setBody(officialSuccessBody()))
        backend.synthesize("привет", VoiceGender.FEMALE)
        val sent = JSONObject(official.takeRequest().body.readUtf8())
        assertEquals("Russian_BrightHeroine", sent.getJSONObject("voice_setting").getString("voice_id"))
    }

    @Test
    fun `official transport throws with status_msg when status_code is non-zero`() = runTest {
        stubSettings()
        val body = JSONObject().apply {
            put("base_resp", JSONObject().apply {
                put("status_code", 1002)
                put("status_msg", "rate limited")
            })
        }
        official.enqueue(MockResponse().setBody(body.toString()))
        try {
            backend.synthesize("привет", VoiceGender.MALE)
            fail("expected synthesize to throw")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("rate limited"))
        }
    }

    @Test
    fun `official transport throws IOException when audio hex has odd length`() = runTest {
        stubSettings()
        official.enqueue(MockResponse().setBody(officialSuccessBody(audioHex = "abc")))
        try {
            backend.synthesize("привет", VoiceGender.MALE)
            fail("expected synthesize to throw")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("odd length"))
        }
    }

    @Test
    fun `official transport throws IOException when audio hex contains non-hex characters`() = runTest {
        stubSettings()
        official.enqueue(MockResponse().setBody(officialSuccessBody(audioHex = "zzzz")))
        try {
            backend.synthesize("привет", VoiceGender.MALE)
            fail("expected synthesize to throw")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("invalid character"))
        }
    }

    // --- official streaming (SSE) ---

    private fun pcm16(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            .apply { values.forEach { putShort(it.toShort()) } }.array()

    private fun sseEvent(audioHex: String, status: Int = 1, statusCode: Int = 0, statusMsg: String = "") =
        "data: " + JSONObject().apply {
            put("data", JSONObject().put("audio", audioHex).put("status", status))
            put("base_resp", JSONObject().put("status_code", statusCode).put("status_msg", statusMsg))
        } + "\n\n"

    private fun sse(vararg events: String) =
        MockResponse().setHeader("Content-Type", "text/event-stream").setBody(events.joinToString(""))

    private suspend fun collectStream(text: String = "привет"): List<FloatArray> {
        val chunks = mutableListOf<FloatArray>()
        backend.synthesizeStream(text, VoiceGender.MALE) { chunks += it }
        return chunks
    }

    @Test
    fun `stream request carries stream, exclude_aggregated_audio and language_boost`() = runTest {
        stubSettings()
        official.enqueue(sse(sseEvent(hex(pcm16(1000))), sseEvent("", status = 2)))

        collectStream("Заряд 80 процентов")

        val req = official.takeRequest()
        assertEquals("/v1/t2a_v2", req.path)
        assertEquals("Bearer mm-test-key", req.getHeader("Authorization"))
        val sent = JSONObject(req.body.readUtf8())
        assertTrue(sent.getBoolean("stream"))
        assertTrue(sent.getJSONObject("stream_options").getBoolean("exclude_aggregated_audio"))
        assertEquals("Russian", sent.getString("language_boost"))
        assertEquals("speech-2.8-turbo", sent.getString("model"))
        assertEquals("pcm", sent.getJSONObject("audio_setting").getString("format"))
    }

    @Test
    fun `stream delivers decoded chunks in order and never the final aggregated audio`() = runTest {
        stubSettings()
        official.enqueue(
            sse(
                sseEvent(hex(pcm16(1000, -1000))),
                sseEvent(hex(pcm16(2000))),
                sseEvent(hex(pcm16(1000, -1000, 2000)), status = 2), // whole sentence again
            ),
        )

        val chunks = collectStream()

        assertEquals(2, chunks.size)
        assertArrayEquals(floatArrayOf(1000 / 32_768f, -1000 / 32_768f), chunks[0], 0f)
        assertArrayEquals(floatArrayOf(2000 / 32_768f), chunks[1], 0f)
    }

    @Test
    fun `stream carries an odd trailing byte over so a split sample decodes intact`() = runTest {
        stubSettings()
        val bytes = pcm16(1000, -1000, 3000)
        official.enqueue(
            sse(
                sseEvent(hex(bytes.copyOfRange(0, 3))),
                sseEvent(hex(bytes.copyOfRange(3, 6))),
                sseEvent("", status = 2),
            ),
        )

        val samples = collectStream().flatMap { it.toList() }

        assertEquals(listOf(1000 / 32_768f, -1000 / 32_768f, 3000 / 32_768f), samples)
    }

    @Test
    fun `stream throws on a base_resp error event`() = runTest {
        stubSettings()
        official.enqueue(sse(sseEvent("", statusCode = 1002, statusMsg = "rate limited")))
        try {
            collectStream()
            fail("expected synthesizeStream to throw")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("rate limited"))
        }
    }

    @Test
    fun `stream throws on a plain JSON error body`() = runTest {
        stubSettings()
        val body = JSONObject().put(
            "base_resp",
            JSONObject().put("status_code", 1004).put("status_msg", "authorization failed"),
        )
        official.enqueue(MockResponse().setBody(body.toString()))
        try {
            collectStream()
            fail("expected synthesizeStream to throw")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("authorization failed"))
        }
    }

    @Test
    fun `stream throws when it ends without a single chunk`() = runTest {
        stubSettings()
        official.enqueue(sse(sseEvent(hex(pcm16(1000, 2000)), status = 2)))
        try {
            collectStream()
            fail("expected synthesizeStream to throw")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("without audio"))
        }
    }

    @Test
    fun `stream closed after audio without a status 2 event is a failure`() = runTest {
        stubSettings()
        official.enqueue(sse(sseEvent(hex(pcm16(1000, -1000)))))
        val chunks = mutableListOf<FloatArray>()
        try {
            backend.synthesizeStream("привет", VoiceGender.MALE) { chunks += it }
            fail("expected synthesizeStream to throw")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("before synthesis completed"))
        }
        assertEquals(1, chunks.size) // the audio that did arrive was still delivered
    }

    @Test
    fun `an odd trailing byte at the end is dropped with a warning and the sentence still succeeds`() = runTest {
        stubSettings()
        val bytes = pcm16(1000, -1000)
        official.enqueue(sse(sseEvent(hex(bytes + byteArrayOf(0x11))), sseEvent("", status = 2)))
        mockkStatic(Log::class)
        try {
            every { Log.w(any(), any<String>()) } returns 0
            val samples = collectStream().flatMap { it.toList() }
            assertEquals(listOf(1000 / 32_768f, -1000 / 32_768f), samples)
            verify { Log.w(any(), match<String> { it.contains("unpaired PCM byte") }) }
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `a cancellation landing before the watcher is dispatched still cancels the blocking call`() {
        stubSettings()
        // The job is cancelled while synthesizeStream is already inside its IO block, before the
        // watcher is launched; the server never answers, so only call.cancel() can unblock execute().
        official.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val slowBackend = MiniMaxTtsBackend(
            http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(),
            apiKey = {
                currentCoroutineContext().job.cancel()
                "mm-test-key"
            },
            officialBaseUrl = official.url("/").toString().trimEnd('/'),
        )
        val finished = CountDownLatch(1)
        thread {
            runCatching { runBlocking { slowBackend.synthesizeStream("привет", VoiceGender.MALE) {} } }
            finished.countDown()
        }
        assertTrue("execute() stayed blocked after cancellation", finished.await(10, TimeUnit.SECONDS))
    }

    @Test
    fun `cancelling the whole-sentence synthesize after the request lands surfaces as a cancellation`() {
        stubSettings()
        // Unlike the streaming test above, the job is cancelled only once MockWebServer confirms
        // the request went out, so execute() is genuinely blocked on the watcher's normal path --
        // this is what actually happens on barge-in or a router timeout mid-call, and it's the
        // path that must surface as CancellationException, not a plain IOException.
        official.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val slowBackend = MiniMaxTtsBackend(
            http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(),
            apiKey = { apiKeyValue },
            officialBaseUrl = official.url("/").toString().trimEnd('/'),
        )
        val job = Job()
        val failure = AtomicReference<Throwable?>()
        val finished = CountDownLatch(1)
        CoroutineScope(Dispatchers.IO + job).launch {
            try {
                slowBackend.synthesize("привет", VoiceGender.MALE)
            } catch (e: Throwable) {
                failure.set(e)
            } finally {
                finished.countDown()
            }
        }
        assertNotNull("MockWebServer never received the request", official.takeRequest(5, TimeUnit.SECONDS))
        val start = System.nanoTime()
        job.cancel()
        assertTrue("execute() stayed blocked after cancellation", finished.await(5, TimeUnit.SECONDS))
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertTrue("cancellation took ${elapsedMs}ms, expected well under the 60s read timeout", elapsedMs < 5_000)
        assertTrue("expected CancellationException, got ${failure.get()}", failure.get() is CancellationException)
    }

    @Test
    fun `streamSampleRate is the fixed official pcm sample rate`() = runTest {
        stubSettings()
        assertEquals(24_000, backend.streamSampleRate())
    }
}
