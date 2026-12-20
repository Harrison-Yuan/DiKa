package com.dika.voice.models

import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Where a model archive is fetched from, in the order the app should try.
 *
 * Every archive lives on a GitHub release, which is slow from a Chinese network; the domestic
 * mirrors below serve the same bytes and the origin stays last so a mirror outage costs one retry.
 */
object ModelSources {
    private const val GITHUB = "https://github.com/"

    /** Project-owned MinIO bucket served over a domestic CDN; flat layout keeps the asset name. */
    private const val COSVAST = "https://img.cosvast.com/models/"

    private val COSVAST_ASSETS = setOf(
        "sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2",
        "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
        "silero_vad.onnx",
        "vits-icefall-zh-aishell3.tar.bz2",
    )

    /** Prefixes that stream any GitHub release asset while keeping the asset path intact. */
    private val GITHUB_PROXIES = listOf("https://gh-proxy.com/", "https://ghproxy.net/")

    /** ModelScope repositories that publish an upstream archive under its own name. */
    private val MODELSCOPE_ASSETS = mapOf(
        "sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2" to
            "https://www.modelscope.cn/models/ZhaoChaoqun/sherpa-onnx-asr-models/resolve/master",
    )

    /** Candidate URLs for [url], domestic first, [url] itself always last. */
    fun candidates(url: String): List<String> {
        val name = url.substringBefore('#').substringAfterLast('/')
        val mirrors = buildList {
            if (name in COSVAST_ASSETS) add(COSVAST + name)
            MODELSCOPE_ASSETS[name]?.let { add("$it/$name") }
            if (url.startsWith(GITHUB)) GITHUB_PROXIES.forEach { add(it + url) }
        }
        return (mirrors + url).distinct()
    }
}

/** One model blob to fetch: where it comes from and what a correct copy looks like. */
data class ModelSource(
    val url: String,
    val sha256: String?,
)

/**
 * Streams a model archive into [dest] through [ModelSources.candidates], verifying what arrived.
 * A mirror that serves an error page, a truncated body or a re-packed file moves on to the next
 * source instead of being accepted.
 */
suspend fun fetchModelArchive(
    http: OkHttpClient,
    source: ModelSource,
    dest: File,
    onProgress: (Int) -> Unit,
) {
    val downloadHttp = http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()
    var failure: Throwable? = null
    for (candidate in ModelSources.candidates(source.url)) {
        dest.delete()
        try {
            val advertised = stream(downloadHttp, candidate, dest, onProgress)
            requireFile(dest)
            if (advertised >= 0L) {
                check(dest.length() == advertised) {
                    "body cut off after ${dest.length()} of $advertised bytes from $candidate"
                }
            }
            if (source.sha256 != null) {
                val actual = ModelManifest.sha256(dest)
                check(actual.equals(source.sha256, ignoreCase = true)) { "SHA-256 mismatch from $candidate" }
            }
            return
        } catch (ce: CancellationException) {
            dest.delete()
            throw ce
        } catch (
            @Suppress("TooGenericExceptionCaught") // any mirror failure is retryable: HTTP error,
            // TLS reset, truncated body or re-packed file all just mean "try the next source".
            t: Throwable
        ) {
            failure = t
        }
    }
    dest.delete()
    throw failure ?: error("no source served ${source.url}")
}

private suspend fun stream(http: OkHttpClient, url: String, dest: File, onProgress: (Int) -> Unit): Long {
    http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
        if (!resp.isSuccessful) error("HTTP ${resp.code}")
        val body = resp.body ?: error("empty response body")
        val total = body.contentLength()
        body.byteStream().use { input -> pump(input, dest, total, onProgress) }
        return total
    }
}

/** Streams [input] into [dest] and fsyncs it before returning (head unit power-off safety). */
private suspend fun pump(input: InputStream, dest: File, total: Long, onProgress: (Int) -> Unit) {
    dest.outputStream().use { out ->
        val buf = ByteArray(64 * 1024)
        var read = 0L
        while (true) {
            coroutineContext.ensureActive()
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            read += n
            if (total > 0) onProgress(((read * 100) / total).toInt())
        }
        out.fd.sync()
    }
}

private fun requireFile(dest: File) {
    check(dest.isFile && dest.length() > 0L) { "downloaded archive is empty" }
}
