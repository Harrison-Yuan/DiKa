package com.dika.voice.tts.online

import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import kotlin.math.roundToInt
import com.dika.voice.core.AudioChunk

/** Second level of [TtsRouter]'s short-phrase cache: synthesized persona phrases kept in
 *  app-private storage, so they survive process restarts and are synthesized once per voice.
 *
 *  One file per phrase, named by the SHA-256 of the full cache key (backend, gender, voice
 *  identity, text, format version). Two on-disk layouts, told apart by their magic:
 *
 *  - "BTM2" -- the provider's own encoded payload, handed over through [EncodedAudio].
 *    Little-endian: CRC32 of everything below (int32) | magic (4) | codec tag (8 ASCII, NUL-padded)
 *    | sample rate (int32) | payload length (int32) | payload. An MP3 phrase costs ~8x fewer bytes
 *    than the same phrase stored decoded, which is the point: the cache holds far more phrases
 *    inside the same footprint.
 *  - "BTMP" -- PCM16 mono, for audio that only ever exists decoded (a streamed sentence, the system
 *    engine, an imported voice pack). CRC32 (int32) | magic (4) | sample rate (int32) | sample
 *    count (int32) | PCM16 samples.
 *
 *  Both layouts are always readable, so moving to the encoded one never drops the PCM files a
 *  previous version wrote: the persona's phrase pool does not have to be re-fetched over the
 *  network on the first start after an upgrade. The checksum catches on-disk corruption that leaves
 *  the header fields individually plausible; a mismatch, an unknown codec or a payload that will not
 *  decode is treated like any other unreadable file.
 *
 *  Bounded by total bytes and by file count: a hit touches the file's mtime, a write evicts the
 *  oldest files until both caps hold (phrases of a voice no longer used age out). All disk access
 *  of one instance is serialized (read/write/prune) under one lock -- small file I/O, off the audio
 *  thread -- so prune can never delete a write's temp file mid-rename, and a delete of a corrupt
 *  file can never race a fresh write of the same key landing right after. Every method is blocking
 *  and must be called off the audio thread; failures are logged and degrade to "not cached", never
 *  throw. */
