package com.dika.voice.input

import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.util.Log

/**
 * Thin seam over the platform AEC effect so [AudioCapture] can enable it on the active
 * AudioRecord session and release it on teardown, with a graceful fall back to the playback
 * gate + text echo filter when the head unit does not provide the effect.
 */
interface AcousticEchoSession {
    fun release()
}

/**
 * Attaches Android's standard [AcousticEchoCanceler] to [record]'s audio session. Returns null
 * when the platform has no AEC (or creating/enabling it fails) so callers degrade instead of
 * crashing. All failures are swallowed: echo suppression is best-effort, recognition is not.
 */
@Suppress("TooGenericExceptionCaught") // platform audio effects throw vendor-specific RuntimeExceptions
fun attachAndroidAcousticEcho(record: AudioRecord): AcousticEchoSession? = try {
    attachAcousticEcho(record)
} catch (e: RuntimeException) {
    Log.w("AudioCapture", "platform AEC unavailable: ${e.message}")
    null
}

private fun attachAcousticEcho(record: AudioRecord): AcousticEchoSession? {
    val sessionId = record.audioSessionId
    if (sessionId == 0 || !AcousticEchoCanceler.isAvailable()) return null
    val effect = AcousticEchoCanceler.create(sessionId) ?: return null
    effect.enabled = true
    if (!effect.enabled) {
        runCatching { effect.release() }
        return null
    }
    return object : AcousticEchoSession {
        override fun release() {
            runCatching { effect.enabled = false }
            runCatching { effect.release() }
        }
    }
}
