package com.dika.app.tts.vendor

import com.dika.voice.core.VoiceGender
import com.dika.voice.tts.pack.VendorVoicePack
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VcsPcmTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `pcm16 little endian is converted to float samples`() {
        val bytes = byteArrayOf(
            0x00, 0x40, // 0x4000 = 16384 -> 0.5
            0x00, 0x80.toByte(), // -32768 -> -1.0
            0xFF.toByte(), 0x7F, // 32767 -> ~1.0
            0x00, 0x00, // 0
        )
        val pcm = VcsPcm.pcm16ToFloat(bytes)
        assertEquals(4, pcm.size)
        assertEquals(0.5f, pcm[0], 0.0001f)
        assertEquals(-1f, pcm[1], 0.0001f)
        assertEquals(1f, pcm[2], 0.0001f)
        assertEquals(0f, pcm[3], 0.0001f)
    }

    @Test
    fun `truncated or odd buffers never read past the declared byte count`() {
        val pcm = VcsPcm.pcm16ToFloat(byteArrayOf(0x00, 0x40, 0x7F), count = 2)
        assertArrayEquals(floatArrayOf(0.5f), pcm, 0.0001f)
        assertTrue(VcsPcm.pcm16ToFloat(byteArrayOf(0x00), count = 1).isEmpty())
    }

    @Test
    fun `vcs pack validator requires a non-empty acoustic model under the engine dir`() {
        val engineDir = tmp.newFolder("vcstts")
        val voice = VendorVoicePack(
            id = "multitts-vcstts-xiaotuantuan",
            engine = "vcstts",
            code = "xiaotuantuan",
            displayName = "小团团",
            gender = VoiceGender.FEMALE,
            sampleRate = 24000,
            packDir = tmp.root,
            engineDir = engineDir,
        )
        assertFalse(VcsPackValidator.hasVoice(voice))

        val model = File(engineDir, "acoustic/xiaotuantuan").apply {
            parentFile!!.mkdirs()
            writeText("model")
        }
        assertTrue(VcsPackValidator.hasVoice(voice))

        model.writeText("")
        assertFalse(VcsPackValidator.hasVoice(voice))

        assertFalse(VcsPackValidator.hasVoice(voice.copy(engine = "bdetts")))
    }
}
