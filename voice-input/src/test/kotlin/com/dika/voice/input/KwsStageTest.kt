package com.dika.voice.input

import android.content.res.AssetManager
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Staging the spotter files out of the APK, which is what lets the wake path build the spotter by path
 * instead of through the AssetManager (see [KwsAssets.stage] for what a refusal costs there).
 *
 * The four asset names stand in for the real 5.4 MB with tiny payloads: what is under test is which files
 * land where, that a staged directory is not rewritten every start, and that a failure comes back as null
 * instead of as half a model directory.
 */
class KwsStageTest {

    private val payload = KwsAssets.FILES.withIndex().associate { (index, path) ->
        path to "kws-fixture-$index".toByteArray()
    }

    /** An AssetManager whose [KwsAssets.FILES] read as [content], a fresh stream on every open. */
    private fun assetsWith(content: Map<String, ByteArray> = payload): AssetManager =
        mockk<AssetManager>(relaxed = true).also { assets ->
            every { assets.open(any()) } answers {
                val name = firstArg<String>()
                ByteArrayInputStream(content[name] ?: throw FileNotFoundException(name))
            }
        }

    @Test fun `every spotter file is staged under its own name`() {
        val dir = File(temporaryFolder(), "kws-models")

        val staged = KwsAssets.stage(assetsWith(), dir)

        assertEquals(dir, staged)
        KwsAssets.FILES.forEach { path ->
            val file = File(dir, path.substringAfterLast('/'))
            assertTrue("$path did not land", file.isFile)
            assertEquals(payload.getValue(path).toList(), file.readBytes().toList())
        }
    }

    @Test fun `a directory that is already staged is left alone`() {
        val dir = File(temporaryFolder(), "kws-models").apply { mkdirs() }
        // Right sizes, foreign bytes: only a size mismatch may make the stager write again, and content it
        // never read is the proof that it did not.
        payload.forEach { (path, bytes) ->
            File(dir, path.substringAfterLast('/')).writeBytes(ByteArray(bytes.size) { 'x'.code.toByte() })
        }

        val result = KwsAssets.stage(assetsWith(), dir)

        assertEquals(dir, result)
        payload.forEach { (path, bytes) ->
            assertEquals(
                path,
                ByteArray(bytes.size) { 'x'.code.toByte() }.toList(),
                File(dir, path.substringAfterLast('/')).readBytes().toList(),
            )
        }
    }

    @Test fun `a truncated staged file is rewritten`() {
        val dir = File(temporaryFolder(), "kws-models").apply { mkdirs() }
        KwsAssets.FILES.forEach { File(dir, it.substringAfterLast('/')).writeBytes(byteArrayOf(0)) }

        val result = KwsAssets.stage(assetsWith(), dir)

        assertEquals(dir, result)
        KwsAssets.FILES.forEach {
            assertEquals(it, payload.getValue(it).toList(), File(dir, it.substringAfterLast('/')).readBytes().toList())
        }
    }

    @Test fun `an asset that cannot be opened stages nothing and says so`() {
        val dir = File(temporaryFolder(), "kws-models")
        val broken = payload.toMutableMap().apply { remove(KwsAssets.JOINER) }

        assertNull(KwsAssets.stage(assetsWith(broken), dir))
    }

    @Test fun `an empty model file is refused instead of shipped`() {
        val dir = File(temporaryFolder(), "kws-models")
        val empty = payload.toMutableMap().apply { put(KwsAssets.ENCODER, ByteArray(0)) }

        assertNull(KwsAssets.stage(assetsWith(empty), dir))
    }

    @Test fun `the staged summary names file count and bytes for reports`() {
        assertEquals("none", KwsAssets.stagedSummary(null))
        assertEquals("none", KwsAssets.stagedSummary(File(temporaryFolder(), "absent")))

        val dir = File(temporaryFolder(), "kws-models")
        KwsAssets.stage(assetsWith(), dir)
        val bytes = payload.values.sumOf { it.size.toLong() }

        assertEquals("files=${KwsAssets.FILES.size}/${KwsAssets.FILES.size} bytes=$bytes", KwsAssets.stagedSummary(dir))
    }

    private fun temporaryFolder(): File =
        File(System.getProperty("java.io.tmpdir"), "kws-stage-${System.nanoTime()}")
}
