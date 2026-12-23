package com.dika.voice.tts

import io.mockk.every
import io.mockk.mockk
import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import com.dika.voice.models.ModelIntegrity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TtsModelManagerTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun manager(filesDir: File): TtsModelManager {
        val ctx = mockk<Context>()
        every { ctx.filesDir } returns filesDir
        every { ctx.cacheDir } returns filesDir
        return TtsModelManager(ctx, OkHttpClient())
    }

    /** Builds a tar.bz2 with the sherpa archive layout under one top-level dir. */
    private fun makeArchive(entries: Map<String, String>): File {
        val f = tmp.newFile("voice.tar.bz2")
        BZip2CompressorOutputStream(f.outputStream()).use { bz ->
            TarArchiveOutputStream(bz).use { tar ->
                entries.forEach { (name, content) ->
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

    /** The files a Chinese VITS_LEXICON archive has to unpack to for the engine to load it. */
    private val zhLayout = listOf("model.onnx", "tokens.txt", "lexicon.txt", "phone.fst", "date.fst", "number.fst")
    private val zhDirId = "vits-icefall-zh-aishell3"

    @Suppress("NestedBlockDepth") // two archive streams and one entry loop, kept inline for readability
    private fun zhArchiveBytes(onnx: String): File {
        val f = tmp.newFile("voice-zh.tar.bz2")
        BZip2CompressorOutputStream(f.outputStream()).use { bz ->
            TarArchiveOutputStream(bz).use { tar ->
                zhLayout.forEach { name ->
                    val bytes = (if (name == "model.onnx") onnx else "x").toByteArray()
                    val e = TarArchiveEntry("$zhDirId/$name")
                    e.size = bytes.size.toLong()
                    tar.putArchiveEntry(e)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
            }
        }
        return f
    }

    /** A complete Chinese voice dir, as an install from before archive revisions has it (no mark). */
    private fun seedZhDir(filesDir: File, onnx: String = "old-onnx"): File =
        File(filesDir, "tts/$zhDirId").apply {
            mkdirs()
            zhLayout.forEach { File(this, it).writeText(if (it == "model.onnx") onnx else "x") }
        }

    @Test
    fun `chinese voice needs lexicon and rule fsts before the engine loads it`() {
        val filesDir = tmp.newFolder("files-zh")
        val m = manager(filesDir)
        val voice = TtsVoiceCatalog.byId("aishell3-16")
        assertFalse(m.isReady(voice))
        val dir = File(filesDir, "tts/${voice.modelDirId}").apply { mkdirs() }
        File(dir, "model.onnx").writeText("x")
        File(dir, "tokens.txt").writeText("t")
        File(dir, "lexicon.txt").writeText("l")
        assertFalse(m.isReady(voice))
        listOf("phone.fst", "date.fst", "number.fst").forEach { File(dir, it).writeText("f") }
        assertTrue(m.isReady(voice))
        val fsts = m.ruleFsts(voice).split(',')
        assertEquals(3, fsts.size)
        assertEquals(File(dir, "number.fst").absolutePath, fsts.last())
        assertEquals(File(dir, "lexicon.txt").absolutePath, m.lexiconPath(voice))
    }

    @Test
    fun `a piper voice loads the same layout from its own directory`() {
        val filesDir = tmp.newFolder("files-piper")
        val m = manager(filesDir)
        val voice = TtsVoiceCatalog.byId("piper-xiaoya")
        val dir = File(filesDir, "tts/${voice.modelDirId}").apply { mkdirs() }
        // Piper's .onnx keeps its upstream name; only the extension matters.
        File(dir, "zh_CN-xiao_ya-medium.onnx").writeText("x")
        zhLayout.filter { it != "model.onnx" }.forEach { File(dir, it).writeText("x") }

        assertTrue(m.isReady(voice))
        assertEquals(File(dir, "lexicon.txt").absolutePath, m.lexiconPath(voice))
        assertEquals(3, m.ruleFsts(voice).split(',').size)
    }

    /** A rule FST the archive does not ship must never reach sherpa: an unloadable frontend is its
     *  `exit(-1)`, which kills the process instead of throwing. */
    @Test
    fun `ruleFsts lists only the fsts that are really on disk`() {
        val filesDir = tmp.newFolder("files-fst")
        val m = manager(filesDir)
        val voice = TtsVoiceCatalog.byId("aishell3-16")
        val dir = File(filesDir, "tts/${voice.modelDirId}").apply { mkdirs() }
        File(dir, "model.onnx").writeText("x")
        File(dir, "tokens.txt").writeText("t")
        File(dir, "lexicon.txt").writeText("l")
        listOf("phone.fst", "number.fst").forEach { File(dir, it).writeText("f") }

        val fsts = m.ruleFsts(voice).split(',')
        assertEquals(2, fsts.size)
        assertEquals(File(dir, "phone.fst").absolutePath, fsts.first())
        assertFalse(m.ruleFsts(voice).contains("date.fst"))
    }

    /** jieba's dictionary is what turns a string of characters into a segmented sentence; archives that
     *  ship none must be reported as empty, not pointed at a missing directory. */
    @Test
    fun `dictDir is the archive dictionary when it exists and empty when it does not`() {
        val filesDir = tmp.newFolder("files-dict")
        val m = manager(filesDir)
        val voice = TtsVoiceCatalog.byId("aishell3-16")
        val dir = seedZhDir(filesDir)

        assertEquals("", m.dictDir(voice))
        File(dir, "dict").mkdirs()
        File(dir, "dict/jieba.dict.utf8").writeText("词 100 n")
        assertEquals(File(dir, "dict").absolutePath, m.dictDir(voice))
    }

    @Test
    fun `untarFlatten drops top-level dir and preserves nested layout`() {
        val target = tmp.newFolder("target")
        val archive = makeArchive(mapOf(
            "$zhDirId/model.onnx" to "onnx-bytes",
            "$zhDirId/tokens.txt" to "tokens",
            "$zhDirId/rules/number.fst" to "f",
        ))
        runBlocking { manager(tmp.newFolder("files1")).untarFlatten(archive, target) }
        assertEquals("onnx-bytes", File(target, "model.onnx").readText())
        assertEquals("tokens", File(target, "tokens.txt").readText())
        assertEquals("f", File(target, "rules/number.fst").readText())
    }

    @Test
    fun `untarFlatten rejects tar-slip entries`() {
        val target = tmp.newFolder("target2")
        val archive = makeArchive(mapOf(
            "top/../../escaped.txt" to "evil",
            "top/ok.txt" to "ok",
        ))
        runBlocking { manager(tmp.newFolder("files2")).untarFlatten(archive, target) }
        // The malicious entry must not be written anywhere — check every escape level.
        assertFalse(File(target, "escaped.txt").exists())
        assertFalse(File(target.parentFile, "escaped.txt").exists())
        assertFalse(File(target.parentFile.parentFile, "escaped.txt").exists())
        assertTrue(File(target, "ok.txt").exists())
    }

    @Test
    fun `delete removes the voice dir`() = runBlocking {
        val filesDir = tmp.newFolder("files4")
        val m = manager(filesDir)
        val dir = seedZhDir(filesDir)
        m.delete(zhDirId)
        assertFalse(dir.exists())
    }

    @Test
    fun `delete waits for the disk mutex held by a commit section`() = runBlocking {
        val filesDir = tmp.newFolder("files6")
        val m = manager(filesDir)
        val dir = seedZhDir(filesDir)
        m.diskMutex.lock()   // simulate download's unpack-commit holding the lock
        val job = launch { m.delete(zhDirId) }
        kotlinx.coroutines.delay(50)
        assertTrue(dir.exists())   // delete must be blocked, not interleaved
        m.diskMutex.unlock()
        job.join()
        assertFalse(dir.exists())
    }

    @Test
    fun `failed unpack cleans the model dir`() = kotlinx.coroutines.runBlocking {
        val filesDir = tmp.newFolder("files5")
        // Archive unpacks fine but is INCOMPLETE (no lexicon, no rule FSTs) -> check(isReady()) fails
        val archive = makeArchive(mapOf(
            "top/model.onnx" to "x",
            "top/tokens.txt" to "t",
        ))
        val m = servingManager(filesDir, archive)
        val voice = TtsVoiceCatalog.byId("aishell3-16")
        val result = m.download(voice) { }
        assertTrue(result.isFailure)
        assertFalse(m.isReady(voice))
        assertFalse(File(filesDir, "tts/$zhDirId").exists())   // dir cleaned, not left partial
        assertFalse(File(filesDir, "tts/.staging-$zhDirId").exists())   // staging cleaned too
    }

    @Test
    fun `failed download keeps the previous model`() = kotlinx.coroutines.runBlocking {
        val filesDir = tmp.newFolder("files7")
        seedZhDir(filesDir)
        // New download serves an INCOMPLETE archive (model and rules missing).
        val archive = makeArchive(mapOf("top/tokens.txt" to "new-tokens"))
        val m = servingManager(filesDir, archive)
        val voice = TtsVoiceCatalog.byId("aishell3-16")

        val result = m.download(voice) { }

        assertTrue(result.isFailure)
        assertTrue(m.isReady(voice))
        assertEquals("old-onnx", File(filesDir, "tts/$zhDirId/model.onnx").readText())
    }

    @Test
    fun `partial staging dir is never ready`() {
        val filesDir = tmp.newFolder("files8")
        val m = manager(filesDir)
        val staging = File(filesDir, "tts/.staging-$zhDirId").apply { mkdirs() }
        zhLayout.forEach { File(staging, it).writeText("x") }
        assertFalse(m.isReady(TtsVoiceCatalog.byId("aishell3-16")))
    }

    @Test
    fun `successful download leaves no staging dir`() = kotlinx.coroutines.runBlocking {
        val filesDir = tmp.newFolder("files9")
        val m = servingManager(filesDir, zhArchiveBytes("new-onnx"))
        val voice = TtsVoiceCatalog.byId("aishell3-16")

        val result = m.download(voice) { }

        assertTrue(result.isSuccess)
        assertTrue(m.isReady(voice))
        assertFalse(File(filesDir, "tts/.staging-$zhDirId").exists())
    }

    @Test
    fun `untarFlatten skips AppleDouble junk entries`() {
        val target = tmp.newFolder("targetJunk")
        val archive = makeArchive(mapOf(
            "$zhDirId/model.onnx" to "real",
            "$zhDirId/._model.onnx" to "junk",
            "$zhDirId/.DS_Store" to "junk",
            "$zhDirId/rules/._number.fst" to "junk",
            "$zhDirId/tokens.txt" to "t",
        ))
        runBlocking { manager(tmp.newFolder("filesJunk")).untarFlatten(archive, target) }
        assertTrue(File(target, "model.onnx").exists())
        assertFalse(File(target, "._model.onnx").exists())
        assertFalse(File(target, ".DS_Store").exists())
        assertFalse(File(target, "rules/._number.fst").exists())
    }

    @Test
    fun `onnxFile ignores AppleDouble junk already on disk`() {
        val filesDir = tmp.newFolder("filesJunk2")
        val m = manager(filesDir)
        val dir = File(filesDir, "tts/$zhDirId").apply { mkdirs() }
        File(dir, "._model.onnx").writeText("junk") // sorts before the real file
        File(dir, "model.onnx").writeText("real")
        assertEquals("model.onnx", m.onnxFile(zhDirId)?.name)
    }

    /** A manager whose HTTP client serves [archive] for every request. */
    private fun servingManager(filesDir: File, archive: File): TtsModelManager {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body(archive.readBytes().toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()
        val ctx = mockk<Context>()
        every { ctx.filesDir } returns filesDir
        every { ctx.cacheDir } returns filesDir
        return TtsModelManager(ctx, client)
    }

    @Test
    fun `download stops when coroutine is cancelled`() = runBlocking {
        val filesDir = tmp.newFolder("files-cancel")
        // A genuinely valid, extractable archive with a ~1 MiB low-compressibility payload:
        // the body must stream over multiple 64 KiB reads (so onProgress fires more than
        // once, giving a real mid-transfer cancellation point) AND unpack must be able to
        // *succeed* if cancellation is ignored -- otherwise "the dir doesn't exist" would be
        // true either way.
        val onnxBytes = kotlin.random.Random(42).nextBytes(1_000_000)
        val archive = tmp.newFile("voice-big.tar.bz2")
        BZip2CompressorOutputStream(archive.outputStream()).use { bz ->
            TarArchiveOutputStream(bz).use { tar ->
                fun put(name: String, bytes: ByteArray) {
                    val e = TarArchiveEntry(name)
                    e.size = bytes.size.toLong()
                    tar.putArchiveEntry(e)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
                zhLayout.forEach { put("$zhDirId/$it", if (it == "model.onnx") onnxBytes else "x".toByteArray()) }
            }
        }
        val m = servingManager(filesDir, archive)

        lateinit var job: Job
        job = launch(start = CoroutineStart.LAZY) {
            m.download(TtsVoiceCatalog.byId("aishell3-16")) { job.cancel() }   // cancel from the very first progress tick
        }
        job.start()
        job.join()

        assertTrue(job.isCancelled)
        assertFalse(File(filesDir, "tts/$zhDirId").exists())   // unpack never ran
    }

    @Test
    fun `download writes an integrity manifest that verifies intact`() = runBlocking {
        val filesDir = tmp.newFolder("files-integrity")
        val m = servingManager(filesDir, zhArchiveBytes("new-onnx"))
        val voice = TtsVoiceCatalog.byId("aishell3-16")
        assertTrue(m.download(voice) { }.isSuccess)
        assertEquals(ModelIntegrity.INTACT, m.verifyIntegrity(voice))
    }

    @Test
    fun `legacy install is unverified until the first load records hashes`() = runBlocking {
        val filesDir = tmp.newFolder("files-legacy")
        val m = manager(filesDir)
        val voice = TtsVoiceCatalog.byId("aishell3-16")
        seedZhDir(filesDir)
        assertEquals(ModelIntegrity.UNVERIFIED, m.verifyIntegrity(voice))
        m.recordIntegrityIfMissing(voice)
        assertEquals(ModelIntegrity.INTACT, m.verifyIntegrity(voice))
        assertFalse(m.unverifiedKeptBefore(voice))
    }

    @Test
    fun `a changed model file reads as corrupt`() = runBlocking {
        val filesDir = tmp.newFolder("files-corrupt")
        val m = manager(filesDir)
        val voice = TtsVoiceCatalog.byId("aishell3-16")
        seedZhDir(filesDir)
        m.recordIntegrityIfMissing(voice)
        File(filesDir, "tts/$zhDirId/model.onnx").writeText("corrupted")
        assertEquals(ModelIntegrity.CORRUPT, m.verifyIntegrity(voice))
    }

    @Test
    fun `guard files adapter verifies and deletes the selected voice dir`() = runBlocking {
        val filesDir = tmp.newFolder("files-adapter")
        val m = manager(filesDir)
        val voice = TtsVoiceCatalog.byId("aishell3-16")
        seedZhDir(filesDir)
        m.recordIntegrityIfMissing(voice)
        val files = m.guardFiles(voice)
        assertEquals(ModelIntegrity.INTACT, files.verifyIntegrity())
        assertFalse(files.unverifiedKeptBefore())
        files.delete()
        assertFalse(File(filesDir, "tts/$zhDirId").exists())
    }

    // An install from before archive revisions carry no mark, so it holds revision 1. Only a voice
    // whose archive moved on (a higher TtsVoice.archiveRevision) reads as outdated over it.
    @Test
    fun `a dir without a revision mark is outdated only for a voice whose archive moved on`() {
        val filesDir = tmp.newFolder("rev1")
        val m = manager(filesDir)
        seedZhDir(filesDir)
        val movedOn = TtsVoiceCatalog.byId("aishell3-16").copy(archiveRevision = 2)
        val current = TtsVoiceCatalog.byId("aishell3-32")
        assertTrue(m.isReady(movedOn))
        assertTrue(m.isOutdated(movedOn))
        assertTrue(m.isReady(current))
        assertFalse(m.isOutdated(current))
    }

    @Test
    fun `a voice that is not downloaded is never outdated`() {
        val m = manager(tmp.newFolder("rev2"))
        assertFalse(m.isOutdated(TtsVoiceCatalog.byId("aishell3-32")))
    }

    @Test
    fun `download over an old dir installs the new archive and marks it current`() = runBlocking {
        val filesDir = tmp.newFolder("rev3")
        seedZhDir(filesDir)
        val m = servingManager(filesDir, zhArchiveBytes("new-onnx"))
        val movedOn = TtsVoiceCatalog.byId("aishell3-16").copy(archiveRevision = 2)

        val result = m.download(movedOn) { }

        assertTrue(result.isSuccess)
        assertTrue(m.isReady(movedOn))
        assertFalse(m.isOutdated(movedOn))
        assertEquals("new-onnx", m.onnxFile(zhDirId)?.readText())
    }

    @Test
    fun `failed update keeps the old voice speaking and still outdated`() = runBlocking {
        val filesDir = tmp.newFolder("rev4")
        seedZhDir(filesDir)
        val archive = makeArchive(mapOf("top/tokens.txt" to "new-tokens"))   // incomplete
        val m = servingManager(filesDir, archive)
        val movedOn = TtsVoiceCatalog.byId("aishell3-16").copy(archiveRevision = 2)

        val result = m.download(movedOn) { }

        assertTrue(result.isFailure)
        assertTrue(m.isReady(movedOn))
        assertTrue(m.isOutdated(movedOn))
        assertEquals("old-onnx", File(filesDir, "tts/$zhDirId/model.onnx").readText())
    }

    @Test
    fun `successful download removes leftover backup dir and holds the new revision`() = runBlocking {
        val filesDir = tmp.newFolder("rev5")
        seedZhDir(filesDir)
        val leftoverOld = File(filesDir, "tts/$zhDirId.old").apply {
            mkdirs()
            File(this, "stale.txt").writeText("leftover")
        }
        val m = servingManager(filesDir, zhArchiveBytes("new-onnx"))
        val movedOn = TtsVoiceCatalog.byId("aishell3-16").copy(archiveRevision = 2)

        val result = m.download(movedOn) { }

        assertTrue(result.isSuccess)
        assertTrue(m.isReady(movedOn))
        assertFalse(m.isOutdated(movedOn))
        assertEquals("new-onnx", m.onnxFile(zhDirId)?.readText())
        assertFalse("leftover .old backup dir must be removed", leftoverOld.exists())
    }
}
