package com.dika.voice.tts.online

import com.dika.voice.core.AudioChunk
import com.dika.voice.core.VoiceGender
import com.dika.voice.core.VoiceLanguage
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException

class EdgeTtsBackendTest {

    private lateinit var server: MockWebServer

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun wsUrl() = server.url("/edge/v1").toString().replaceFirst("http", "ws")

    private fun audioFrame(payload: ByteArray, path: String = "audio"): ByteArray {
        val headers = "X-Control-Header:x\r\nPath:$path\r\nContent-Type:audio/mpeg\r\n"
        val headerBytes = headers.toByteArray()
        val out = ByteArray(2 + headerBytes.size + payload.size)
        out[0] = (headerBytes.size shr 8).toByte()
        out[1] = (headerBytes.size and 0xFF).toByte()
        headerBytes.copyInto(out, 2)
        payload.copyInto(out, 2 + headerBytes.size)
        return out
    }

    private fun upgradeListener(
        received: MutableList<String>,
        audio: ByteArray = byteArrayOf(1, 2, 3, 4),
        sendAudio: Boolean = true,
    ) = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            received.add(text)
            if (text.contains("Path:ssml")) {
                if (sendAudio) webSocket.send(audioFrame(audio).toByteString())
                webSocket.send("X-Timestamp:x\r\nPath:turn.end\r\n\r\n")
            }
        }
    }

    @Test
    fun `synthesize sends the edge protocol and decodes the mp3 frames`() = runTest {
        val received = mutableListOf<String>()
        server.enqueue(MockResponse().withWebSocketUpgrade(upgradeListener(received)))
        val decoded = mutableListOf<ByteArray>()
        val backend = EdgeTtsBackend(
            http = OkHttpClient(),
            language = { VoiceLanguage.ZH },
            clockSeconds = { 1_700_000_000L },
            wssUrl = wsUrl(),
            decodeMp3 = {
                decoded.add(it)
                AudioChunk(floatArrayOf(0.5f), 24_000)
            },
        )

        val chunk = backend.synthesize("你好", VoiceGender.FEMALE)

        assertEquals(24_000, chunk.sampleRate)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), decoded.single())
        val request = server.takeRequest()
        val url = request.requestUrl!!
        assertEquals("6A5AA1D4EAFF4E9FB37E23D68491D6F4", url.queryParameter("TrustedClientToken"))
        assertEquals("2-143.0.3650.75", url.queryParameter("Sec-MS-GEC-Version"))
        assertEquals(
            "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
            url.queryParameter("Sec-MS-GEC"),
        )
        assertNotNull(url.queryParameter("ConnectionId"))
        assertNotNull(request.getHeader("Cookie"))
        assertEquals("chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold", request.getHeader("Origin"))

        assertEquals(2, received.size)
        assertTrue(received[0].contains("Path:speech.config"))
        assertTrue(received[0].contains("audio-24khz-48kbitrate-mono-mp3"))
        assertTrue(received[1].contains("Path:ssml"))
        assertTrue(received[1].contains("zh-CN-XiaoxiaoNeural"))
        assertTrue(received[1].contains("你好"))
    }

    @Test
    fun `male voice and xml escaping follow the gender and text`() = runTest {
        val received = mutableListOf<String>()
        server.enqueue(MockResponse().withWebSocketUpgrade(upgradeListener(received)))
        val backend = EdgeTtsBackend(
            http = OkHttpClient(),
            language = { VoiceLanguage.RU },
            clockSeconds = { 1_700_000_000L },
            wssUrl = wsUrl(),
            decodeMp3 = { AudioChunk(floatArrayOf(0.1f), 24_000) },
        )

        backend.synthesize("a < b & c", VoiceGender.MALE)

        val ssml = received.single { it.contains("Path:ssml") }
        assertTrue(ssml.contains("ru-RU-DmitryNeural"))
        assertTrue(ssml.contains("a &lt; b &amp; c"))
    }

    @Test
    fun `configured is true without any key`() = runTest {
        val backend = EdgeTtsBackend(http = OkHttpClient())
        assertTrue(backend.configured())
    }

    @Test
    fun `voice identity carries the language voice and output format`() = runTest {
        var language = VoiceLanguage.ZH
        val backend = EdgeTtsBackend(http = OkHttpClient(), language = { language })
        assertEquals("edge|zh-CN-XiaoxiaoNeural|mp3-24k", backend.voiceIdentity(VoiceGender.FEMALE))
        language = VoiceLanguage.EN
        assertEquals("edge|en-US-GuyNeural|mp3-24k", backend.voiceIdentity(VoiceGender.MALE))
    }

    @Test
    fun `a turn ending without audio is a failure`() = runTest {
        val received = mutableListOf<String>()
        server.enqueue(MockResponse().withWebSocketUpgrade(upgradeListener(received, sendAudio = false)))
        val backend = EdgeTtsBackend(
            http = OkHttpClient(),
            language = { VoiceLanguage.ZH },
            wssUrl = wsUrl(),
            decodeMp3 = { throw AssertionError("must not decode empty audio") },
        )
        try {
            backend.synthesize("你好", VoiceGender.FEMALE)
            fail("expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("no audio"))
        }
    }

    @Test
    fun `turn end and frame parsing helpers ignore metadata`() {
        assertTrue(EdgeTtsBackend.isTurnEnd("X-Timestamp:x\r\nPath:turn.end\r\n\r\n"))
        assertFalse(EdgeTtsBackend.isTurnEnd("X-Timestamp:x\r\nPath:audio.metadata\r\n\r\n{}"))
        assertNull(EdgeTtsBackend.parseAudioFrame(audioFrame(byteArrayOf(9), path = "audio.metadata")))
        assertArrayEquals(byteArrayOf(9, 8), EdgeTtsBackend.parseAudioFrame(audioFrame(byteArrayOf(9, 8))))
        assertNull(EdgeTtsBackend.parseAudioFrame(byteArrayOf(1)))
        assertNull(EdgeTtsBackend.parseAudioFrame(byteArrayOf(0, 50, 1)))
    }
}
