package com.dika.voice.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.asr.AsrModelKind
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.AsrModelSpec

class AsrModelSpecTest {

    @Test
    fun `chinese specs point at the int8 archives and size their free-space budget`() {
        val sv = AsrModelSpec.SENSEVOICE_ZH
        assertEquals("sensevoice-zh", sv.id)
        assertEquals("sensevoice-zh", sv.dirName)
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
            sv.url,
        )
        // Not pinned: the archive lives upstream, so integrity comes from the hash recorded
        // after the first successful native load (AsrModelManager.recordIntegrityIfMissing).
        assertNull(sv.archiveSha256)
        assertEquals(155, sv.sizeMb)
        assertTrue(sv.requiredFreeBytes > sv.archiveBytes * 2)
        assertEquals(AsrModelKind.SENSE_VOICE, sv.kind)

        val small = AsrModelSpec.PARAFORMER_ZH_SMALL
        assertEquals("paraformer-zh-small", small.id)
        assertEquals("paraformer-zh-small", small.dirName)
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                "sherpa-onnx-paraformer-zh-small-2024-03-09.tar.bz2",
            small.url,
        )
        assertNull(small.archiveSha256)
        assertEquals(74, small.sizeMb)
        assertTrue(small.requiredFreeBytes > small.archiveBytes * 2)
        assertEquals(AsrModelKind.PARAFORMER, small.kind)
    }

    // No archive of this build may point at a foreign-model release: every URL is a k2-fsa asset.
    @Test
    fun `every spec is served from the upstream k2-fsa release`() {
        AsrModelSpec.ALL.forEach { spec ->
            assertTrue(spec.id, spec.url.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/"))
        }
    }

    @Test
    fun `whisper archive serves every language outside Chinese and English`() {
        val whisper = AsrModelSpec.WHISPER_MULTILINGUAL
        assertEquals("whisper-tiny", whisper.id)
        assertEquals("whisper-tiny", whisper.dirName)
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                "sherpa-onnx-whisper-tiny.tar.bz2",
            whisper.url,
        )
        assertNull(whisper.archiveSha256)
        assertEquals(111, whisper.sizeMb)
        assertTrue(whisper.requiredFreeBytes > whisper.archiveBytes * 2)
        assertEquals(AsrModelKind.WHISPER, whisper.kind)
    }

    @Test
    fun `ALL holds the two Chinese archives and Whisper, and byId resolves them`() {
        assertEquals(
            listOf(AsrModelSpec.SENSEVOICE_ZH, AsrModelSpec.PARAFORMER_ZH_SMALL, AsrModelSpec.WHISPER_MULTILINGUAL),
            AsrModelSpec.ALL,
        )
        assertEquals(AsrModelSpec.SENSEVOICE_ZH, AsrModelSpec.byId(AsrModelSpec.SENSEVOICE_ZH.id))
        assertEquals(AsrModelSpec.PARAFORMER_ZH_SMALL, AsrModelSpec.byId(AsrModelSpec.PARAFORMER_ZH_SMALL.id))
        assertEquals(AsrModelSpec.WHISPER_MULTILINGUAL, AsrModelSpec.byId(AsrModelSpec.WHISPER_MULTILINGUAL.id))
        assertNull(AsrModelSpec.byId("gigaam-v3-ru"))
        assertNull(AsrModelSpec.byId("gigaam-v4-ru-en"))
        assertNull(AsrModelSpec.byId("canary-es"))
        assertNull(AsrModelSpec.byId(null))
    }

    @Test
    fun `runnableForLanguage runs Paraformer-small by default and SenseVoice once it is installed`() {
        for (lang in listOf(VoiceLanguage.ZH, VoiceLanguage.EN)) {
            assertTrue(
                lang.name,
                AsrModelSpec.runnableForLanguage(lang) { false } === AsrModelSpec.PARAFORMER_ZH_SMALL,
            )
            assertTrue(
                lang.name,
                AsrModelSpec.runnableForLanguage(lang) { it == AsrModelSpec.PARAFORMER_ZH_SMALL } ===
                    AsrModelSpec.PARAFORMER_ZH_SMALL,
            )
            assertTrue(
                lang.name,
                AsrModelSpec.runnableForLanguage(lang) { it == AsrModelSpec.SENSEVOICE_ZH } ===
                    AsrModelSpec.SENSEVOICE_ZH,
            )
            assertTrue(
                lang.name,
                AsrModelSpec.runnableForLanguage(lang) {
                    it == AsrModelSpec.SENSEVOICE_ZH || it == AsrModelSpec.PARAFORMER_ZH_SMALL
                } === AsrModelSpec.SENSEVOICE_ZH,
            )
        }
        assertTrue(
            AsrModelSpec.runnableForLanguage(VoiceLanguage.RU) { true } === AsrModelSpec.WHISPER_MULTILINGUAL,
        )
    }

    @Test
    fun `upgradeForLanguage offers SenseVoice for the two interface languages only`() {
        assertTrue(AsrModelSpec.upgradeForLanguage(VoiceLanguage.ZH) === AsrModelSpec.SENSEVOICE_ZH)
        assertTrue(AsrModelSpec.upgradeForLanguage(VoiceLanguage.EN) === AsrModelSpec.SENSEVOICE_ZH)
        listOf(
            VoiceLanguage.RU,
            VoiceLanguage.ES,
            VoiceLanguage.PL,
            VoiceLanguage.DE,
            VoiceLanguage.KK,
            VoiceLanguage.UZ,
        ).forEach { lang ->
            assertNull(lang.name, AsrModelSpec.upgradeForLanguage(lang))
        }
    }

    @Test
    fun `forLanguage maps ZH and EN to the bilingual paraformer and every other language to Whisper`() {
        assertEquals(AsrModelSpec.PARAFORMER_ZH_SMALL, AsrModelSpec.forLanguage(VoiceLanguage.ZH))
        assertEquals(AsrModelSpec.PARAFORMER_ZH_SMALL, AsrModelSpec.forLanguage(VoiceLanguage.EN))
        listOf(
            VoiceLanguage.RU,
            VoiceLanguage.ES,
            VoiceLanguage.PL,
            VoiceLanguage.RO,
            VoiceLanguage.UK,
            VoiceLanguage.KK,
            VoiceLanguage.UZ,
            VoiceLanguage.AR,
            VoiceLanguage.DE,
            VoiceLanguage.TR,
        ).forEach { lang ->
            assertEquals(lang.name, AsrModelSpec.WHISPER_MULTILINGUAL, AsrModelSpec.forLanguage(lang))
        }
    }
}
