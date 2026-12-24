package com.dika.app.diagnostics

import android.content.Context

/**
 * The daily ceiling on what leaves the car, so "report faults automatically" cannot turn into
 * "report a crash loop forty times a day on the owner's cellular plan".
 *
 * A head unit restarts on every ignition, so an in-memory counter is worthless here: a car that
 * crashes on each start would reset its own budget every trip. Everything is therefore persisted,
 * keyed by UTC day.
 *
 * Three independent limits, the tightest one winning:
 * - a per-day count, so a fleet of failing units cannot exhaust the site's storage;
 * - a per-day byte total, which is what actually costs the owner;
 * - a smaller cellular byte allowance under the same total, because a car on 4G is spending someone's
 *   prepaid data while a car on Wi-Fi is spending nothing. A big report waits for Wi-Fi; a small one
 *   (a few KB gzipped) goes over cellular, since a crash that never reaches us helps nobody.
 * - plus a per-kind cooldown, so the same fault class is not reported on every retry.
 *
 * [allows] is pure and [spend] is the only writer, so the policy is testable without a device.
 */
object FaultBudget {
    private const val PREFS = "fault_budget"
    private const val KEY_DAY = "day"
    private const val KEY_UPLOADS = "uploads"
    private const val KEY_BYTES = "bytes"
    private const val KEY_CELL_BYTES = "cell_bytes"
    private const val KEY_LAST_PREFIX = "last_"
    internal const val DAY_MS = 24L * 60 * 60 * 1000

    internal data class Caps(
        val maxUploads: Int = 4,
        val maxBytes: Long = 6L * 1024 * 1024,
        val cellularBytes: Long = 512L * 1024,
        val cooldownMs: Long = 3L * 60 * 60 * 1000,
    )

    internal data class State(
        val day: Long,
        val uploads: Int,
        val bytes: Long,
        val cellBytes: Long,
        val lastAtByKind: Map<String, Long>,
    )

    /** Wall-clock day, UTC: the unit's own timezone and clock are not to be trusted for a quota. */
    internal fun dayOf(nowMs: Long): Long = nowMs / DAY_MS

    /**
     * Whether a [kind] report may go out now. The day is derived from [now] rather than passed in, so
     * a caller cannot hand a stale day and a fresh clock that disagree about whether the budget reset.
     * A rolled-over day starts clean; after that every limit is checked, and a spent cellular
     * allowance only blocks cellular sends.
     */
    internal fun allows(
        state: State,
        kind: String,
        now: Long,
        wifi: Boolean,
        caps: Caps = Caps(),
    ): Boolean {
        if (state.day != dayOf(now)) return true
        if (now - (state.lastAtByKind[kind] ?: 0L) < caps.cooldownMs) return false
        if (state.uploads >= caps.maxUploads) return false
        if (state.bytes >= caps.maxBytes) return false
        if (!wifi && state.cellBytes >= caps.cellularBytes) return false
        return true
    }

    /** Records a send of [sizeBytes] against the day's budget and the kind's cooldown. */
    fun spend(context: Context, kind: String, sizeBytes: Long, wifi: Boolean, now: Long = System.currentTimeMillis()) {
        val p = prefs(context)
        val today = dayOf(now)
        val state = read(p, today)
        val carry = if (state.day == today) state else State(today, 0, 0L, 0L, emptyMap())
        val edit = p.edit()
            .putLong(KEY_DAY, today)
            .putInt(KEY_UPLOADS, carry.uploads + 1)
            .putLong(KEY_BYTES, carry.bytes + sizeBytes)
            .putLong(KEY_CELL_BYTES, carry.cellBytes + if (wifi) 0L else sizeBytes)
            .putLong("$KEY_LAST_PREFIX$kind", now)
        edit.apply()
        Trace.event(TraceArea.NET, "fault-budget-spend", "kind" to kind, "bytes" to sizeBytes, "wifi" to wifi)
    }

    /** Whether this unit can still send a [kind] report right now; never mutates anything. */
    fun allows(context: Context, kind: String, wifi: Boolean, now: Long = System.currentTimeMillis()): Boolean {
        val today = dayOf(now)
        return allows(read(prefs(context), today), kind, now, wifi)
    }

    /** How much of the day's ceiling is already used, for the diagnostic dump. */
    internal fun describe(context: Context, now: Long = System.currentTimeMillis()): String {
        val state = read(prefs(context), dayOf(now))
        return "uploads=${state.uploads} bytes=${state.bytes / 1024}KB cellular=${state.cellBytes / 1024}KB"
    }

    private fun read(p: android.content.SharedPreferences, today: Long): State {
        val day = p.getLong(KEY_DAY, 0L)
        val fresh = day != today
        val kinds = p.all.keys.filter { it.startsWith(KEY_LAST_PREFIX) }
            .associate { it.removePrefix(KEY_LAST_PREFIX) to p.getLong(it, 0L) }
        return if (fresh) State(day, 0, 0L, 0L, kinds) else State(day, p.getInt(KEY_UPLOADS, 0), p.getLong(KEY_BYTES, 0L), p.getLong(KEY_CELL_BYTES, 0L), kinds)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
