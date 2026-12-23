package com.dika.app.tts.vendor

import com.dika.voice.tts.pack.VendorVoicePack
import java.io.File

/** 校验解包目录确实是完整的 VCS 音色目录；导入阶段无需加载 native 库。 */
object VcsPackValidator {
    fun hasVoice(voice: VendorVoicePack): Boolean {
        if (voice.engine != "vcstts") return false
        val acoustic = VendorVcsRuntime.acousticFile(voice)
        return acoustic.isFile && acoustic.length() > 0
    }
}
