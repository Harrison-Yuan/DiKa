package com.dika.voice.models

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelInstallerTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun installer(cacheDir: File = tmp.newFolder()): ModelInstaller =
        ModelInstaller(OkHttpClient(), cacheDir)

    private fun archive(vararg entries: Pair<String, String>): File {
        val f = tmp.newFile("model.tar.bz2")
        BZip2CompressorOutputStream(f.outputStream()).use { bz ->
            TarArchiveOutputStream(bz).use { tar ->
                for ((name, content) in entries) {
                    val bytes = content.toByteArray()
                    val e = TarArchiveEntry(name)
                    e.size = bytes.size.toLong()
                    tar.putArchiveEntry(e)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
            }
        }
        return f
    }

    @Test
    fun `manifest round-trips hashes and ignores malformed lines`() {
        val file = File(tmp.newFolder(), "sha256.txt")
        ModelManifest.write(file, mapOf("a.onnx" to "abc", "b.txt" to "def"))
        file.appendText("malformed line with extra fields\n")
        assertEquals(mapOf("a.onnx" to "abc", "b.txt" to "def"), ModelManifest.read(file))
    }

    @Test
    fun `manifest read of a missing file is empty`() {
        assertTrue(ModelManifest.read(File(tmp.newFolder(), "sha256.txt")).isEmpty())
    }

    @Test
    fun `untarFlatten drops the top-level dir and reports monotonic progress`() = runBlocking {
        val target = tmp.newFolder("target")
        val a = archive(
            "top/model.onnx" to "onnx",
            "top/rules/number.fst" to "fst",
        )
        val ticks = mutableListOf<Int>()
        installer().untarFlatten(a, target) { ticks += it }

        assertEquals("onnx", File(target, "model.onnx").readText())
        assertEquals("fst", File(target, "rules/number.fst").readText())
        assertEquals(ticks.sorted(), ticks)
        assertEquals(100, ticks.last())
    }

    @Test
    fun `untarFlatten rejects tar-slip entries`() = runBlocking {
        val target = tmp.newFolder("target")
        val a = archive(
            "top/../../escaped.txt" to "evil",
            "top/ok.txt" to "ok",
        )
        installer().untarFlatten(a, target)

        assertFalse(File(target, "escaped.txt").exists())
        assertFalse(File(target.parentFile, "escaped.txt").exists())
        assertTrue(File(target, "ok.txt").exists())
    }

    @Test
    fun `untarFlatten skips AppleDouble and Finder junk`() = runBlocking {
        val target = tmp.newFolder("target")
        val a = archive(
            "top/model.onnx" to "real",
            "top/._model.onnx" to "junk",
            "top/.DS_Store" to "junk",
            "top/__MACOSX/._ignored" to "junk",
        )
        installer().untarFlatten(a, target)

        assertTrue(File(target, "model.onnx").exists())
        assertFalse(File(target, "._model.onnx").exists())
        assertFalse(File(target, ".DS_Store").exists())
        assertFalse(File(target, "__MACOSX").exists())
    }

    @Test
    fun `verifyFiles classifies intact, corrupt and unverified`() {
        val dir = tmp.newFolder("model")
        val a = File(dir, "a.onnx").apply { writeText("a") }
        val b = File(dir, "b.txt").apply { writeText("b") }
        val expected = mapOf("a.onnx" to ModelManifest.sha256(a), "b.txt" to ModelManifest.sha256(b))

        assertEquals(ModelIntegrity.INTACT, installer().verifyFiles(mapOf("a.onnx" to a, "b.txt" to b), expected))
        assertEquals(
            ModelIntegrity.UNVERIFIED,
            installer().verifyFiles(mapOf("a.onnx" to a, "b.txt" to b), mapOf("a.onnx" to expected.getValue("a.onnx"))),
        )
        assertEquals(ModelIntegrity.UNVERIFIED, installer().verifyFiles(mapOf("a.onnx" to a), emptyMap()))

        a.writeText("changed")
        assertEquals(ModelIntegrity.CORRUPT, installer().verifyFiles(mapOf("a.onnx" to a, "b.txt" to b), expected))
        assertEquals(ModelIntegrity.CORRUPT, installer().verifyFiles(emptyMap(), expected))
    }

    @Test
    fun `publishStaged replaces the previous dir and leaves no backup`() {
        val root = tmp.newFolder("publish")
        val staging = File(root, "staging").apply { mkdirs(); File(this, "new").writeText("new") }
        val target = File(root, "target").apply { mkdirs(); File(this, "old").writeText("old") }
        val backup = File(root, "target.old")

        installer().publishStaged(staging, target, backup)

        assertFalse(staging.exists())
        assertFalse(backup.exists())
        assertEquals("new", File(target, "new").readText())
        assertFalse(File(target, "old").exists())
    }

    @Test
    fun `publishStaged moves staging into place when no target exists`() {
        val root = tmp.newFolder("publish-empty")
        val staging = File(root, "staging").apply { mkdirs(); File(this, "new").writeText("new") }
        val target = File(root, "target")

        installer().publishStaged(staging, target, File(root, "target.old"))

        assertEquals("new", File(target, "new").readText())
    }

    @Test
    fun `model sources try domestic mirrors before origin`() {
        val github = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2"
        val candidates = ModelSources.candidates(github)

        assertEquals("https://img.cosvast.com/models/sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2", candidates.first())
        assertTrue(candidates.any { it.contains("modelscope.cn") })
        assertEquals(github, candidates.last())
        assertEquals(candidates.size, candidates.distinct().size)
    }
}
