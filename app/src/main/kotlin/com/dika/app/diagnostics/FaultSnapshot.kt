package com.dika.app.diagnostics

import android.content.Context
import android.util.Log
import java.io.File

/**
 * The fault-domain logcat slice, taken at the moment an anomaly is confirmed.
 *
 * Why not a running recording: DiLink's logcat ring is only ~256 KB ([LogRecorder]), so on a busy head
 * unit the lines that explain a rejected window write are gone within seconds. By the next boot — when
 * [BootScribe] composes its report — `logcat -d` returns the fresh process's start-up noise instead.
 * Capturing at the anomaly is the only way to get them, and it needs nothing running beforehand.
 *
 * Why no upload of its own: this is what keeps the design compatible with "a working car sends nothing".
 * The slice is written to one small file and rides along inside a report that was already going out
 * ([BootScribe]'s boot report). Nothing here ever touches the network, which is also why it is throttled
 * on its own instead of through [FaultBudget] — that one budgets bytes leaving the vehicle, while the
 * cost of a capture is a spawned `logcat` process and a few KB of flash on a head unit short of both.
 */
@Suppress("TooManyFunctions") // the one-slot capture lifecycle (due, capture, read, retire, discard) belongs together
object FaultSnapshot {
    private const val TAG = "FaultSnapshot"
    private const val PREFS = "fault_snapshot"
    private const val FILE_NAME = "fault_snapshot.txt"
    private const val KEY_AT = "capture_at"
    private const val KEY_DAY = "capture_day"
    private const val KEY_COUNT = "capture_count"

    /** A captured slice is pasted into a report of a few KB; 6 KB of logcat is already a long read. */
    private const val MAX_CHARS = 6_000

    /** The raw lines the capture asks logcat for: the anomaly lines are at the tail, and a full ring
     *  dump took 14-20 s on the DiLink 3 head units in the 2026-12 spotter-build fleet. */
    internal const val CAPTURE_TAIL_LINES = 400

    /** Hard cap on the capture so it cannot hold the call site (the wake spotter build, a vehicle
     *  write) for seconds. A slice that misses the deadline is skipped; a partial read is still used. */
    internal const val CAPTURE_TIMEOUT_MS = 800L

    /** Shortest distance between two captures. The write path is called on every beat, so without this a
     *  bus that refuses one command would spawn a `logcat` process per refusal. */
    internal const val CAPTURE_COOLDOWN_MS = 20L * 60 * 1000

    /** Captures a day may spend, once the cooldown is waited out. */
    internal const val CAPTURE_MAX_PER_DAY = 6

    /** Older than this, a slice explains a different event than the boot reporting it would attach it to. */
    internal const val MAX_AGE_MS = 12L * 60 * 60 * 1000

    /** The snapshot keeps its own Context: a caller far below the UI layer (a vehicle write) has nothing
     *  to hand down, and threading one through constructors that have nothing to do with diagnostics is
     *  the alternative. Installed from [DiKaApp.onCreate], before any write can fail. */
    @Volatile private var appContext: Context? = null

