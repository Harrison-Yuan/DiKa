package com.dika.voice.asr

import android.content.Context
import com.dika.voice.models.ModelIntegrity
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import com.dika.voice.asr.AsrModelKind
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.AsrModelSpec

/** The known-good hashes a tripped load guard checks before it lets the model be deleted. */
class AsrModelIntegrityTest {

    @get:Rule val tmp = TemporaryFolder()

    private val modelDirName = AsrModelSpec.PARAFORMER_ZH_SMALL.dirName

    private fun manager(
        filesDir: File,
        spec: AsrModelSpec = AsrModelSpec.PARAFORMER_ZH_SMALL,
    ): AsrModelManager {
        val ctx = mockk<Context>()
        every { ctx.filesDir } returns filesDir
        every { ctx.cacheDir } returns filesDir
        return AsrModelManager(ctx, OkHttpClient(), usableSpace = { Long.MAX_VALUE }, spec = spec)
    }

    /** The files as an install from before the hashes has them: no sha256 records. */
    private fun install(name: String): Pair<File, AsrModelManager> {
        val filesDir = tmp.newFolder(name)
        File(filesDir, "asr/$modelDirName").apply { mkdirs() }.let { dir ->
            File(dir, "model.int8.onnx").writeText("onnx-bytes")
            File(dir, "tokens.txt").writeText("tokens")
        }
        File(filesDir, "asr/silero_vad.onnx").writeText("vad-bytes")
        return filesDir to manager(filesDir)
    }

    /** Both kinds of files loaded once: every hash recorded. */
    private fun recorded(name: String): Pair<File, AsrModelManager> = runBlocking {
        install(name).also { (_, m) ->
            m.recordIntegrityIfMissing(model = true)
            m.recordIntegrityIfMissing(model = false)
        }
    }

    @Test fun `an install older than the hashes is unverified until both kinds of files load`() = runBlocking {
        val (_, m) = install("legacy")
        assertEquals(ModelIntegrity.UNVERIFIED, m.verifyIntegrity())
        m.recordIntegrityIfMissing(model = true)
        assertEquals(ModelIntegrity.UNVERIFIED, m.verifyIntegrity())   // the VAD has not loaded yet
        m.recordIntegrityIfMissing(model = false)
        assertEquals(ModelIntegrity.INTACT, m.verifyIntegrity())
    }

    @Test fun `each changed or missing file verifies corrupt`() = runBlocking {
        val changes = listOf<Pair<String, (File) -> Unit>>(
            // Same length, other bytes: what a power cut leaves of blocks that never hit flash.
            "model bytes" to { d -> File(d, "asr/$modelDirName/model.int8.onnx").writeText("onnx-bytez") },
            "tokens bytes" to { d -> File(d, "asr/$modelDirName/tokens.txt").writeText("tokenz") },
            "vad bytes" to { d -> File(d, "asr/silero_vad.onnx").writeText("vad-bytez") },
            "vad gone" to { d -> File(d, "asr/silero_vad.onnx").delete() },
            "model emptied" to { d -> File(d, "asr/$modelDirName/model.int8.onnx").writeText("") },
        )
        changes.forEachIndexed { i, (label, change) ->
            val (dir, m) = recorded("corrupt$i")
            change(dir)
            assertEquals(label, ModelIntegrity.CORRUPT, m.verifyIntegrity())
        }
    }

    @Test fun `no files at all verify corrupt`() = runBlocking {
        assertEquals(ModelIntegrity.CORRUPT, manager(tmp.newFolder("empty")).verifyIntegrity())
    }

    @Test fun `recording never replaces an existing hash`() = runBlocking {
        val (dir, m) = recorded("keep")
        File(dir, "asr/$modelDirName/model.int8.onnx").writeText("onnx-bytez")
        m.recordIntegrityIfMissing(model = true)
        assertEquals(ModelIntegrity.CORRUPT, m.verifyIntegrity())
    }

    @Test fun `the unverified mark is cleared by a recorded hash and by delete`() = runBlocking {
        val (dir, m) = install("mark")
        m.markUnverifiedKept()
        assertTrue(m.unverifiedKeptBefore())
        m.recordIntegrityIfMissing(model = true)
        assertFalse(m.unverifiedKeptBefore())
        m.markUnverifiedKept()
        m.delete()
        assertFalse(m.unverifiedKeptBefore())
        assertFalse(File(dir, "asr/silero_vad.onnx.sha256").exists())
        assertFalse(File(dir, "asr/$modelDirName").exists())
    }

    // With the hashes already recorded, the kept mark clears only once both the recognizer and the
    // VAD loaded in one process: a recognizer that loads cannot clear the mark of a crashing VAD.
    @Test fun `the kept mark clears only after both kinds of files loaded`() = runBlocking {
        val (dir, _) = recorded("mark-intact")
        val m = manager(dir)            // a new process
        m.markUnverifiedKept()
        m.recordIntegrityIfMissing(model = true)
        assertTrue(m.unverifiedKeptBefore())
        m.recordIntegrityIfMissing(model = false)
        assertFalse(m.unverifiedKeptBefore())
    }

    @Test fun `the dump names which hashes exist`() = runBlocking {
        val (_, m) = install("dump")
        assertEquals("model=no vad=no unverified_kept=false", m.manifestState())
        m.recordIntegrityIfMissing(model = true)
        assertEquals("model=yes vad=no unverified_kept=false", m.manifestState())
    }

    @Test fun `sha256 is the standard digest`() {
        val f = tmp.newFile("abc.txt").apply { writeText("abc") }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AsrModelManager.sha256(f))
    }

    // Every archive this build ships is a single-model one: model.int8.onnx + tokens.txt.
    @Test fun `the kind of each spec decides only the recognizer config, not the file set`() {
        assertEquals(AsrModelKind.PARAFORMER, manager(tmp.newFolder("files-kind")).modelKind())
        assertEquals(
            AsrModelKind.SENSE_VOICE,
            manager(tmp.newFolder("files-sense"), AsrModelSpec.SENSEVOICE_ZH).modelKind(),
        )
    }
}
