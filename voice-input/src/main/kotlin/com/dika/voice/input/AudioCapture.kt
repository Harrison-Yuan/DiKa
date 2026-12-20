package com.dika.voice.input

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.onCompletion
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Microphone capture for listen windows and the always-on wake stream.
 *
 * Owns only the microphone/AudioRecord lifecycle and platform AEC. Background-media ducking is a
 * session policy and lives in [MediaDuck]; callers duck before opening a listen session and restore
 * on teardown.
 */
class AudioCapture(
    private val audioManager: AudioManager,
    // Test seam: platform AEC attachment for the active AudioRecord session.
    private val aecFactory: (AudioRecord) -> AcousticEchoSession? = ::attachAndroidAcousticEcho,
    /** Diagnostics sink for the active echo-suppression mode (true = platform AEC). */
    private val onAecMode: (Boolean) -> Unit = {},
) {

    companion object {
        private const val SAMPLE_RATE = 16000
        // 100 ms of mono PCM16 @ 16 kHz. Reading in small fixed chunks (not minBuf/2 ~ 500 ms) gives
        // the recognizer ~10 partials/sec, which is what makes early-fire feel instant.
        private const val READ_CHUNK = 1600
        const val READ_CHUNK_MS = READ_CHUNK * 1000L / SAMPLE_RATE
        // Frames spoken while a cloud recognition request runs wait here (trySend drops the
        // newest once it is full): 15 s outlasts the 10 s request cap plus the VAD's closing
        // silence. The default of 64 frames held only 6.4 s.
        const val CAPTURE_BUFFER_FRAMES = 150
        // VOICE_COMMUNICATION first: it is the source Android routes through the platform
        // AEC/NS chain, so the standard AcousticEchoCanceler has the best chance to be active.
        // VOICE_RECOGNITION and the rest stay as fallbacks for head units with no voip path.
        private val SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,  // 7
            MediaRecorder.AudioSource.VOICE_RECOGNITION,    // 6
            MediaRecorder.AudioSource.MIC,                  // 1
            MediaRecorder.AudioSource.UNPROCESSED,          // 9
            MediaRecorder.AudioSource.DEFAULT,              // 0
        )
        // Only one thing holds the microphone at a time. A listen window is that owner, and the
        // always-on wake stream yields to it; the window waits a bounded beat for the handover so
        // the two AudioRecords never compete (the wake loop notices in its 100 ms read chunks).
        const val WAKE_HANDOVER_WAIT_MS = 400L
        private const val WAKE_POLL_MS = 20L
        private const val TAG = "AudioCapture"
    }

    /** True while this capture session has the platform AEC effect enabled. VoiceController uses
     *  it to let frames through during TTS playback (the AEC removes the agent's own voice);
     *  false keeps the conservative playback gate + [SelfEchoFilter] fallback. */
    @Volatile
    var aecActive: Boolean = false
        private set

    // Live listen windows. The wake stream reads this to know the mic is spoken for and ends itself.
    private val micWindows = AtomicInteger(0)

    // Set while a wakeSession() holds an AudioRecord, so captureSession can wait for the handover.
    private val wakeActive = AtomicBoolean(false)

    // Serialises "a window claimed the mic" with "the wake stream claimed the mic". Without it the two
    // checks below can each read the other's flag as free — captureSession increments before it ever
    // looks at wakeActive, and wakeSession reads micWindows before it sets its own flag — and both
    // streams open an AudioRecord on one input, which on DiLink means one of them silently gets zeros.
    private val micLock = Any()

    // No caller-side endpointing: end-of-speech is decided by the recognizer's VAD, not
    // an energy/silence heuristic here. The old RMS gate closed the window ~800 ms in if the user
    // hadn't started talking loudly yet, cutting them off mid-phrase. [maxMs] is only a safety
    // backstop so the mic can't stay open forever (e.g. continuous noise with no VAD endpoint).
    // [mark] runs on the capture thread right after each read, with the samples just read, so it
    // describes the moment the audio was captured -- frames can wait in the channel while the
    // consumer blocks (a decode).
    fun <T> captureSession(maxMs: Long = 8000, mark: (ShortArray) -> T): Flow<MicFrame<T>> = callbackFlow {
        // Claim the mic before touching the audio focus: the wake stream polls this count and lets
        // the record go, and two AudioRecords on the same input would either fail to init or fight
        // over the samples. Counted, because a follow-up listen window can open before the last closes.
        synchronized(micLock) { micWindows.incrementAndGet() }
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE) // ~0.5s

        awaitWakeHandover()
        val record = openRecord(minBuf) ?: run {
            close(IllegalStateException("mic unavailable"))
            return@callbackFlow
        }

        // Release the already-initialized AudioRecord and abandon focus if requestAudioFocus or
        // startRecording throw (otherwise both resources leak because awaitClose is not registered yet).
        try {
            audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            record.startRecording()
        } catch (t: Throwable) {
            runCatching { record.release() }
            runCatching { audioManager.abandonAudioFocus(null) }
            close(t)
            return@callbackFlow
        }

        // Standard platform AEC is the first line of echo suppression; when the head unit
        // lacks it (or enabling fails), aecActive stays false and the controller keeps its
        // playback gate + SelfEchoFilter fallback.
        val aec = runCatching { aecFactory(record) }.getOrNull()
        aecActive = aec != null
        onAecMode(aec != null)
        Log.i(TAG, "echo cancellation: ${if (aec != null) "platform AEC enabled" else "platform AEC unavailable; software fallback"}")

        val worker = thread(name = "voice-capture") {
            val buf = ShortArray(READ_CHUNK)
            val start = System.nanoTime()
            try {
                while (!isClosedForSend) {
                    val n = record.read(buf, 0, buf.size)
                    if (n > 0) buf.copyOf(n).let { pcm -> trySend(MicFrame(pcm, mark(pcm))) }
                    if ((System.nanoTime() - start) / 1_000_000 >= maxMs) break
                }
            } finally {
                close()
            }
        }

        awaitClose {
            runCatching { aec?.release() }
            aecActive = false
            runCatching { record.stop() }
            runCatching { record.release() }
            runCatching { audioManager.abandonAudioFocus(null) }
            worker.interrupt()
        }
    }
        .buffer(CAPTURE_BUFFER_FRAMES)
        // The window gives the mic back on every exit path — end of the listen window, a mic that
        // never opened, a cancelled collector — including the early returns that never reach
        // awaitClose. onCompletion runs exactly once per collection.
        .onCompletion { micWindows.decrementAndGet() }

    /**
     * The always-on wake capture: microphone frames with no audio focus.
     *
     * A listen window (push-to-talk, the steering-wheel key) owns the mic and the volume, so this
     * flow ends by itself the moment one opens; the caller restarts it once the window is gone.
     *
     * Cold and single-subscriber: a second collection while one is live returns nothing rather than
     * opening a competing AudioRecord.
     */
    fun wakeSession(): Flow<ShortArray> = callbackFlow {
        // Both halves of the claim under one lock, atomically: a window that lands between "is the mic
        // free" and "I own the wake stream" would otherwise be missed by both sides at once.
        val owns = synchronized(micLock) {
            micWindows.get() == 0 && wakeActive.compareAndSet(false, true)
        }
        if (!owns) {
            close()
            return@callbackFlow
        }
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE)
        val record = openRecord(minBuf) ?: run {
            Log.w(TAG, "wakeSession: mic unavailable")
            wakeActive.set(false)
            close()
            return@callbackFlow
        }
        val worker = thread(name = "wake-capture") {
            val buf = ShortArray(READ_CHUNK)
            try {
                record.startRecording()
                while (!isClosedForSend && micWindows.get() == 0) {
                    val n = record.read(buf, 0, buf.size)
                    if (n > 0) trySend(buf.copyOf(n))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "wakeSession: stopped: ${t.javaClass.simpleName}")
            } finally {
                runCatching { record.stop() }
                close()
            }
        }
        awaitClose {
            runCatching { record.release() }
            worker.interrupt()
            wakeActive.set(false)
        }
    }

    /** Bounded wait for [wakeSession] to hand the mic over after a window claimed it. */
    private suspend fun awaitWakeHandover() {
        var waited = 0L
        while (wakeActive.get() && waited < WAKE_HANDOVER_WAIT_MS) {
            delay(WAKE_POLL_MS)
            waited += WAKE_POLL_MS
        }
        if (waited > 0) {
            Log.i(TAG, "captureSession: waited ${waited}ms for the wake stream to release the mic")
        }
    }

    private fun openRecord(minBuf: Int): AudioRecord? {
        for (src in SOURCES) {
            val r = runCatching {
                AudioRecord(src, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
            }.getOrNull()
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED) return r
            r?.release()
        }
        return null
    }
}

/** One mic read and the caller's [AudioCapture.captureSession] mark taken when it was captured. */
class MicFrame<T>(val pcm: ShortArray, val mark: T)
