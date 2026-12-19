package com.dika.app.data.vehicle

import android.content.SharedPreferences
import android.os.Build

/** Remembered window write-channel generation for this head unit. */
enum class WindowChannel { UNKNOWN, PERCENT, CTRL }

/** Persists which window channel this firmware generation actually exposes. */
interface WindowChannelStore {
    fun winner(): WindowChannel
    fun setWinner(channel: WindowChannel)

    /**
     * When the first probe saw the "no percent family" signature, in wall-clock millis
     * (0 = no pending candidate). CTRL is only fixed by a SECOND such probe far enough
     * away in time, so neither a single cold-start link error nor a burst of them inside
     * one boot can cement the wrong channel. Reset to 0 on any other probe outcome.
     */
    fun ctrlCandidateAtMs(): Long
    fun setCtrlCandidateAtMs(ts: Long)

    /**
     * True once this firmware's dedicated window open/close family was SEEN accept-and-not-move
     * while its percent twin visibly moved (the #197 fingerprint). From then on dedicated writes
     * route straight to the percent twins: the doors whose position cannot be read at all (raw
     * 255 side windows) never produce the stuck observation the in-command retry needs, so without
     * this memory they would keep paying a dead write and claim success (ATTO3, log 2026-12-19).
     * Default-off so fakes and stores predating the flag keep behaving exactly as before.
     */
    fun ctrlFamilyDead(): Boolean = false
    fun setCtrlFamilyDead(dead: Boolean) {}

    /**
     * 549 opt-in for the method-level side-window channel ([WindowMethodChannel]): cars whose fid
     * channels are fully silent on the passenger/rear panes (Song Pro DM-i, fidrec 2026-12-20)
     * still move those glasses through BYDAutoBodyworkDevice's area-based methods. Off by default —
     * blind panes cannot be verified, and a car whose percent write works must never meet the
     * OPEN detent instead of its requested position.
     */
    fun methodChannelEnabled(): Boolean = false
    fun setMethodChannelEnabled(enabled: Boolean) {}
}

/**
 * SharedPreferences-backed store with the same guards as [SeatChannelStorePrefs]:
 * a schema-version bump (window fids changed in an app update) or a Build.FINGERPRINT
 * change (firmware OTA may add the percent family) discards the remembered channel so
 * a stale choice cannot be cemented. The candidate streak lives behind the same guards.
 */
class WindowChannelStorePrefs(private val prefs: SharedPreferences) : WindowChannelStore {
    override fun winner(): WindowChannel {
        if (!guardsPass()) return WindowChannel.UNKNOWN
        return runCatching { WindowChannel.valueOf(prefs.getString(KEY_WINNER, null) ?: return WindowChannel.UNKNOWN) }
            .getOrDefault(WindowChannel.UNKNOWN)
    }

    override fun setWinner(channel: WindowChannel) {
        prefs.edit().putInt(KEY_VERSION, SCHEMA_VERSION).putString(KEY_FP, currentFingerprint())
            .putString(KEY_WINNER, channel.name).putLong(KEY_CANDIDATE_TS, 0L)
            // A CTRL winner contradicts the #197 evidence (that family works there, percent is
            // absent), so the dead-family flag only survives while the car stays on percent.
            // PERCENT re-latching (the probe runs again after every memo TTL) must NOT clear it.
            .apply { if (channel == WindowChannel.CTRL) remove(KEY_CTRL_DEAD) }
            .apply()
    }

    override fun ctrlFamilyDead(): Boolean =
        guardsPass() && prefs.getBoolean(KEY_CTRL_DEAD, false)

    override fun setCtrlFamilyDead(dead: Boolean) {
        prefs.edit().putInt(KEY_VERSION, SCHEMA_VERSION).putString(KEY_FP, currentFingerprint())
            .putBoolean(KEY_CTRL_DEAD, dead).apply()
    }

    // The method-channel opt-in is the user's choice, not a firmware observation: it deliberately
    // survives the schema/fingerprint guards that discard remembered channels.
    override fun methodChannelEnabled(): Boolean = prefs.getBoolean(KEY_METHOD, false)

    override fun setMethodChannelEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_METHOD, enabled).apply()
    }

    override fun ctrlCandidateAtMs(): Long = if (guardsPass()) prefs.getLong(KEY_CANDIDATE_TS, 0L) else 0L

    override fun setCtrlCandidateAtMs(ts: Long) {
        val stale = !guardsPass()
        val edit = prefs.edit().putInt(KEY_VERSION, SCHEMA_VERSION).putString(KEY_FP, currentFingerprint())
            .putLong(KEY_CANDIDATE_TS, ts)
        // Stamping the guards here must not resurrect a winner remembered under the old
        // schema/fingerprint, which winner() would start trusting again.
        if (stale) edit.remove(KEY_WINNER)
        edit.apply()
    }

    private fun guardsPass(): Boolean =
        prefs.getInt(KEY_VERSION, -1) == SCHEMA_VERSION && prefs.getString(KEY_FP, "") == currentFingerprint()

    // Build.FINGERPRINT is non-null on a device but null under a plain JVM unit test —
    // normalize defensively, same as SeatChannelStorePrefs.currentFingerprint().
    private fun currentFingerprint(): String = Build.FINGERPRINT ?: ""

    companion object {
        // Bump when the window fids / channel mapping change, to auto-reset stored winners.
        const val SCHEMA_VERSION = 1
        private const val KEY_VERSION = "window_channel_schema_version"
        private const val KEY_WINNER = "window_channel_winner"
        private const val KEY_FP = "window_channel_fp"
        private const val KEY_CANDIDATE_TS = "window_channel_ctrl_candidate_ts"
        private const val KEY_CTRL_DEAD = "window_ctrl_family_dead"
        private const val KEY_METHOD = "window_method_channel"
    }
}
