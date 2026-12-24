package com.dika.voice.tts.online

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import com.dika.voice.core.AudioChunk

/** Low-level tests of the two on-disk phrase layouts (CRC32, sample rate range, codec routing) and
 *  the prune sweep -- the higher-level disk-cache behavior (through [TtsRouter]) is covered at the
 *  end of TtsRouterTest. */
class PhraseDiskCacheTest {

    @get:Rule val tmp = TemporaryFolder()

    /** A "decoded" MP3 payload is 64 samples wide, so a test can tell an encoded read apart from a
     *  PCM read by sample count alone. */
    private val mp3Decoder = mapOf(
        EncodedAudio.CODEC_MP3 to { bytes: ByteArray -> AudioChunk(FloatArray(bytes.size / 4) { 0.5f }, 24_000) },
    )

    private fun encodedMp3(size: Int = 256) = EncodedAudio(EncodedAudio.CODEC_MP3, 24_000, ByteArray(size) { (it % 251).toByte() })

    // --- format validation (review finding: corrupted content with a valid structure is accepted forever) ---

    @Test
    fun `a flipped PCM byte fails the checksum and is a miss that deletes the file`() {
        val dir = tmp.newFolder()
        val cache = PhraseDiskCache(dir)
        cache.write("key", AudioChunk(floatArrayOf(0.1f, 0.2f, 0.3f), 24_000))
        val file = dir.listFiles()!!.single()
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte() // flip one PCM byte, length unchanged
        file.writeBytes(bytes)

        assertNull(cache.read("key"))
        assertTrue("corrupt file must be deleted on a checksum miss", dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `a sample rate outside 8000 to 48000 is a miss that deletes the file`() {
        val dir = tmp.newFolder()
        val cache = PhraseDiskCache(dir)
        cache.write("key", AudioChunk(floatArrayOf(0.1f), 24_000))
        val file = dir.listFiles()!!.single()
        // Freshly encoded, so its checksum matches its own content -- isolates the rate check
        // from the checksum check above.
        file.writeBytes(PhraseDiskCache.encode(AudioChunk(floatArrayOf(0.1f), 96_000)))

        assertNull(cache.read("key"))
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `a flipped byte inside the header rate field fails the checksum and is a miss that deletes the file`() {
        val dir = tmp.newFolder()
        val cache = PhraseDiskCache(dir)
        cache.write("key", AudioChunk(floatArrayOf(0.1f, 0.2f), 24_000))
        val file = dir.listFiles()!!.single()
        val bytes = file.readBytes()
        bytes[8] = (bytes[8] + 1).toByte() // flip one byte of the rate field (offset 8), length unchanged
        file.writeBytes(bytes)

        assertNull(cache.read("key"))
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `sample rate 8000 and 48000 decode, 7999 and 48001 do not`() {
        for (rate in intArrayOf(8_000, 48_000)) {
            assertTrue("rate=$rate must decode", PhraseDiskCache.decodePcm(PhraseDiskCache.encode(AudioChunk(floatArrayOf(0.1f), rate))) != null)
        }
        for (rate in intArrayOf(7_999, 48_001)) {
            assertNull("rate=$rate must be rejected", PhraseDiskCache.decodePcm(PhraseDiskCache.encode(AudioChunk(floatArrayOf(0.1f), rate))))
        }
    }

    // --- the encoded layout (the point of the second level: bytes, not samples) ---

    @Test
    fun `an encoded phrase is stored as its payload and reads back through the codec`() {
        val dir = tmp.newFolder()
        val pcm = AudioChunk(FloatArray(4_000) { 0.25f }, 24_000) // 16-byte header + 8000 PCM bytes
        val pcmBytes = 16 + 4_000 * 2L
        val mp3 = encodedMp3(256) // 64 samples once "decoded"
        PhraseDiskCache(dir, decoders = mp3Decoder).write("key", pcm, mp3)

        val file = dir.listFiles()!!.single()
        assertTrue(
            "the encoded payload must cost less than the PCM body it replaces (${file.length()} vs $pcmBytes)",
            file.length() < pcmBytes,
        )
        val back = PhraseDiskCache(dir, decoders = mp3Decoder).read("key")
        assertNotNull(back)
        assertEquals("read back through the codec, not through PCM", 64, back!!.samples.size)
        assertEquals(24_000, back.sampleRate)
    }

    @Test
    fun `a phrase whose codec this device cannot decode falls back to the pcm layout`() {
        val dir = tmp.newFolder()
        val pcm = AudioChunk(floatArrayOf(0.1f, 0.2f, 0.3f), 24_000)
        PhraseDiskCache(dir, decoders = emptyMap()).write("key", pcm, encodedMp3())

        val back = PhraseDiskCache(dir, decoders = emptyMap()).read("key")
        assertNotNull("an uncached phrase would mean a network round-trip on every replay", back)
        assertArrayEquals(pcm.samples, back!!.samples, 1e-4f)
    }

    @Test
    fun `a codec name too long for the tag field is refused rather than mislabelled`() {
        val dir = tmp.newFolder()
        val pcm = AudioChunk(floatArrayOf(0.1f, 0.2f), 24_000)
        val tooLong = EncodedAudio("mp3floats", 24_000, ByteArray(16)) // one past the 8-byte tag
        assertFalse(PhraseDiskCache.supports(tooLong.codec))
        PhraseDiskCache(dir, decoders = mp3Decoder).write("key", pcm, tooLong)

        assertArrayEquals(pcm.samples, PhraseDiskCache(dir, decoders = mp3Decoder).read("key")!!.samples, 1e-4f)
    }

    @Test
    fun `a flipped byte in an encoded payload fails the checksum and is a miss that deletes the file`() {
        val dir = tmp.newFolder()
        val cache = PhraseDiskCache(dir, decoders = mp3Decoder)
        cache.write("key", AudioChunk(FloatArray(64), 24_000), encodedMp3())
        val file = dir.listFiles()!!.single()
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()
        file.writeBytes(bytes)

        assertNull(cache.read("key"))
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `an encoded phrase whose decoder throws is a miss, not a crash`() {
        val dir = tmp.newFolder()
        PhraseDiskCache(dir, decoders = mp3Decoder).write("key", AudioChunk(FloatArray(64), 24_000), encodedMp3())
        val throwing = mapOf<String, (ByteArray) -> AudioChunk>(
            EncodedAudio.CODEC_MP3 to { throw IllegalStateException("no media framework") },
        )

        assertNull(PhraseDiskCache(dir, decoders = throwing).read("key"))
    }

    @Test
    fun `a legacy pcm file still reads after the encoded layout lands`() {
        val dir = tmp.newFolder()
        val pcm = AudioChunk(floatArrayOf(0.1f, 0.2f), 24_000)
        // Written by the previous version: no codec knowledge at all.
        PhraseDiskCache(dir, decoders = emptyMap()).write("key", pcm)

        assertArrayEquals(pcm.samples, PhraseDiskCache(dir, decoders = mp3Decoder).read("key")!!.samples, 1e-4f)
    }

    // --- prune (review finding: prune() can delete a temp file of a write in progress) ---

    @Test
    fun `prune deletes a stale tmp file left by a crash and still respects the cap`() {
        val dir = tmp.newFolder()
        val cache = PhraseDiskCache(dir, maxFiles = 3)
        repeat(3) { cache.write("key-$it", AudioChunk(floatArrayOf(0.1f), 24_000)) }
        val staleTmp = File.createTempFile("phrase", ".tmp", dir)
        staleTmp.writeBytes(byteArrayOf(1, 2, 3))
        staleTmp.setLastModified(System.currentTimeMillis() - 11 * 60 * 1000) // older than the 10 min grace

        cache.write("key-3", AudioChunk(floatArrayOf(0.1f), 24_000)) // triggers prune()

        assertFalse("a stale tmp is presumed abandoned by a dead write and must be swept", staleTmp.exists())
        assertEquals(3, dir.listFiles()!!.count { it.name.endsWith(".pcm") })
    }

    @Test
    fun `prune does not delete a fresh tmp file that a write may still be populating`() {
        val dir = tmp.newFolder()
        val cache = PhraseDiskCache(dir, maxFiles = 3)
        repeat(3) { cache.write("key-$it", AudioChunk(floatArrayOf(0.1f), 24_000)) } // fills the cache to the cap
        val now = System.currentTimeMillis()
        dir.listFiles()!!.filter { it.name.endsWith(".pcm") }
            .forEachIndexed { i, f -> f.setLastModified(now - (60 - i) * 1000) } // all newer than the tmp below
        val freshTmp = File.createTempFile("phrase", ".tmp", dir)
        freshTmp.writeBytes(byteArrayOf(1, 2, 3))
        freshTmp.setLastModified(now - 120_000) // oldest file of all, but well under the 10 min stale threshold

        cache.write("key-3", AudioChunk(floatArrayOf(0.1f), 24_000)) // triggers prune(): cap=3 evicts the oldest .pcm

        assertTrue("a fresh tmp could still be a write in progress and must survive even as the oldest file", freshTmp.exists())
        assertEquals(3, dir.listFiles()!!.count { it.name.endsWith(".pcm") })
    }

    // --- the byte cap, which is what actually bounds the cache once entries are encoded ---

    @Test
    fun `prune evicts to the byte cap while still under the file cap`() {
        val dir = tmp.newFolder()
        // Roomy file cap so only the byte budget can trigger; 300 samples is 616 bytes on disk.
        val cache = PhraseDiskCache(dir, maxFiles = 100, maxBytes = 1_024)
        repeat(8) { cache.write("key-$it", AudioChunk(FloatArray(300) { 0.1f }, 24_000)) }

        val kept = dir.listFiles()!!.filter { it.name.endsWith(".pcm") }
        assertTrue("the byte budget must bind before the file budget", kept.size < 8)
        assertTrue("kept ${kept.sumOf { it.length() }} bytes must fit the 1024-byte cap", kept.sumOf { it.length() } <= 1_024)
    }

    @Test
    fun `encoded entries let the cache hold more phrases in the same footprint`() {
        val budget = 8_192L
        val payload = 1_024
        val pcm = AudioChunk(FloatArray(payload) { 0.1f }, 24_000) // 2 KB once stored decoded
        val encoded = tmp.newFolder()
        val decoded = tmp.newFolder()
        repeat(10) { i ->
            PhraseDiskCache(encoded, maxFiles = 100, maxBytes = budget, decoders = mp3Decoder)
                .write("key-$i", pcm, EncodedAudio(EncodedAudio.CODEC_MP3, 24_000, ByteArray(payload)))
            // Same phrase, but a device with no codec for it: the PCM layout is all there is.
            PhraseDiskCache(decoded, maxFiles = 100, maxBytes = budget, decoders = emptyMap())
                .write("key-$i", pcm, EncodedAudio(EncodedAudio.CODEC_MP3, 24_000, ByteArray(payload)))
        }

        val keptEncoded = encoded.listFiles()!!.filter { it.name.endsWith(".pcm") }
        val keptPcm = decoded.listFiles()!!.filter { it.name.endsWith(".pcm") }
        assertTrue("encoded kept ${keptEncoded.size}, pcm kept ${keptPcm.size}", keptEncoded.size > keptPcm.size)
        assertTrue(keptEncoded.sumOf { it.length() } <= budget)
        assertTrue(keptPcm.sumOf { it.length() } <= budget)
    }
}
