package com.dika.voice.tts.online

import android.media.MediaCodec
import android.media.MediaFormat
import com.dika.voice.core.AudioChunk
import com.dika.voice.core.WavCodec
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Decodes MP3 into mono float PCM through the platform decoder, keeping the online backends
 * independent of any audio container library. Runs off the main thread (the backends synthesize on
 * Dispatchers.IO); never unit-tested on the JVM -- Android's MediaCodec is absent there, so tests
 * inject a decoding stub instead.
 *
 * [openStream] hands the same codec over as an incremental [Mp3Stream] for a backend whose MP3
 * arrives split across network events.
 */
internal object Mp3PcmDecoder {

    private const val SAMPLE_RATE = 24_000
    private const val TIMEOUT_US = 10_000L
    private const val MAX_IDLE_LOOPS = 500

    @Suppress("TooGenericExceptionCaught") // any codec failure must surface as a normal synthesis error
    fun decode(mp3: ByteArray): AudioChunk = try {
        val stream = openStream()
        try {
            val (samples, rate) = stream.decodeWhole(mp3)
            if (samples.isEmpty()) throw IOException("MP3 decode produced no audio")
            AudioChunk(samples, rate)
        } finally {
            stream.close()
        }
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        throw IOException("MP3 decode failed (${e.javaClass.simpleName}: ${e.message})", e)
    }

    fun openStream(): Mp3Stream = Session()

    /** MP3 frames are self-delimiting, so an arbitrary byte split between two feeds still decodes. */
    private class Session : Mp3Stream {
        private val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_MPEG)
        private val pcm = ByteArrayOutputStream()
        private val info = MediaCodec.BufferInfo()
        private var started = false
        private var inputDone = false
        private var outputDone = false
        private var carry = ByteArray(0)

        override var sampleRate: Int = SAMPLE_RATE
            private set

        override fun feed(mp3: ByteArray): FloatArray {
            start()
            check(!inputDone) { "MP3 stream already finished" }
            var pos = 0
            var idle = 0
            while (pos < mp3.size) {
                val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIndex < 0) {
                    // All input buffers are checked out: drain output to get one back instead of
                    // spinning. A drain that frees nothing forever is a stalled decoder.
                    if (++idle > MAX_IDLE_LOOPS) throw IOException("MP3 decode stalled")
                    drain()
                    continue
                }
                idle = 0
                val buffer = codec.getInputBuffer(inIndex)!!
                val chunk = minOf(buffer.capacity(), mp3.size - pos)
                buffer.put(mp3, pos, chunk)
                codec.queueInputBuffer(inIndex, 0, chunk, 0, 0)
                pos += chunk
                drain()
            }
            return emit(eos = false)
        }

        override fun finish(): FloatArray {
            start()
            var attempts = 0
            while (!inputDone && attempts++ <= MAX_IDLE_LOOPS) {
                val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIndex < 0) {
                    drain()
                    continue
                }
                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
            }
            check(inputDone) { "MP3 decode stalled at end of stream" }
            var idle = 0
            while (!outputDone) {
                val before = pcm.size()
                drain()
                if (pcm.size() == before && !outputDone && ++idle > MAX_IDLE_LOOPS) {
                    throw IOException("MP3 decode stalled")
                }
            }
            return emit(eos = true)
        }

        override fun close() {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }

        private fun start() {
            if (started) return
            codec.configure(
                MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_MPEG, SAMPLE_RATE, 1),
                null,
                null,
                0,
            )
            codec.start()
            started = true
        }

        private fun drain() {
            if (outputDone) return
            val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            when {
                outIndex >= 0 -> {
                    if (info.size > 0) {
                        val buffer = codec.getOutputBuffer(outIndex)!!
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size)
                        buffer.get(bytes)
                        pcm.write(bytes)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val outFormat = codec.outputFormat
                    if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                }
                else -> Unit // INFO_TRY_AGAIN_*: nothing out yet, the next feed or finish retries
            }
        }

        /** Hands over whole samples only; a byte straddling two drains waits in [carry]. */
        private fun emit(eos: Boolean): FloatArray {
            val all = carry + pcm.toByteArray()
            pcm.reset()
            val even = all.size - all.size % 2
            carry = if (eos) ByteArray(0) else all.copyOfRange(even, all.size)
            if (even == 0) return FloatArray(0)
            return WavCodec.decodePcm16(all.copyOf(even), sampleRate).samples
        }
    }
}
