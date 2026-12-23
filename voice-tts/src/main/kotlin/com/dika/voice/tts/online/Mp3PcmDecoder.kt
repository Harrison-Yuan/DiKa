package com.dika.voice.tts.online

import android.media.MediaCodec
import android.media.MediaFormat
import com.dika.voice.core.AudioChunk
import com.dika.voice.core.WavCodec
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Decodes the MP3 Edge TTS returns into mono float PCM through the platform decoder, keeping
 * [EdgeTtsBackend] independent of any audio container library. Runs off the main thread (the
 * backend synthesizes on Dispatchers.IO); never unit-tested on the JVM — Android's MediaCodec is
 * absent there, so tests inject a decoding stub instead.
 */
internal object Mp3PcmDecoder {

    private const val SAMPLE_RATE = 24_000
    private const val TIMEOUT_US = 10_000L
    private const val MAX_IDLE_LOOPS = 500

    @Suppress("TooGenericExceptionCaught") // any codec failure must surface as a normal synthesis error
    fun decode(mp3: ByteArray): AudioChunk {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_MPEG, SAMPLE_RATE, 1)
        return try {
            decodeWithCodec(format, mp3)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Edge TTS: MP3 decode failed (${e.javaClass.simpleName}: ${e.message})", e)
        }
    }

    private fun decodeWithCodec(format: MediaFormat, mp3: ByteArray): AudioChunk {
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_MPEG)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val pcm = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var sampleRate = SAMPLE_RATE
            var inputOffset = 0
            var inputDone = false
            var outputDone = false
            var idleLoops = 0
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val remaining = mp3.size - inputOffset
                        if (remaining <= 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val chunk = minOf(buffer.capacity(), remaining)
                            buffer.put(mp3, inputOffset, chunk)
                            codec.queueInputBuffer(inIndex, 0, chunk, 0, 0)
                            inputOffset += chunk
                        }
                        idleLoops = 0
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIndex >= 0 -> {
                        idleLoops = 0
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
                    else -> {
                        idleLoops++
                        if (inputDone && idleLoops > MAX_IDLE_LOOPS) {
                            throw IOException("Edge TTS: MP3 decode stalled")
                        }
                    }
                }
            }
            if (pcm.size() == 0) throw IOException("Edge TTS: MP3 decode produced no audio")
            return WavCodec.decodePcm16(pcm.toByteArray(), sampleRate)
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }
}
