package com.dika.app.tts.vendor

/** 厂商 SDK 输出 PCM16 little-endian 单声道；转成现有 TtsEngine.playPcm 使用的 FloatArray。 */
object VcsPcm {
    fun pcm16ToFloat(buffer: ByteArray, count: Int = buffer.size): FloatArray {
        val safeCount = count.coerceIn(0, buffer.size)
        val frames = safeCount / 2
        val out = FloatArray(frames)
        for (i in 0 until frames) {
            val lo = buffer[i * 2].toInt() and 0xFF
            val hi = buffer[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            out[i] = sample / 32768f
        }
        return out
    }
}