    fun install(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * [capture] for callers that only have a failing write in hand. A no-op before [install] has run.
     */
    fun capture(kind: String) = appContext?.let { capture(it, kind) }

    @Suppress("TooGenericExceptionCaught") // diagnostics must never break the call that just failed
    internal fun capture(context: Context, kind: String) {
        try {
            val now = System.currentTimeMillis()
            val p = prefs(context)
            if (!captureDue(p.getLong(KEY_AT, 0L), p.getInt(KEY_COUNT, 0), p.getLong(KEY_DAY, 0L), now)) {
                return
            }
            val phase = CaptureWindow.phaseAt(now)
            // Almost all own-process and fatal lines would just repeat what the boot report collects
            // anyway; the point of this one is the domain lines nothing else does.
            val excerpt = LogcatWindow.excerpt(
                context, prevPid = 0, appKeep = 10, fatalKeep = 8, domainKeep = 40,
                tailLines = CAPTURE_TAIL_LINES, timeoutMs = CAPTURE_TIMEOUT_MS,
            )?.take(MAX_CHARS) ?: return
            if (excerpt.isBlank()) return
            val at = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date(now))
            file(context).writeText("snapshot $kind $at phase=${phase.name.lowercase()}\n$excerpt\n")
            spend(p, now)
            // The file holds one slot, so a later anomaly replaces an earlier one; the journal at least
            // shows that a capture ran, and for what.
            Trace.event(TraceArea.NET, "fault-snapshot", "kind" to kind, "chars" to excerpt.length)
        } catch (e: Exception) {
            Log.w(TAG, "fault snapshot failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Whether an anomaly is allowed to read the buffer now. A new UTC day starts clean, the same way
     * [FaultBudget] counts, because the unit restarts on every ignition and an in-memory counter would
     * reset itself. Pure, so the policy is testable without a device.
     */
    internal fun captureDue(lastAt: Long, count: Int, day: Long, now: Long): Boolean {
        if (day != FaultBudget.dayOf(now)) return true
        if (count >= CAPTURE_MAX_PER_DAY) return false
        return now - lastAt >= CAPTURE_COOLDOWN_MS
    }

    private fun spend(p: android.content.SharedPreferences, now: Long) {
        val day = FaultBudget.dayOf(now)
        val sameDay = p.getLong(KEY_DAY, 0L) == day
        p.edit()
            .putLong(KEY_AT, now)
            .putLong(KEY_DAY, day)
            .putInt(KEY_COUNT, if (sameDay) p.getInt(KEY_COUNT, 0) + 1 else 1)
            .apply()
    }

    /**
     * Whether a refused vehicle write is worth a capture at all.
     *
     * Most refusals are decided inside this process and our own log line already states the reason: an
     * action outside the allowlist, a value outside the catalog range, a profile that says this car has
     * no windows. Capturing the buffer for those spends a process spawn and flash to record something we
     * just wrote ourselves. These are the outcomes where the answer sits in the helper daemon or the BYD
     * service instead — which is also the only kind of failure a domain slice can supply, since
     * [LogcatWindow.isOurLine] already covers the rest.
     *
     * [FaultAttribution] still counts every refusal, so the reports show how much noise this filter
     * removes rather than taking the split on trust.
     */
    internal fun isExternalWriteFault(error: String?): Boolean =
        error != null && (error in EXTERNAL_WRITE_FAULTS || error.startsWith("outcome_") ||
            error.startsWith("reset_rc_"))

    private val EXTERNAL_WRITE_FAULTS = setOf(
        "helper_fail", "helper_fail_nonvalidated", "helper_exception",
        "readback_sentinel", "readback_mismatch", "hazard_not_done", "window_method_unconfirmed",
    )

    /** The held slice, still on disk until a report carrying it is accepted by the server; null when
     *  there is none, it is unreadable, or it is too old to explain this boot. */
    internal fun read(context: Context): String? {
        val f = file(context)
        if (!f.isFile) return null
        if (System.currentTimeMillis() - f.lastModified() > MAX_AGE_MS) {
            retire(context)
            return null
        }
        val text = runCatching { f.readText() }.getOrNull()
        return if (text.isNullOrBlank()) null else text.trim()
    }

    /** Called once the report that carried the slice reached the server. A quiet boot never calls it, so
     *  the evidence survives for the next report that does go out. */
    internal fun retire(context: Context) {
        runCatching { file(context).delete() }
    }

    /** Forgets a held slice when it is the [kind] capture that just proved harmless (a spotter build
     *  that returned normally). A slice captured for another domain is left alone. */
    internal fun discardIfKind(context: Context, kind: String) {
        val f = file(context)
        if (!f.isFile) return
        val first = runCatching { f.bufferedReader().use { it.readLine() } }.getOrNull() ?: return
        if (first.startsWith("snapshot $kind ")) runCatching { f.delete() }
    }

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
