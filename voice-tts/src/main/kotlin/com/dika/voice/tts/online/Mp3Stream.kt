package com.dika.voice.tts.online

/**
 * Incremental MP3 to mono float PCM, so a backend that receives its audio across several network
 * events can play it while the rest is still arriving.
 *
 * Public because a backend takes one from a factory without naming the platform decoder behind it;
 * [Mp3PcmDecoder] is the only implementation and needs MediaCodec, so JVM tests supply a stub.
 */
interface Mp3Stream : AutoCloseable {
    /** Sample rate the decoder reports, the configured rate until it says otherwise. */
    val sampleRate: Int

    /** Feeds MP3 bytes and returns the audio that became available, possibly none while the
     *  decoder primes. Callers playing chunks as they arrive must skip an empty result. */
    fun feed(mp3: ByteArray): FloatArray

    /** End of stream: the audio the decoder was still holding, possibly empty. */
    fun finish(): FloatArray

    override fun close()
}

/**
 * Decodes a complete payload in one go. Both halves have to be kept: a real decoder releases most
 * of the sentence during [feed] and only the padded tail at [finish], so taking one side alone
 * clips the audio. Returns the samples and the rate they were decoded at.
 */
internal fun Mp3Stream.decodeWhole(mp3: ByteArray): Pair<FloatArray, Int> {
    val head = feed(mp3)
    val tail = finish()
    if (tail.isEmpty()) return head to sampleRate
    val samples = FloatArray(head.size + tail.size)
    head.copyInto(samples)
    tail.copyInto(samples, head.size)
    return samples to sampleRate
}
