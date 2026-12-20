package com.dika.voice.input

import android.content.SharedPreferences
import android.media.AudioManager
import android.util.Log

/**
 * Owns the media-volume duck used by voice sessions, wake and automation speech.
 *
 * DiLink's media player ignores audio-focus ducking, so STREAM_MUSIC is lowered directly. Ducks
 * nest (session early-duck, per-window and per-reply ducks); only the outermost restore returns
 * the volume to what the user last chose, including an explicit command that lands mid-duck.
 * The pre-duck volume is persisted so a process death mid-session cannot leave media silent.
 */
class MediaDuck(
    private val audioManager: AudioManager,
    private val prefs: SharedPreferences? = null,
) {
    companion object {
        private const val TAG = "MediaDuck"
        const val DUCK_VOLUME_INDEX = 1

        /** Pre-duck media volume survives process death here; [restoreStuckDuck] reads it. */
        const val KEY_PRE_DUCK_VOLUME = "pre_duck_volume"
    }

    private var duckDepth = 0
    private var pendingRestore: Int? = null
    private val duckLock = Any()

    /**
     * Lowers background media so it does not drown out the speaker / force the user to shout into
     * the mic. Only acts when music is actually playing and louder than the duck target. Returns the
     * pre-duck volume to restore later, or null if nothing was changed (so [restoreMusic] is a no-op
     * and never bumps volume up unexpectedly).
     */
    fun duckMusic(): Int? = synchronized(duckLock) {
        if (!audioManager.isMusicActive) return null
        val saved = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        // Near-zero, not 15%: DiLink's MUSIC scale is 0..39, so 15% (~index 5) is still clearly
        // audible over the mic and over the agent's own replies (field defect APK 336). Index 1
        // keeps playback alive (position keeps advancing) while being effectively silent.
        val target = DUCK_VOLUME_INDEX
        if (saved <= target) return null
        val applied = runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }.isSuccess
        if (!applied) return null
        duckDepth++
        pendingRestore = saved
        prefs?.edit()?.putInt(KEY_PRE_DUCK_VOLUME, saved)?.apply()
        Log.i(TAG, "duckMusic: $saved -> $target")
        return saved
    }

    /** Restore the media volume captured by [duckMusic], or the explicit mid-session override. */
    fun restoreMusic(saved: Int?): Unit = synchronized(duckLock) {
        saved ?: return
        duckDepth = (duckDepth - 1).coerceAtLeast(0)
        val target = pendingRestore ?: saved
        val restored = runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }.isSuccess
        if (duckDepth == 0) {
            pendingRestore = null
            // Volume first, marker second: if the process dies in between, the marker is
            // still there for [restoreStuckDuck]. And if the physical restore failed, the
            // kept marker is the only remaining chance to unstick the volume at next start.
            if (restored) prefs?.edit()?.remove(KEY_PRE_DUCK_VOLUME)?.apply()
        }
        Log.i(TAG, "restoreMusic: -> $target (depth $duckDepth, restored=$restored)")
    }

    /** The volume the live duck will restore, or null when no duck is active. */
    fun pendingRestoreVolume(): Int? = synchronized(duckLock) {
        if (duckDepth > 0) pendingRestore else null
    }

    /**
     * Explicitly sets the media volume on behalf of the user (agent/automation media_volume).
     * Atomic with the duck lifecycle: when a live duck owns the volume, the level also becomes the
     * value every later restore returns to (and the persisted stuck-duck marker). Setting the stream
     * and registering the restore target under one lock closes the race where a session teardown
     * lands between the two and reverts the set.
     */
    fun applyExplicitVolume(level: Int): Unit = synchronized(duckLock) {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
        if (duckDepth > 0) {
            pendingRestore = level
            prefs?.edit()?.putInt(KEY_PRE_DUCK_VOLUME, level)?.apply()
            Log.i(TAG, "applyExplicitVolume: -> $level (registered as duck restore target)")
        } else {
            Log.i(TAG, "applyExplicitVolume: -> $level")
        }
    }

    /**
     * One-shot recovery at service start: if the process died between [duckMusic] and
     * [restoreMusic], media volume is stuck near zero and no later session can raise it back
     * ([duckMusic] no-ops at or below the duck level). Restores the persisted pre-duck volume, but
     * only while the current volume is still at/below the duck level — a volume the user already
     * raised by hand always wins.
     */
    fun restoreStuckDuck() {
        // The persisted marker is only trustworthy after a real process death. When the service is
        // recreated inside a living process an active voice session may still own the duck —
        // restoring here would blast music mid-reply; the session's own restoreMusic handles it.
        if (synchronized(duckLock) { duckDepth > 0 }) {
            Log.i(TAG, "restoreStuckDuck: skipped, duck owned by a live session in this process")
            return
        }
        val saved = prefs?.getInt(KEY_PRE_DUCK_VOLUME, -1) ?: -1
        if (saved < 0) return
        val cur = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
        if (cur != null && cur <= DUCK_VOLUME_INDEX) {
            runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0) }
            Log.i(TAG, "restoreStuckDuck: volume stuck at $cur, restored to $saved")
        } else {
            Log.i(TAG, "restoreStuckDuck: pending $saved dropped (current volume $cur)")
        }
        prefs?.edit()?.remove(KEY_PRE_DUCK_VOLUME)?.apply()
    }
}
