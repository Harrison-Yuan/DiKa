package com.dika.app.tts.vendor

import android.content.Context
import com.dika.voice.tts.pack.VendorVoicePack
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 进程内唯一一套 VCS 运行时。
 *
 * 车机日志（RAGJ76, 2026-12-23 23:34）：试听包内第一个音色成功，试听第二个音色返回空 PCM 之后，
 * 连第一个音色也永远返回空——因为每次试听都新建 [VcsEngine] 并在结束时 `nativeDestroy()`，
 * 讯飞/高德这套 SDK 是进程级单例，`nativeInit`/`nativeDestroy` 反复来一轮后就只剩回调 onEnd、
 * 不再吐数据。所以运行时只在首次合成时初始化一次，音色之间用 `nativeResetSpeaker` 切换。
 *
 * SDK 的 workspace/debug 目录也固定放在应用私有目录，而不是某个语音包里：那样一旦导入的包被
 * 删除或重导入，运行时的工作区就跟着消失了。
 */
@Singleton
class VendorVcsRuntime @Inject constructor(@ApplicationContext context: Context) {
    private val engine = VcsEngine(File(context.filesDir, "tts/multitts/.vcs"))

    /** 整段合成一个音色，返回 PCM16 单声道 float；空结果由调用方判为失败。 */
    fun synthesize(voice: VendorVoicePack, text: String, speed: Float = 50f, volume: Float = 50f): FloatArray {
        val chunks = mutableListOf<FloatArray>()
        engine.synthesize(VcsVoice(voice.code, acousticFile(voice)), text, speed, volume) { buffer, count ->
            chunks += VcsPcm.pcm16ToFloat(buffer, count)
        }
        val merged = FloatArray(chunks.sumOf { it.size })
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(merged, offset)
            offset += chunk.size
        }
        return merged
    }

    /** 打断当前合成（barge-in / 停止试听）：内核是阻塞调用，取消必须落到 native。 */
    fun cancel() = engine.cancel()

    companion object {
        /** MultiTTS vcstts 的音色模型路径约定：`<engineDir>/acoustic/<code>`。 */
        fun acousticFile(voice: VendorVoicePack): File = File(voice.engineDir, "acoustic/${voice.code}")
    }
}
