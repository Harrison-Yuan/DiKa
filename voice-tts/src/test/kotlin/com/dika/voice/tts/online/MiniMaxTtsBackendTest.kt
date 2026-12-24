package com.dika.voice.tts.online

import android.util.Log

import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import com.dika.voice.core.VoiceGender

class MiniMaxTtsBackendTest {

    private lateinit var official: MockWebServer
    private var apiKeyValue: String = "mm-test-key"
    private val sessions = mutableListOf<StubMp3Stream>()
    private lateinit var backend: MiniMaxTtsBackend

    /** A stream whose every feed is a full byte-to-sample mapping, plus a controllable tail. */
    private class StubMp3Stream(
        private val decode: (ByteArray) -> FloatArray = { FloatArray(it.size) { 0.25f } },
        private val tail: FloatArray = FloatArray(0),
    ) : Mp3Stream {
        val fed = mutableListOf<ByteArray>()
        var closed = false
            private set
        var finished = false
            private set
        override var sampleRate: Int = 24_000
            private set
        private var tailGiven = false

        override fun feed(mp3: ByteArray): FloatArray {
            fed += mp3
            return decode(mp3)
        }

        override fun finish(): FloatArray {
            finished = true
            if (tailGiven) return FloatArray(0)
            tailGiven = true
            return tail
        }

        override fun close() {
            closed = true
        }
    }

    private fun newBackend(
        key: suspend () -> String = { apiKeyValue },
        language: () -> com.dika.voice.core.VoiceLanguage = { com.dika.voice.core.VoiceLanguage.RU },
        decode: (ByteArray) -> FloatArray = { FloatArray(it.size) { 0.25f } },
        tail: FloatArray = FloatArray(0),
        http: OkHttpClient = OkHttpClient(),
    ): MiniMaxTtsBackend = MiniMaxTtsBackend(
        http = http,
        apiKey = key,
        language = language,
        officialBaseUrl = official.url("/").toString().trimEnd('/'),
        openMp3 = { StubMp3Stream(decode, tail).also { sessions += it } },
    )

    @Before fun setUp() {
        apiKeyValue = "mm-test-key"
        sessions.clear()
        official = MockWebServer(); official.start()
        backend = newBackend()
    }

    @After fun tearDown() {
        official.shutdown()
    }

    private fun stubSettings(key: String = "mm-test-key") {
        apiKeyValue = key
    }

