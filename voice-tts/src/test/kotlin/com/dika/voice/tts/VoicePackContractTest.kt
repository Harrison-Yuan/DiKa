package com.dika.voice.tts

import com.dika.voice.core.VoiceGender
import com.dika.voice.core.VoiceLanguage
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VoicePackContractTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `builtin voices are pack descriptors on the shared contract`() {
        assertEquals(5, BuiltinVoicePacks.ALL.size)
        BuiltinVoicePacks.ALL.forEach { pack ->
            assertEquals(TtsModelKind.VITS_LEXICON, pack.kind)
            assertEquals(listOf(1, 6, 16, 32, 69), pack.speakerIds)
            assertEquals(pack.id, "aishell3-${pack.speakerId}")
            assertTrue("${pack.id} has a display name", pack.displayName.isNotBlank())
            assertEquals(VoiceFrontend(), pack.frontend)
        }
    }

    @Test
    fun `registry resolves builtin families and accepts new plugins`() {
        val registry = TtsFamilyRegistry()
        assertTrue(registry.familyFor(TtsModelKind.VITS_LEXICON) is VitsLexiconFamily)
        assertNotNull(registry.find(TtsModelKind.VITS_LEXICON))

        val customKind = TtsModelKind("custom_family")
        registry.register(
            object : TtsModelFamily {
                override val kind = customKind
                override fun requiredFiles(pack: VoicePack): List<String> = listOf("tokens.txt")
                override fun buildModelConfig(
                    pack: VoicePack,
                    dir: File,
                    onnx: File,
                    liveliness: Int,
                ): OfflineTtsModelConfig = error("not exercised by this test")
            },
        )
        assertEquals(customKind, registry.familyFor(customKind).kind)

        val unknown = TtsModelKind("unknown")
        try {
            registry.familyFor(unknown)
            fail("expected an unregistered kind to fail loudly")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("unknown"))
        }
    }

    @Test
    fun `vits family derives required files from default frontend and pack overrides`() {
        val family = VitsLexiconFamily()
        val pack = TtsVoiceCatalog.byId("aishell3-1")

        assertEquals(
            listOf("tokens.txt", "lexicon.txt", "phone.fst", "date.fst", "number.fst"),
            family.requiredFiles(pack),
        )
        assertEquals(listOf("phone.fst", "date.fst", "number.fst"), family.ruleFstFiles(pack))
        assertEquals("lexicon.txt", family.lexiconFile(pack))
        assertEquals("dict", family.dictDir(pack))

        val override = pack.copy(
            frontend = VoiceFrontend(
                model = "custom.onnx",
                tokens = "toks.txt",
                lexicon = "lex.txt",
                dictDir = "words",
                fsts = listOf("num.fst"),
            ),
        )
        assertEquals(listOf("toks.txt", "lex.txt", "num.fst"), family.requiredFiles(override))
        assertEquals(listOf("num.fst"), family.ruleFstFiles(override))
        assertEquals("lex.txt", family.lexiconFile(override))
        assertEquals("words", family.dictDir(override))
    }

    @Test
    fun `vits family validates the on-disk layout and filters missing rule fsts`() {
        val family = VitsLexiconFamily()
        val pack = TtsVoiceCatalog.byId("aishell3-16")
        val dir = tmp.newFolder("pack")
        assertFalse(family.hasLayout(dir, pack))

        File(dir, "model.onnx").writeText("x")
        File(dir, "tokens.txt").writeText("t")
        File(dir, "lexicon.txt").writeText("l")
        assertFalse(family.hasLayout(dir, pack))

        File(dir, "phone.fst").writeText("f")
        File(dir, "number.fst").writeText("f")
        assertFalse(family.hasLayout(dir, pack))
        assertEquals(
            listOf(File(dir, "phone.fst").absolutePath, File(dir, "number.fst").absolutePath),
            family.ruleFsts(pack, dir).split(','),
        )

        File(dir, "date.fst").writeText("f")
        assertTrue(family.hasLayout(dir, pack))
    }

    @Test
    fun `voice repository is the selection and migration source of truth`() {
        val repo = VoiceRepository()
        assertEquals(5, repo.all.size)
        assertEquals("aishell3-1", repo.byId("aishell3-1").id)
        assertEquals("aishell3-1", repo.byId("aishell3-m").id)
        assertEquals("aishell3-1", repo.byId("garbage").id)
        assertEquals("aishell3-1", repo.defaultFor(VoiceLanguage.EN).id)

        assertEquals(
            listOf("aishell3-1", "aishell3-6", "aishell3-16"),
            repo.byGender(VoiceGender.FEMALE).map { it.id },
        )
        assertEquals(
            listOf("aishell3-32", "aishell3-69"),
            repo.byGender(VoiceGender.MALE, VoiceLanguage.ZH).map { it.id },
        )
        assertTrue(repo.byGender(VoiceGender.MALE, VoiceLanguage.EN).isEmpty())

        val female = repo.byId("aishell3-1")
        assertEquals("aishell3-32", repo.counterpart(female).id)
        assertEquals("aishell3-32", repo.counterpart(female, VoiceLanguage.ZH).id)
        assertEquals(5, repo.archiveSiblings(female).size)
    }

    @Test
    fun `voice repository merges imported packs with builtin ones`() {
        val imported = VoicePack(
            id = "local-ru-1",
            labelRes = 0,
            url = "",
            gender = VoiceGender.MALE,
            modelDirId = "local-ru-1",
            speakerId = 0,
            sizeMb = 12,
            kind = TtsModelKind("custom"),
            languages = setOf("ru"),
            displayName = "Локальный голос",
        )
        val repo = VoiceRepository(imported = listOf(imported))

        assertEquals(6, repo.all.size)
        assertEquals(imported, repo.byId("local-ru-1"))
        assertEquals(listOf("local-ru-1"), repo.byGender(VoiceGender.MALE, VoiceLanguage.RU).map { it.id })
        assertEquals("aishell3-1", repo.defaultFor(VoiceLanguage.RU).id)
    }
}
