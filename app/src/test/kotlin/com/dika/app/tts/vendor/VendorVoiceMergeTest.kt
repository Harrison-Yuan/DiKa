package com.dika.app.tts.vendor

import com.dika.voice.core.VoiceGender
import com.dika.voice.tts.pack.VendorVoicePack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import java.io.File
import org.junit.Test

/**
 * 外部语音包导入的两条纯规则：同一模型只留一个音色、同一个包重复导入落到同一目录。
 *
 * 车机实测（RAGJ76 2026-12-23）：小团团包里 `xiaotuantuan` 与 `xiaotuantuandongtai` 的模型
 * 字节完全一致（同 MD5），后者是 SDK 出不了声的 3D 标签；导入两次还会在离线列表里堆出重名项。
 */
class VendorVoiceMergeTest {

    private fun voice(code: String, dir: String = "/pack") = VendorVoicePack(
        id = "multitts-vcstts-$code",
        engine = "vcstts",
        code = code,
        displayName = code,
        gender = VoiceGender.FEMALE,
        sampleRate = 24_000,
        packDir = File(dir),
        engineDir = File(dir, "vcstts"),
    )

    @Test fun `the same model under a 3d label collapses into the plain voice`() {
        val merged = mergeSameModelVoices(listOf(voice("xiaotuantuandongtai"), voice("xiaotuantuan"))) { "same" }
        assertEquals(listOf("xiaotuantuan"), merged.map { it.code })
    }

    @Test fun `distinct models stay distinct`() {
        val merged = mergeSameModelVoices(listOf(voice("a"), voice("b"))) { it.code }
        assertEquals(listOf("a", "b"), merged.map { it.code })
    }

    @Test fun `a plain label wins no matter which order the pack lists them in`() {
        val merged = mergeSameModelVoices(listOf(voice("x3d"), voice("x"))) { "same" }
        assertEquals(listOf("x"), merged.map { it.code })
    }

    @Test fun `nothing is invented when the pack is empty`() {
        assertEquals(emptyList<VendorVoicePack>(), mergeSameModelVoices(emptyList()) { "same" })
    }

    @Test fun `the pack signature ignores voice order but follows model bytes`() {
        val a = listOf(voice("a"), voice("b"))
        val digestA = mapOf("a" to "1", "b" to "2")
        val forward = vendorPackSignature(a) { digestA.getValue(it.code) }
        val backward = vendorPackSignature(a.reversed()) { digestA.getValue(it.code) }
        assertEquals(forward, backward)
        assertEquals(12, forward.length)

        val changed = vendorPackSignature(a) { if (it.code == "b") "different" else "1" }
        assertNotEquals(forward, changed)
    }
}