    /** Four bytes of payload -- MiniMax hex-encodes the `audio` field whatever the format. */
    private fun mp3Bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun officialSuccessBody(audioHex: String = hex(mp3Bytes(1, 2, 3, 4))) = JSONObject().apply {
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
    fun `official transport posts model, voice and mp3 audio_setting to t2a_v2, decodes the hex mp3`() = runTest {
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
        assertEquals("mp3", audioSetting.getString("format"))
        // bitrate is honoured for mp3 only, and is the lever that makes the payload small.
        assertEquals(64_000, audioSetting.getInt("bitrate"))
        assertEquals(24_000, audioSetting.getInt("sample_rate"))
        assertEquals(1, audioSetting.getInt("channel"))

        assertEquals(24_000, pcm.sampleRate)
        assertEquals(4, pcm.samples.size)
        assertArrayEquals(FloatArray(4) { 0.25f }, pcm.samples, 0f)
    }

    @Test
    fun `whole-sentence synthesis hands the mp3 payload to the caller for caching`() = runTest {
        stubSettings()
        val payload = mp3Bytes(9, 8, 7, 6, 5)
        official.enqueue(MockResponse().setBody(officialSuccessBody(hex(payload))))

        val phrase = backend.synthesizePhrase("привет", VoiceGender.MALE)

        assertNotNull(phrase.encoded)
        assertEquals(EncodedAudio.CODEC_MP3, phrase.encoded!!.codec)
        assertArrayEquals(payload, phrase.encoded!!.bytes)
        assertEquals(24_000, phrase.encoded!!.sampleRate)
        // The bytes are what gets persisted, so they must be the container, not the decoded audio.
        assertTrue(phrase.encoded!!.bytes.size < phrase.pcm.samples.size * 2)
    }

    @Test
    fun `voiceIdentity names the mp3 transport so a format change invalidates cached phrases`() = runTest {
        stubSettings()
        val male = backend.voiceIdentity(VoiceGender.MALE)
        val female = backend.voiceIdentity(VoiceGender.FEMALE)

        assertTrue(male, male.contains("mp3-64k"))
        assertFalse(male, male.contains("pcm"))
        assertTrue(female, female != male)
    }

    @Test
    fun `official transport sends language_boost for the active assistant language`() = runTest {
        stubSettings()
        var language = com.dika.voice.core.VoiceLanguage.RU
        val b = newBackend(language = { language })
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

    @Test
    fun `official transport throws when the decoder yields no audio`() = runTest {
        stubSettings()
        val quiet = newBackend(decode = { FloatArray(0) })
        official.enqueue(MockResponse().setBody(officialSuccessBody()))
        try {
            quiet.synthesize("привет", VoiceGender.MALE)
            fail("expected synthesize to throw")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("no audio"))
        }
    }

    // --- official streaming (SSE) ---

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
    fun `stream request carries stream, exclude_aggregated_audio, language_boost and mp3`() = runTest {
        stubSettings()
        official.enqueue(sse(sseEvent(hex(mp3Bytes(1, 2))), sseEvent("", status = 2)))

        collectStream("Заряд 80 процентов")

        val req = official.takeRequest()
        assertEquals("/v1/t2a_v2", req.path)
        assertEquals("Bearer mm-test-key", req.getHeader("Authorization"))
        val sent = JSONObject(req.body.readUtf8())
        assertTrue(sent.getBoolean("stream"))
        assertTrue(sent.getJSONObject("stream_options").getBoolean("exclude_aggregated_audio"))
        assertEquals("Russian", sent.getString("language_boost"))
        assertEquals("speech-2.8-turbo", sent.getString("model"))
        assertEquals("mp3", sent.getJSONObject("audio_setting").getString("format"))
    }

    @Test
    fun `stream delivers decoded chunks in order and never the final aggregated audio`() = runTest {
        stubSettings()
        official.enqueue(
            sse(
                sseEvent(hex(mp3Bytes(1, 2, 3, 4))),
                sseEvent(hex(mp3Bytes(5, 6))),
                sseEvent(hex(mp3Bytes(1, 2, 3, 4, 5, 6)), status = 2), // whole sentence again
            ),
        )

        val chunks = collectStream()

        assertEquals(2, chunks.size)
        assertArrayEquals(FloatArray(4) { 0.25f }, chunks[0], 0f)
        assertArrayEquals(FloatArray(2) { 0.25f }, chunks[1], 0f)
        assertEquals(2, sessions.single().fed.size) // the aggregated repeat was never fed
    }

    @Test
    fun `stream feeds raw mp3 bytes to one session so a frame split across events still decodes`() = runTest {
        stubSettings()
        val first = mp3Bytes(0xFF, 0xFB, 0x10)
        val second = mp3Bytes(0x00, 0x44, 0x9C)
        official.enqueue(sse(sseEvent(hex(first)), sseEvent(hex(second)), sseEvent("", status = 2)))

        collectStream()

        // No byte carry at this layer: the decoder session keeps the partial frame itself.
        assertEquals(listOf(first.toList(), second.toList()), sessions.single().fed.map { it.toList() })
        assertTrue(sessions.single().finished)
    }

    @Test
    fun `stream plays the samples the decoder holds back until end of stream`() = runTest {
        stubSettings()
        // A real MP3 decoder releases nothing for the first frame and everything at EOS; a stream
        // that stopped at the feeds would clip the tail off the sentence.
        val tailBackend = newBackend(decode = { FloatArray(0) }, tail = floatArrayOf(0.1f, 0.2f))
        official.enqueue(sse(sseEvent(hex(mp3Bytes(1, 2, 3, 4))), sseEvent("", status = 2)))

        val chunks = mutableListOf<FloatArray>()
        tailBackend.synthesizeStream("привет", VoiceGender.MALE) { chunks += it }

        assertEquals(1, chunks.size)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f), chunks[0], 0f)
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
        official.enqueue(sse(sseEvent(hex(mp3Bytes(1, 2, 3, 4)), status = 2)))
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
        official.enqueue(sse(sseEvent(hex(mp3Bytes(1, 2, 3, 4)))))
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
    fun `a failed stream still closes its decoder session`() = runTest {
        stubSettings()
        mockkStatic(Log::class)
        try {
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.w(any<String>(), any<Throwable>()) } returns 0
            official.enqueue(sse(sseEvent(hex(mp3Bytes(1, 2)))))
            runCatching { collectStream() }

            assertTrue("a leaked MediaCodec would pile up per failed sentence", sessions.single().closed)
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
        val slowBackend = newBackend(
            key = {
                currentCoroutineContext().job.cancel()
                "mm-test-key"
            },
            http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build(),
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
        val slowBackend = newBackend(http = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build())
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
    fun `streamSampleRate is the fixed official mp3 sample rate`() = runTest {
        stubSettings()
        assertEquals(24_000, backend.streamSampleRate())
    }
}