class PhraseDiskCache(
    private val dir: File,
    private val maxFiles: Int = MAX_FILES,
    private val maxBytes: Long = MAX_BYTES,
    /** Codecs this device can turn back into audio. Injected because MediaCodec is absent on the
     *  JVM, and so a missing codec can be exercised without a real container. */
    private val decoders: Map<String, (ByteArray) -> AudioChunk> = DEFAULT_DECODERS,
) {

    @Synchronized
    fun read(key: String): AudioChunk? {
        val file = fileFor(key)
        if (!file.exists()) return null
        val pcm = try {
            decode(file.readBytes())
        } catch (e: IOException) {
            Log.w(TAG, "phrase disk read failed: ${file.name}: ${e.message}")
            null
        }
        if (pcm == null) {
            Log.w(TAG, "phrase disk: dropping unreadable ${file.name} (${file.length()} bytes)")
            file.delete()
            return null
        }
        file.setLastModified(System.currentTimeMillis())
        return pcm
    }

    /** Persists [encoded] -- the provider's payload, ~8x smaller than PCM -- when this device can
     *  decode it back, otherwise the decoded [pcm]. */
    @Synchronized
    fun write(key: String, pcm: AudioChunk, encoded: EncodedAudio? = null) {
        if (pcm.samples.isEmpty()) return
        val payload = encoded?.takeIf { it.bytes.isNotEmpty() && supports(it.codec) && it.codec in decoders }
        writeBytes(key, if (payload != null) encodeEncoded(payload) else encode(pcm))
    }

    // Temp file + rename: a reader never sees a half-written phrase, and a crash mid-write
    // leaves only a temp file, cleaned up by prune's stale-tmp sweep.
    private fun writeBytes(key: String, bytes: ByteArray) {
        val target = fileFor(key)
        var tmp: File? = null
        try {
            dir.mkdirs()
            tmp = File.createTempFile("phrase", ".tmp", dir)
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                Log.w(TAG, "phrase disk write failed: rename to ${target.name}")
                tmp.delete()
                return
            }
            prune(keep = target)
        } catch (e: IOException) {
            Log.w(TAG, "phrase disk write failed: ${target.name}: ${e.message}")
            tmp?.delete()
        }
    }

    // Counts and evicts only finished phrase files: a *.tmp is either a write still in the
    // try-block above (protected by the same lock, so none is in flight here) or one left behind
    // by a process death mid-write, deleted here once it is old enough to be safely stale.
    private fun prune(keep: File) {
        val all = dir.listFiles() ?: return
        val stale = all.filter { it.name.endsWith(".tmp") && staleAgeMs(it) > TMP_STALE_MS }
        stale.forEach { it.delete() }
        if (stale.isNotEmpty()) Log.i(TAG, "phrase disk: deleted ${stale.size} stale tmp file(s)")
        val others = all.filter { it != keep && it.name.endsWith(".pcm") }.sortedBy { it.lastModified() }
        // Both caps evict oldest-first, so the count cap's victims are a prefix of the byte cap's
        // and one walk over the rest finishes the job.
        val victims = others.take(maxOf(0, others.size + 1 - maxFiles)).toMutableList()
        var bytes = keep.length() + others.sumOf { it.length() } - victims.sumOf { it.length() }
        for (file in others.drop(victims.size)) {
            if (bytes <= maxBytes) break
            victims += file
            bytes -= file.length()
        }
        if (victims.isEmpty()) return
        victims.forEach { it.delete() }
        Log.i(TAG, "phrase disk: evicted ${victims.size} oldest file(s), cap=$maxFiles/${maxBytes / 1024} KB")
    }

    private fun staleAgeMs(file: File) = System.currentTimeMillis() - file.lastModified()

    private fun fileFor(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return File(dir, digest.joinToString("") { "%02x".format(it) } + ".pcm")
    }

    private fun decode(bytes: ByteArray): AudioChunk? = decodePcm(bytes) ?: decodeEncoded(bytes, decoders)

    companion object {
        private const val TAG = "TtsRouter" // logs belong to the router's cache story
        internal const val MAGIC_PCM16 = 0x504D5442 // bytes "BTMP" on disk
        internal const val MAGIC_ENCODED = 0x324D5442 // bytes "BTM2" on disk
        private const val CRC_BYTES = 4
        private const val CODEC_TAG_BYTES = 8
        private const val INT_BYTES = 4
        internal const val PCM_HEADER_BYTES = 16 // crc32 + magic + sample rate + sample count
        internal const val ENCODED_HEADER_BYTES = CRC_BYTES + INT_BYTES + CODEC_TAG_BYTES + INT_BYTES * 2
        private const val PCM16_MAX = 32_768f
        private const val MIN_SAMPLE_RATE = 8_000
        private const val MAX_SAMPLE_RATE = 48_000
        // A crash mid-write leaves a *.tmp that prune() must eventually clean up, but not one
        // that a write currently in the try-block above is still populating.
        private const val TMP_STALE_MS = 10 * 60 * 1000L

        // Persona phrases are ~13 per pool and at most ~2.5 s: 120 KB stored as PCM16, ~20 KB as
        // 64 kbit MP3. The byte cap is the real bound -- it lets encoded entries hold several voice
        // pools where PCM held one -- and the count cap only stops a pile-up of tiny files.
        const val MAX_FILES = 256
        const val MAX_BYTES = 8L * 1024 * 1024

        internal val DEFAULT_DECODERS: Map<String, (ByteArray) -> AudioChunk> =
            mapOf(EncodedAudio.CODEC_MP3 to { Mp3PcmDecoder.decode(it) })

        /** A codec tag has to fit the fixed field: a longer name would read back as another codec. */
        internal fun supports(codec: String) = codec.isNotEmpty() && codec.length <= CODEC_TAG_BYTES

        internal fun encode(pcm: AudioChunk): ByteArray {
            val body = ByteBuffer.allocate(PCM_HEADER_BYTES - CRC_BYTES + pcm.samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            body.putInt(MAGIC_PCM16).putInt(pcm.sampleRate).putInt(pcm.samples.size)
            for (s in pcm.samples) {
                body.putShort((s * PCM16_MAX).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
            return withChecksum(body.array())
        }

        internal fun encodeEncoded(audio: EncodedAudio): ByteArray {
            val tag = ByteArray(CODEC_TAG_BYTES)
            audio.codec.toByteArray(Charsets.US_ASCII).copyInto(tag, endIndex = audio.codec.length)
            val body = ByteBuffer.allocate(ENCODED_HEADER_BYTES - CRC_BYTES + audio.bytes.size)
                .order(ByteOrder.LITTLE_ENDIAN)
            body.putInt(MAGIC_ENCODED).put(tag).putInt(audio.sampleRate).putInt(audio.bytes.size).put(audio.bytes)
            return withChecksum(body.array())
        }

        private fun withChecksum(body: ByteArray): ByteArray {
            val crc = CRC32().apply { update(body) }.value
            val out = ByteBuffer.allocate(CRC_BYTES + body.size).order(ByteOrder.LITTLE_ENDIAN)
            out.putInt(crc.toInt()).put(body)
            return out.array()
        }

        private fun checksumOk(bytes: ByteArray): Boolean {
            val stored = ByteBuffer.wrap(bytes, 0, CRC_BYTES).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            return CRC32().apply { update(bytes, CRC_BYTES, bytes.size - CRC_BYTES) }.value == stored
        }

        /** Null for anything that is not a complete, checksummed PCM16 file of this layout. */
        internal fun decodePcm(bytes: ByteArray): AudioChunk? {
            if (bytes.size < PCM_HEADER_BYTES || !checksumOk(bytes)) return null
            val buf = ByteBuffer.wrap(bytes, CRC_BYTES, bytes.size - CRC_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            if (buf.int != MAGIC_PCM16) return null
            val rate = buf.int
            val count = buf.int
            val valid = rate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE && count > 0 &&
                bytes.size.toLong() == PCM_HEADER_BYTES + count * 2L
            if (!valid) return null
            return AudioChunk(FloatArray(count) { buf.short / PCM16_MAX }, rate)
        }

        /** Null when the file is not a valid encoded phrase, names a codec the caller cannot decode,
         *  or the payload will not decode: a provider format change or a device without the MP3
         *  component must read as "not cached", never as a throw inside the speech coroutines. */
        internal fun decodeEncoded(bytes: ByteArray, decoders: Map<String, (ByteArray) -> AudioChunk>): AudioChunk? {
            if (bytes.size < ENCODED_HEADER_BYTES || !checksumOk(bytes)) return null
            val buf = ByteBuffer.wrap(bytes, CRC_BYTES, bytes.size - CRC_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            if (buf.int != MAGIC_ENCODED) return null
            val tag = ByteArray(CODEC_TAG_BYTES)
            buf.get(tag)
            val codec = String(tag, Charsets.US_ASCII).trim { it <= ' ' }
            val rate = buf.int
            val length = buf.int
            if (!supports(codec) || rate !in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE || length <= 0 ||
                bytes.size.toLong() != ENCODED_HEADER_BYTES + length.toLong()
            ) return null
            val decoder = decoders[codec] ?: return null
            val audio = runCatching { decoder(bytes.copyOfRange(ENCODED_HEADER_BYTES, bytes.size)) }
                .getOrNull() ?: return null
            return audio.takeIf { it.samples.isNotEmpty() && it.sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE }
        }
    }
}
