package com.dika.voice.asr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun `ALL holds the two Chinese archives, and byId resolves them`() {
        assertEquals(
            listOf(AsrModelSpec.SENSEVOICE_ZH, AsrModelSpec.PARAFORMER_ZH_SMALL),
            AsrModelSpec.ALL,
        )
        assertEquals(AsrModelSpec.SENSEVOICE_ZH, AsrModelSpec.byId(AsrModelSpec.SENSEVOICE_ZH.id))
        assertEquals(AsrModelSpec.PARAFORMER_ZH_SMALL, AsrModelSpec.byId(AsrModelSpec.PARAFORMER_ZH_SMALL.id))
        assertNull(AsrModelSpec.byId("gigaam-v3-ru"))
        assertNull(AsrModelSpec.byId("gigaam-v4-ru-en"))
        assertNull(AsrModelSpec.byId("canary-es"))
        assertNull(AsrModelSpec.byId("whisper-tiny"))
        assertNull(AsrModelSpec.byId(null))
    }

    @Test
    fun `runnable runs Paraformer-small by default and SenseVoice once it is installed`() {
        assertTrue(AsrModelSpec.runnable { false } === AsrModelSpec.PARAFORMER_ZH_SMALL)
        assertTrue(
            AsrModelSpec.runnable { it == AsrModelSpec.PARAFORMER_ZH_SMALL } ===
                AsrModelSpec.PARAFORMER_ZH_SMALL,
        )
        assertTrue(
            AsrModelSpec.runnable { it == AsrModelSpec.SENSEVOICE_ZH } === AsrModelSpec.SENSEVOICE_ZH,
        )
        assertTrue(
            AsrModelSpec.runnable { it == AsrModelSpec.SENSEVOICE_ZH || it == AsrModelSpec.PARAFORMER_ZH_SMALL } ===
                AsrModelSpec.SENSEVOICE_ZH,
        )
    }
}
