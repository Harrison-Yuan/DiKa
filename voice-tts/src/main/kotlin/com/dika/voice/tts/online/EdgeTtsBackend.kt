package com.dika.voice.tts.online

import com.dika.voice.core.AudioChunk
import com.dika.voice.core.VoiceGender
import com.dika.voice.core.VoiceLanguage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Microsoft Edge "Read Aloud" TTS: no API key, strong neural voices, spoken over an unofficial
 * WebSocket endpoint (`speech.platform.bing.com`). Isolated behind [OnlineTtsBackend]: failures
 * (endpoint change, rate limit, offline) just fall back to the local voice like MiniMax, and
 * nothing outside this file knows the protocol.
 *
 * The service only accepts MP3/WebM output (no raw PCM), so the reply is decoded to 24 kHz mono
 * float PCM before [TtsRouter] plays it through the same AudioTrack route.
 */
class EdgeTtsBackend(
    private val http: OkHttpClient,
    private val language: () -> VoiceLanguage = { VoiceLanguage.ZH },
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val wssUrl: String = DEFAULT_WSS_URL,
    private val decodeMp3: (ByteArray) -> AudioChunk = { Mp3PcmDecoder.decode(it) },
    private val prewarmHost: (String) -> Unit = {},
) : OnlineTtsBackend {

    override val id: String = OnlineVoiceCatalog.EDGE

    /** No key to configure: network errors surface per reply and fall back to the offline voice. */
    override suspend fun configured(): Boolean = true

    override suspend fun prewarm() {
        prewarmHost(PREWARM_HOST)
    }

    override suspend fun voiceIdentity(gender: VoiceGender): String? =
        EdgeTtsVoices.voiceFor(language(), gender)?.let { "edge|$it|mp3-24k" }

    override suspend fun synthesize(text: String, gender: VoiceGender): AudioChunk =
        synthesizePhrase(text, gender).pcm

    /** Edge replies with a complete MP3 body even though it arrives over many WebSocket frames, so
     *  the whole sentence can be persisted as ~8x fewer bytes than PCM and decoded on the next
     *  start instead of re-fetched. Edge never streams per chunk (no [streamSampleRate]), so this
     *  covers every phrase the router caches for it. */
    override suspend fun synthesizePhrase(text: String, gender: VoiceGender): SynthPhrase =
        withContext(Dispatchers.IO) {
            val voice = EdgeTtsVoices.voiceFor(language(), gender)
                ?: throw IOException("Edge TTS: unsupported language ${language().code}")
            val mp3 = synthesizeMp3(text, voice)
            val pcm = decodeMp3(mp3)
            SynthPhrase(pcm, EncodedAudio(EncodedAudio.CODEC_MP3, pcm.sampleRate, mp3))
        }

    private suspend fun synthesizeMp3(text: String, voice: String): ByteArray {
        val audio = ByteArrayOutputStream()
        val done = CompletableDeferred<ByteArray>()
        val request = Request.Builder()
            .url(synthUrl())
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("User-Agent", USER_AGENT)
            .header("Cookie", "muid=${randomHex(16).uppercase()};")
            .build()
        val socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                runCatching {
                    webSocket.send(speechConfigMessage())
                    webSocket.send(ssmlMessage(text, voice))
                }.onFailure {
                    done.completeExceptionally(IOException("Edge TTS: send failed", it))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (isTurnEnd(text)) {
                    synchronized(audio) { done.complete(audio.toByteArray()) }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val payload = parseAudioFrame(bytes.toByteArray()) ?: return
                synchronized(audio) { audio.write(payload) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                done.completeExceptionally(
                    IOException("Edge TTS: ${response?.code ?: "network"} ${t.message}", t),
                )
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                done.completeExceptionally(IOException("Edge TTS: closed $code $reason"))
            }
        })
        try {
            val mp3 = done.await()
            if (mp3.isEmpty()) throw IOException("Edge TTS: no audio received")
            return mp3
        } finally {
            socket.cancel()
        }
    }

    private fun synthUrl(): String {
        val sep = if (wssUrl.contains('?')) "&" else "?"
        return "$wssUrl${sep}TrustedClientToken=${EdgeTtsDrm.TRUSTED_CLIENT_TOKEN}" +
            "&ConnectionId=${randomHex(16)}" +
            "&Sec-MS-GEC=${EdgeTtsDrm.generateSecMsGec(clockSeconds())}" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"
    }

    private fun speechConfigMessage(): String =
        "X-Timestamp:${dateToEdgeString()}\r\n" +
            "Content-Type:application/json; charset=utf-8\r\n" +
            "Path:speech.config\r\n\r\n" +
            """{"context":{"synthesis":{"audio":{"metadataoptions":{""" +
            """"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},""" +
            """"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}""" + "\r\n"

    private fun ssmlMessage(text: String, voice: String): String =
        "X-RequestId:${randomHex(16)}\r\n" +
            "Content-Type:application/ssml+xml\r\n" +
            "X-Timestamp:${dateToEdgeString()}Z\r\n" +
            "Path:ssml\r\n\r\n" +
            "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
            "<voice name='$voice'><prosody pitch='+0Hz' rate='+0%' volume='+0%'>" +
            escapeXml(text) + "</prosody></voice></speak>"

    private fun dateToEdgeString(): String = synchronized(DATE_FORMAT) { DATE_FORMAT.format(Date()) }

    private fun randomHex(bytes: Int): String {
        val raw = ByteArray(bytes)
        java.security.SecureRandom().nextBytes(raw)
        return raw.joinToString("") { "%02x".format(it) }
    }

    private fun escapeXml(text: String): String = buildString(text.length + 16) {
        for (c in text) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> append(c)
            }
        }
    }

    companion object {
        private const val PREWARM_HOST = "https://speech.platform.bing.com"
        const val DEFAULT_WSS_URL =
            "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
        private val SEC_MS_GEC_VERSION = "2-${EdgeTtsDrm.CHROMIUM_FULL_VERSION}"
        private val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36" +
            " (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"
        private val DATE_FORMAT = SimpleDateFormat(
            "EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'",
            Locale.US,
        ).apply { timeZone = TimeZone.getTimeZone("UTC") }

        /** Header `Path:turn.end` means every audio frame for the request was sent. */
        internal fun isTurnEnd(text: String): Boolean {
            val headers = text.substringBefore("\r\n\r\n", text)
            return headers.lineSequence().any {
                it.trim().removePrefix("\uFEFF").equals("Path:turn.end", ignoreCase = true)
            }
        }

        /**
         * Binary frames are `[headerLength: uint16 big-endian][headers][payload]`; only frames whose
         * `Path` header is `audio` carry MP3 bytes. Anything else (metadata frames) is ignored.
         */
        internal fun parseAudioFrame(bytes: ByteArray): ByteArray? {
            if (bytes.size < 2) return null
            val headerLen = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
            if (headerLen + 2 > bytes.size) return null
            val headers = String(bytes, 2, headerLen, Charsets.UTF_8)
            val path = headers.lineSequence()
                .firstOrNull { it.startsWith("Path:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()
            if (!path.equals("audio", ignoreCase = true)) return null
            return bytes.copyOfRange(2 + headerLen, bytes.size)
        }
    }
}
