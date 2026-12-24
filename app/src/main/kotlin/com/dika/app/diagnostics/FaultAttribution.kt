package com.dika.app.diagnostics

import android.content.Context

/**
 * Counts which [CapturePhase] each confirmed anomaly actually happened in.
 *
 * This is the only honest way to answer "when are logs most useful". The arm policy in
 * [CaptureWindow.ARMED] is currently a judgement call about where TraceJournal cannot see the cause
 * -- it is not measured. Every anomaly this records adds a data point, so after enough units and
 * enough weeks the windows and the armed-domain list can be set from the observed distribution
 * instead of from a guess, and a domain that turns out to fault while idle stops looking like one
 * worth capturing.
 *
 * Deliberately tiny and durable: a handful of ints in SharedPreferences, written only on an anomaly
 * (rare by design), so it costs no I/O during normal driving and survives the process deaths that
 * make the in-memory windows in [CaptureWindow] useless across a trip.
 *
 * It counts anomalies, not activity. A phase with many faults was probably worth arming; a phase with
 * lots of traffic and no faults is not. The denominator is absent on purpose -- recording how much
 * time each phase lasted would mean a timer running during normal operation, which is exactly what
 * this whole feature exists to avoid.
 */
object FaultAttribution {
    private const val PREFS = "fault_attribution"
    private const val KEY_TOTAL = "anomalies"
    private const val PHASE_PREFIX = "phase_"
    private const val KIND_PREFIX = "kind_"

    /** Held like [Trace.install] holds its journal: callers as far down as the vehicle write path have
     *  no Context, and threading one through them would touch every unit test of a class that is not
     *  about diagnostics at all. Null before install, which keeps unit tests out of prefs entirely. */
    @Volatile private var app: android.content.Context? = null

    fun install(context: android.content.Context) {
        app = context.applicationContext
    }

    /** Records one anomaly of [kind] observed in [phase]. Never throws: diagnostics must not break speech. */
    fun note(phase: CapturePhase, kind: String) {
        val context = app ?: return
        runCatching {
            val p = prefs(context)
            val safeKind = kind.take(32).map { if (it.isLetterOrDigit() || it == '_') it else '-' }.joinToString("")
            p.edit()
                .putInt(KEY_TOTAL, p.getInt(KEY_TOTAL, 0) + 1)
                .putInt("$PHASE_PREFIX${phase.name}", p.getInt("$PHASE_PREFIX${phase.name}", 0) + 1)
                .putInt("$KIND_PREFIX$safeKind", p.getInt("$KIND_PREFIX$safeKind", 0) + 1)
                .apply()
        }
    }

    /** One line for the boot report and the diagnostic dump. */
    fun summary(): String {
        val context = app ?: return "fault attribution: unavailable"
        return runCatching {
            val p = prefs(context)
            format(
                total = p.getInt(KEY_TOTAL, 0),
                phases = CapturePhase.entries.associate { it.name.lowercase() to p.getInt("$PHASE_PREFIX${it.name}", 0) },
                kinds = p.all.entries
                    .filter { it.key.startsWith(KIND_PREFIX) }
                    .associate { it.key.removePrefix(KIND_PREFIX) to (it.value as? Int ?: 0) },
            )
        }.getOrDefault("fault attribution: unavailable")
    }

    /** Pure rendering, so the shape is testable without a Context. */
    internal fun format(total: Int, phases: Map<String, Int>, kinds: Map<String, Int>): String {
        if (total <= 0) return "fault attribution: none recorded"
        val phaseText = phases.entries.sortedByDescending { it.value }
            .joinToString(" ") { "${it.key}=${it.value}" }
        val topKind = kinds.maxByOrNull { it.value }?.let { " worst=${it.key}@${it.value}" } ?: ""
        return "fault attribution: total=$total $phaseText$topKind"
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
