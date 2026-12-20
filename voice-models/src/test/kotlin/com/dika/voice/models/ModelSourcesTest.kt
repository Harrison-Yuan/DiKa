package com.dika.voice.models

import com.dika.voice.models.ModelSource
import com.dika.voice.models.ModelSources
import com.dika.voice.models.fetchModelArchive
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The mirror table and the loop that walks it.
 *
 * Order is the whole feature: a Chinese head unit reaches its own bucket, an academic CDN or
 * ModelScope in seconds and the GitHub origin in hours, so the mirrors must go first and the origin
 * must survive as the last resort. What is pinned here is that order and the rule that a source
 * which serves the wrong bytes is abandoned rather than accepted.
 */
class ModelSourcesTest {

    @get:Rule val tmp = TemporaryFolder()

    private val vad =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"

    private val paraformer =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2"

    private val bucket = "https://img.cosvast.com/models/"

    /** Answers request *n* with `bodies[min(n, last)]`; null stands for a dead mirror (HTTP 502). */
    private fun client(urls: MutableList<String>, bodies: List<ByteArray?>): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                val body = bodies[urls.size.coerceAtMost(bodies.lastIndex)]
                urls += chain.request().url.toString()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (body == null) 502 else 200)
                    .message("stub")
                    .body((body ?: ByteArray(0)).toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()

    @Test fun `a github asset is offered on the bucket and the proxies before the origin`() {
        assertEquals(
            listOf(bucket + "silero_vad.onnx", "https://gh-proxy.com/$vad", "https://ghproxy.net/$vad", vad),
            ModelSources.candidates(vad),
        )
    }

    @Test fun `an archive with a ModelScope copy is offered there after the bucket and the origin stays last`() {
        val candidates = ModelSources.candidates(paraformer)
        assertEquals(bucket + "sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2", candidates.first())
        assertEquals(
            "https://www.modelscope.cn/models/ZhaoChaoqun/sherpa-onnx-asr-models/resolve/master/" +
                "sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2",
            candidates[1],
        )
        assertEquals(paraformer, candidates.last())
        assertEquals(candidates, candidates.distinct())
    }

    /** A TTS archive is reached the same way as an ASR one: the bucket is flat and keyed by name. */
    @Test fun `a mirrored tts archive is served from the bucket before anything else`() {
        val aishell3 =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-icefall-zh-aishell3.tar.bz2"
        val candidates = ModelSources.candidates(aishell3)
        assertEquals(bucket + "vits-icefall-zh-aishell3.tar.bz2", candidates.first())
        assertEquals(aishell3, candidates.last())
    }

    /** An object nobody uploaded must not stall the download on a 404: the mirror table only ever
     *  lists what the bucket holds, so the public mirrors stay in front of the origin as before. */
    @Test fun `an asset the bucket does not hold is not sent there`() {
        val notUploaded =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/" +
                "vits-icefall-zh-baker.tar.bz2"
        val candidates = ModelSources.candidates(notUploaded)
        assertFalse(candidates.any { it.startsWith(bucket) })
        assertEquals(notUploaded, candidates.last())
    }

    /** The app's update feed and cloud endpoints are not GitHub release assets and must not be proxied. */
    @Test fun `a url that is not a github release asset gets no mirror`() {
        assertEquals(listOf("https://example.test/gigaam-v4.tar.bz2"), ModelSources.candidates("https://example.test/gigaam-v4.tar.bz2"))
    }

    @Test fun `a dead mirror hands off to the next source until the origin serves it`() = runBlocking {
        val urls = mutableListOf<String>()
        val bytes = "model-archive-bytes".toByteArray()
        val dest = tmp.newFile("archive.tar.bz2")
        val source = ModelSource(vad, ModelManifest.sha256(tmp.newFile("pin").apply { writeBytes(bytes) }))

        fetchModelArchive(client(urls, listOf(null, null, null, bytes)), source, dest) { }

        assertEquals(4, urls.size)
        assertEquals(vad, urls.last())
        assertContentEquals(bytes, dest)
    }

    /** A mirror that answers with an error page is a wrong-bytes answer, not a success. */
    @Test fun `a mirror serving the wrong bytes is abandoned, not published`() = runBlocking {
        val urls = mutableListOf<String>()
        val good = "real-silero-vad".toByteArray()
        val pin = ModelManifest.sha256(tmp.newFile("pin2").apply { writeBytes(good) })
        val dest = tmp.newFile("vad.onnx")
        val source = ModelSource(vad, pin)

        fetchModelArchive(client(urls, listOf("error page".toByteArray(), good)), source, dest) { }

        assertEquals(2, urls.size)
        assertContentEquals(good, dest)
    }

    @Test fun `every source failing leaves no half file behind`() = runBlocking {
        val urls = mutableListOf<String>()
        val dest = tmp.newFile("nothing.tar.bz2")

        val failure = runCatching { fetchModelArchive(client(urls, listOf(null)), ModelSource(vad, null), dest) { } }

        assertTrue(failure.isFailure)
        assertEquals(ModelSources.candidates(vad).size, urls.size)
        assertFalse(dest.exists())
    }

    /** Unpinned assets have no hash to lean on, so the declared length is the only integrity signal. */
    @Test fun `a body shorter than the server declared is rejected`() = runBlocking {
        val served = ByteArray(1024)
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body(
                        object : ResponseBody() {
                            override fun contentType() = "application/octet-stream".toMediaType()
                            override fun contentLength() = 4096L
                            override fun source() = served.inputStream().source().buffer()
                        },
                    )
                    .build()
            }
            .build()
        val dest = tmp.newFile("cut-off.tar.bz2")

        val failure = runCatching { fetchModelArchive(http, ModelSource(vad, null), dest) { } }

        assertTrue(failure.isFailure)
        assertFalse(dest.exists())
    }

    private fun assertContentEquals(expected: ByteArray, file: File) {
        assertTrue(file.isFile)
        assertTrue(expected.contentEquals(file.readBytes()))
    }
}
