package com.dika.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The daily ceiling on what leaves the car. Only [FaultBudget.allows] and [FaultBudget.dayOf] are
 * tested: they are pure, and the persisted state they read is what a head unit resets on every
 * ignition -- an in-memory counter would be useless here, so the policy is exercised through the
 * state instead of through SharedPreferences.
 */
class FaultBudgetTest {

    private val caps = FaultBudget.Caps(maxUploads = 4, maxBytes = 6L * 1024 * 1024, cellularBytes = 512L * 1024, cooldownMs = 3L * 60 * 60 * 1000)
    private val now = 1_700_000_000_000L
    private val today = FaultBudget.dayOf(now)

    private fun state(uploads: Int = 0, bytes: Long = 0L, cell: Long = 0L, lastKind: String? = null, lastAt: Long = 0L) =
        FaultBudget.State(today, uploads, bytes, cell, mapOf((lastKind ?: "bootreport") to lastAt))

    private fun allows(s: FaultBudget.State, kind: String = "bootreport", wifi: Boolean = true) =
        FaultBudget.allows(s, kind, now, wifi, caps)

    // --- the day boundary ---

    @Test
    fun `a new UTC day starts with a clean budget`() {
        // A car that crashed out yesterday must be able to report again today; a counter that only
        // lived in memory would reset anyway, and one persisted under a stale day must not.
        val spent = FaultBudget.State(today - 1, uploads = 99, bytes = 99L * 1024 * 1024, cellBytes = 99L * 1024 * 1024, lastAtByKind = mapOf("bootreport" to now))

        assertTrue(allows(spent))
    }

    @Test
    fun `dayOf buckets by whole days`() {
        assertEquals(FaultBudget.dayOf(0L) + 1, FaultBudget.dayOf(FaultBudget.DAY_MS))
        assertEquals(FaultBudget.dayOf(0L), FaultBudget.dayOf(FaultBudget.DAY_MS - 1))
    }

    // --- the per-kind cooldown ---

    @Test
    fun `the same fault class cannot report twice inside its cooldown`() {
        val recent = state(uploads = 1, bytes = 1_000L, lastKind = "bootreport", lastAt = now - 60 * 60 * 1000)

        assertFalse(allows(recent, "bootreport"))
    }

    @Test
    fun `a cooldown on one class does not silence another`() {
        val booted = state(uploads = 1, bytes = 1_000L, lastKind = "bootreport", lastAt = now)

        // A car whose wake loop also broke deserves its wakereport even minutes after a crash report.
        assertTrue(allows(booted, "wakereport"))
    }

    @Test
    fun `a class reports again once its cooldown elapsed`() {
        val aged = state(uploads = 1, bytes = 1_000L, lastKind = "bootreport", lastAt = now - 4L * 60 * 60 * 1000)

        assertTrue(allows(aged, "bootreport"))
    }

    // --- the ceilings ---

    @Test
    fun `the daily count ceiling holds even with bytes left`() {
        val maxed = state(uploads = caps.maxUploads, bytes = 1_000L)

        assertFalse(allows(maxed))
    }

    @Test
    fun `the daily byte ceiling holds even below the count`() {
        val heavy = state(uploads = 1, bytes = caps.maxBytes)

        assertFalse(allows(heavy))
    }

    // --- cellular is the expensive one ---

    @Test
    fun `a spent cellular allowance blocks cellular sends but not wifi ones`() {
        val onCell = state(uploads = 1, bytes = 600L * 1024, cell = caps.cellularBytes)

        assertFalse("cellular is what costs the owner money", allows(onCell, wifi = false))
        assertTrue("the car is on Wi-Fi now, so the same report costs nothing", allows(onCell, wifi = true))
    }

    @Test
    fun `a quiet unit is allowed to report`() {
        assertTrue(allows(FaultBudget.State(today, 0, 0L, 0L, emptyMap())))
    }
}
