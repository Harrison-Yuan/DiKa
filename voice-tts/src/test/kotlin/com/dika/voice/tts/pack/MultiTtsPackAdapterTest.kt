package com.dika.voice.tts.pack

import android.content.Context
import com.dika.voice.core.VoiceGender
import com.dika.voice.tts.TtsModelKind
import com.dika.voice.tts.TtsModelManager
import io.mockk.every
import io.mockk.mockk
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MultiTtsPackAdapterTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun resource(path: String): String =
        javaClass.classLoader!!.getResourceAsStream(path)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun copyFixture(name: String, target: File): File {
        val dir = target.apply { mkdirs() }
        listOf("config.yaml", "engines.yaml").forEach { file ->
            File(dir, file).writeText(resource("multitts/$name/$file"))
        }
        return dir
    }

    private fun seedSherpaModel(root: File) {
        val model = File(root, "sherpa/melo-zh").apply { mkdirs() }
        File(model, "model.onnx").writeText("onnx-bytes")
        File(model, "tokens.txt").writeText("tokens")
        File(model, "lexicon.txt").writeText("lexicon")
        File(model, "phone.fst").writeText("phone")
        File(model, "date.fst").writeText("date")
        File(model, "number.fst").writeText("number")
        File(model, "dict").apply { mkdirs() }
        File(model, "dict/jieba.dict.utf8").writeText("词 100 n")
        File(model, "espeak-ng-data").apply { mkdirs() }
        File(model, "espeak-ng-data/phontab").writeText("x")
    }

    private fun zipOf(sourceDir: File, zip: File) {
        val root = sourceDir.toPath()
        ZipOutputStream(zip.outputStream()).use { out ->
            sourceDir.walkTopDown().filter { it.isFile }.forEach { file ->
                val entryName = root.relativize(file.toPath()).toString().replace(File.separatorChar, '/')
                out.putNextEntry(ZipEntry(entryName))
                file.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
    }

    @Test
    fun `real community xiaotuantuan pack is recognised and its vcstts voices are exposed as vendor packs`() {
        val root = copyFixture("xiaotuantuan", tmp.newFolder("xiaotuantuan"))
        File(root, "vcstts/acoustic").mkdirs()
        File(root, "vcstts/acoustic/xiaotuantuan").writeText("vcs-model")
        File(root, "vcstts/acoustic/xiaotuantuandongtai").writeText("vcs-model")
        val adapter = MultiTtsPackAdapter()
        assertTrue(adapter.matches(root))

        val result = adapter.read(root)

        assertEquals(MultiTtsPackAdapter.FORMAT_ID, result.formatId)
        assertTrue(result.packs.isEmpty())
        assertTrue(result.unsupported.isEmpty())
        assertEquals(2, result.vendorPacks.size)
        val first = result.vendorPacks.first()
        assertEquals("vcstts", first.engine)
        assertEquals("xiaotuantuan", first.code)
        assertEquals("小团团", first.displayName)
        assertEquals(VoiceGender.FEMALE, first.gender)
        assertEquals(24000, first.sampleRate)
        assertEquals("multitts-vcstts-xiaotuantuan", first.id)
        assertEquals(File(root, "vcstts").canonicalFile, first.engineDir)
    }

    @Test
    fun `unadapted vendor engine is still reported as unsupported`() {
        val root = copyFixture("xiaotuantuan", tmp.newFolder("bdetts"))
        File(root, "config.yaml").writeText(
            File(root, "config.yaml").readText() + """
            bdetts:
            - !!org.nobody.multitts.tts.speaker.Speaker
              code: doubao
              name: 豆包
              gender: 0
              sampleRate: 24000
            """.trimIndent(),
        )
        File(root, "vcstts/acoustic").mkdirs()
        File(root, "vcstts/acoustic/xiaotuantuan").writeText("vcs-model")
        File(root, "vcstts/acoustic/xiaotuantuandongtai").writeText("vcs-model")

        val result = MultiTtsPackAdapter().read(root)

        assertEquals(2, result.vendorPacks.size)
        val unsupported = result.unsupported.single()
        assertEquals("bdetts", unsupported.engine)
        assertEquals(1, unsupported.voiceCount)
        assertTrue(unsupported.reason.contains("bdetts"))
    }

    @Test
    fun `sherpa pack converts every speaker to a VoicePack that passes the on-disk layout check`() {
        val root = copyFixture("sherpa", tmp.newFolder("sherpa"))
        seedSherpaModel(root)
        val adapter = MultiTtsPackAdapter()

        val result = adapter.read(root)

        assertTrue(result.unsupported.toString(), result.unsupported.isEmpty())
        assertEquals(2, result.packs.size)
        val first = result.packs.first()
        val pack = first.pack
        assertEquals("multitts-melo-zh", pack.id)
        assertEquals("晓晓", pack.displayName)
        assertEquals(VoiceGender.FEMALE, pack.gender)
        assertEquals(TtsModelKind.VITS_LEXICON, pack.kind)
        assertEquals("multitts-sherpa-melo-zh", pack.modelDirId)
        assertEquals(0, pack.speakerId)
        assertEquals(setOf("zh"), pack.languages)
        assertTrue(pack.sizeMb >= 1)
        assertEquals("model.onnx", pack.frontend.model)
        assertEquals("tokens.txt", pack.frontend.tokens)
        assertEquals("lexicon.txt", pack.frontend.lexicon)
        assertEquals("dict", pack.frontend.dictDir)
        assertEquals("espeak-ng-data", pack.frontend.dataDir)
        assertEquals(listOf("phone.fst", "date.fst", "number.fst"), pack.frontend.fsts)
        assertEquals(1, result.packs.last().pack.speakerId)

        // The converted pack is directly loadable through the M1 model-family contract.
        assertTrue(
            com.dika.voice.tts.TtsFamilyRegistry.Default.familyFor(pack.kind).hasLayout(first.sourceDir, pack),
        )
        val filesDir = tmp.newFolder("tts-files")
        first.sourceDir.copyRecursively(File(filesDir, "tts/${pack.modelDirId}"), overwrite = true)
        val ctx = mockk<Context>()
        every { ctx.filesDir } returns filesDir
        every { ctx.cacheDir } returns filesDir
        assertTrue(TtsModelManager(ctx, OkHttpClient()).isReady(pack))
    }

    @Test
    fun `zip import reads the same pack and rejects path traversal entries`() {
        val root = copyFixture("xiaotuantuan", tmp.newFolder("zip-src"))
        File(root, "vcstts/acoustic").mkdirs()
        File(root, "vcstts/acoustic/xiaotuantuan").writeText("vcs-model")
        File(root, "vcstts/acoustic/xiaotuantuandongtai").writeText("vcs-model")
        val zip = tmp.newFile("xiaotuantuan.zip")
        zipOf(root, zip)

        val work = tmp.newFolder("zip-work")
        val result = MultiTtsPackAdapter.readZip(zip, work)
        assertEquals(2, result.vendorPacks.size)

        // A malicious entry must never be written outside the extraction root.
        val evil = tmp.newFile("evil.zip")
        ZipOutputStream(evil.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("../escaped.txt"))
            out.write("evil".toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("ok.txt"))
            out.write("ok".toByteArray())
            out.closeEntry()
        }
        val outDir = tmp.newFolder("zip-evil-out")
        PackArchive.extractZip(evil, outDir)
        assertTrue(File(outDir, "ok.txt").isFile)
        assertFalse(File(outDir.parentFile, "escaped.txt").exists())
    }

    @Test
    fun `sherpa pack with an unreleased model family is reported instead of silently imported`() {
        val root = copyFixture("sherpa", tmp.newFolder("matcha"))
        val model = File(root, "sherpa/melo-zh").apply { mkdirs() }
        File(model, "model.onnx").writeText("onnx")
        File(model, "hifigan.onnx").writeText("vocoder")
        File(model, "tokens.txt").writeText("tokens")
        File(model, "README.md").writeText("matcha-tts model")
        File(model, "lexicon.txt").writeText("lexicon")

        val result = MultiTtsPackAdapter().read(root)

        assertTrue(result.packs.isEmpty())
        assertEquals(2, result.unsupported.size)
        assertTrue(result.unsupported.first().reason.contains("matcha"))
    }

    @Test
    fun `flow style yaml from newer pack tools is parsed`() {
        val root = tmp.newFolder("flow")
        File(root, "engines.yaml").writeText("engines: [{code: sherpa, name: Sherpa, type: inner}]")
        File(root, "config.yaml").writeText(
            """
            sherpa:
            - {code: flow-voice, name: Flow, gender: 1, locale: en-US, param: '{"modelDir":"flow","speakerId":0}'}
            """.trimIndent(),
        )
        val model = File(root, "sherpa/flow").apply { mkdirs() }
        File(model, "model.onnx").writeText("onnx")
        File(model, "tokens.txt").writeText("tokens")
        File(model, "lexicon.txt").writeText("lexicon")
        File(model, "phone.fst").writeText("f")
        File(model, "date.fst").writeText("f")
        File(model, "number.fst").writeText("f")

        val result = MultiTtsPackAdapter().read(root)

        val pack = result.packs.single().pack
        assertEquals("Flow", pack.displayName)
        assertEquals(VoiceGender.MALE, pack.gender)
        assertEquals(setOf("en"), pack.languages)
        assertEquals("multitts-sherpa-flow", pack.modelDirId)
    }
}
