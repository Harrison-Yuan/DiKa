package com.dika.voice.models

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The cheap identity a model file carries, which is what lets the start-up pre-warm skip reading
 * ~230 MB of SHA-256 it has no reason to doubt (see [ModelStamp] for the field measurement).
 *
 * [ModelStamp.verdict] is the decision under test and takes no filesystem: the disk halves are only
 * exercised for the round trip and for the missing-file case, which is the one that must not read
 * as MATCHING.
 */
class ModelStampTest {

    @get:Rule val tmp = TemporaryFolder()

    private val recorded = mapOf(
        "model.int8.onnx" to FileStamp(90_000_000L, 1_700_000_000_000L),
        "tokens.txt" to FileStamp(75_000L, 1_700_000_000_001L),
    )

    @Test fun `an untouched file set matches`() {
        assertEquals(StampVerdict.MATCHING, ModelStamp.verdict(recorded, recorded, hashesKnown = true))
    }

    @Test fun `a changed size or timestamp is a change`() {
        val sizeMoved = recorded.toMutableMap().apply {
            put("tokens.txt", FileStamp(75_001L, 1_700_000_000_001L))
        }
        val touchMoved = recorded.toMutableMap().apply {
            put("model.int8.onnx", FileStamp(90_000_000L, 1_700_000_009_000L))
        }
        assertEquals(StampVerdict.CHANGED, ModelStamp.verdict(recorded, sizeMoved, hashesKnown = true))
        assertEquals(StampVerdict.CHANGED, ModelStamp.verdict(recorded, touchMoved, hashesKnown = true))
    }

    @Test fun `a file that appeared or vanished is a change, not a match`() {
        val extra = recorded + ("keywords.txt" to FileStamp(10L, 20L))
        val missing = recorded - "tokens.txt"
        assertEquals(StampVerdict.CHANGED, ModelStamp.verdict(recorded, extra, hashesKnown = true))
        assertEquals(StampVerdict.CHANGED, ModelStamp.verdict(recorded, missing, hashesKnown = true))
    }

    /** The whole point of the flag: a matching stamp without a reference hash to match back to proves nothing. */
    @Test fun `no manifest means no conclusion, however tidy the stamp looks`() {
        assertEquals(StampVerdict.UNKNOWN, ModelStamp.verdict(recorded, recorded, hashesKnown = false))
        assertEquals(StampVerdict.UNKNOWN, ModelStamp.verdict(emptyMap(), recorded, hashesKnown = true))
    }

    @Test fun `stamps survive the round trip through the file`() {
        val dir = tmp.newFolder()
        val manifest = File(dir, ModelManifest.FILE_NAME)

        ModelStamp.write(ModelStamp.fileFor(manifest), recorded)

        assertEquals(recorded, ModelStamp.read(ModelStamp.fileFor(manifest)))
    }

    @Test fun `an empty set writes nothing, so a missing stamp reads as unknown`() {
        val stamp = ModelStamp.fileFor(File(tmp.newFolder(), ModelManifest.FILE_NAME))

        ModelStamp.write(stamp, emptyMap())

        assertNull(stamp.parentFile.listFiles()?.firstOrNull { it.name.endsWith(".stamp") })
        assertEquals(emptyMap<String, FileStamp>(), ModelStamp.read(stamp))
    }

    @Test fun `a torn or foreign stamp file reads as nothing recorded`() {
        val stamp = ModelStamp.fileFor(File(tmp.newFolder(), ModelManifest.FILE_NAME))
        stamp.writeText("model.int8.onnx 90000000\nnonsense line\n\n# comment\n")

        assertEquals(emptyMap<String, FileStamp>(), ModelStamp.read(stamp))
    }

    @Test fun `of lists only files that exist`() {
        val dir = tmp.newFolder()
        val present = File(dir, "model.int8.onnx").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val stamps = ModelStamp.of(mapOf("model.int8.onnx" to present, "gone" to File(dir, "gone")))

        assertEquals(setOf("model.int8.onnx"), stamps.keys)
        assertEquals(3L, stamps.getValue("model.int8.onnx").size)
    }
}
