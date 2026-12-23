package com.dika.app.service

import android.location.Location
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 种子点（平台 last-known 位置）的准入与挑选规则。
 *
 * 车机实测（RAGJ76 2026-12-23 23:37）：`powerState=0` 停车状态下 GNSS 一直不回调，`lastKnownLocation`
 * 也只查 GPS_PROVIDER 时为空，于是 `where_am_i` 只能回 no_gps；而系统导航在停车前留下的位置其实
 * 还躺在 passive/network provider 里。种子点必须比实时 fix 宽松（能在停车后继续回答「我在哪」），
 * 但仍要挡住 (0,0)、越界和过旧的点。
 */
class GpsSeedTest {

    private val nowElapsedNanos = 10_000_000_000_000L
    private val nowWallMs = 1_800_000_000_000L

    @Suppress("LongParameterList") // a Location fixture: each field is one test knob
    private fun loc(
        provider: String = "gps",
        lat: Double = 22.5431,
        lon: Double = 114.0579,
        accuracy: Float? = 20f,
        elapsedNanos: Long = nowElapsedNanos - 60_000L * 1_000_000L,
        wallTimeMs: Long = nowWallMs - 60_000L,
    ): Location = mockk<Location>().also { l ->
        every { l.provider } returns provider
        every { l.latitude } returns lat
        every { l.longitude } returns lon
        every { l.hasAccuracy() } returns (accuracy != null)
        every { l.accuracy } returns (accuracy ?: 0f)
        every { l.elapsedRealtimeNanos } returns elapsedNanos
        every { l.time } returns wallTimeMs
    }

    @Test
    fun `a parked car's seed from twenty minutes ago is still usable`() {
        val seed = loc(elapsedNanos = nowElapsedNanos - 20 * 60_000L * 1_000_000L)
        assertTrue(isUsableSeedFix(seed, nowElapsedNanos = nowElapsedNanos, nowWallMs = nowWallMs))
    }

    @Test
    fun `a seed older than the seed window is rejected`() {
        val ancient = loc(elapsedNanos = nowElapsedNanos - (GPS_SEED_MAX_AGE_MS + 60_000L) * 1_000_000L)
        assertFalse(isUsableSeedFix(ancient, nowElapsedNanos = nowElapsedNanos, nowWallMs = nowWallMs))
    }

    @Test
    fun `a seed from before the last reboot is aged by the wall clock`() {
        // LocationManager persists fixes across boots: a monotonic stamp larger than the current
        // uptime belongs to the previous boot and must not read as "from the future".
        val preReboot = loc(elapsedNanos = nowElapsedNanos + 5_000_000_000L, wallTimeMs = nowWallMs - 10 * 60_000L)
        assertEquals(10 * 60_000L, seedFixAgeMs(preReboot, nowElapsedNanos, nowWallMs))
        assertTrue(isUsableSeedFix(preReboot, nowElapsedNanos = nowElapsedNanos, nowWallMs = nowWallMs))
    }

    @Test
    fun `a very old pre-reboot seed is rejected once the wall clock says so`() {
        val stale = loc(elapsedNanos = 1L, wallTimeMs = nowWallMs - 5 * 60 * 60_000L)
        assertFalse(isUsableSeedFix(stale, nowElapsedNanos = nowElapsedNanos, nowWallMs = nowWallMs))
    }

    @Test
    fun `a coarse seed is allowed up to the seed accuracy bound`() {
        assertTrue(isUsableSeedFix(loc(accuracy = GPS_SEED_MAX_ACCURACY_M),
            nowElapsedNanos = nowElapsedNanos, nowWallMs = nowWallMs))
        assertFalse(isUsableSeedFix(loc(accuracy = GPS_SEED_MAX_ACCURACY_M + 1f),
            nowElapsedNanos = nowElapsedNanos, nowWallMs = nowWallMs))
    }

    @Test
    fun `null island and out of range seeds are rejected`() {
        assertFalse(isUsableSeedFix(loc(lat = 0.0, lon = 0.0),
            nowElapsedNanos = nowElapsedNanos, nowWallMs = nowWallMs))
        assertFalse(isUsableSeedFix(loc(lat = 91.0),
            nowElapsedNanos = nowElapsedNanos, nowWallMs = nowWallMs))
        assertFalse(isUsableSeedFix(loc(lat = Double.NaN),
            nowElapsedNanos = nowElapsedNanos, nowWallMs = nowWallMs))
    }

    @Test
    fun `the freshest provider wins when several hold a last-known position`() {
        val gps = loc(provider = "gps", elapsedNanos = nowElapsedNanos - 40 * 60_000L * 1_000_000L)
        val passive = loc(provider = "passive", elapsedNanos = nowElapsedNanos - 2 * 60_000L * 1_000_000L)
        val network = loc(provider = "network", elapsedNanos = nowElapsedNanos - 10 * 60_000L * 1_000_000L)
        val all = mapOf("gps" to gps, "passive" to passive, "network" to network)
        val chosen = pickSeedLocation(
            providers = listOf("gps", "passive", "network"),
            lastKnown = { all[it] },
            nowElapsedNanos = nowElapsedNanos,
            nowWallMs = nowWallMs,
        )
        assertSame(passive, chosen)
    }

    @Test
    fun `a provider that throws or returns nothing is skipped`() {
        val passive = loc(provider = "passive")
        val chosen = pickSeedLocation(
            providers = listOf("gps", "network", "passive"),
            lastKnown = { provider ->
                when (provider) {
                    "gps" -> throw SecurityException("denied")
                    "network" -> null
                    else -> passive
                }
            },
            nowElapsedNanos = nowElapsedNanos,
            nowWallMs = nowWallMs,
        )
        assertSame(passive, chosen)
    }

    @Test
    fun `no usable seed anywhere answers null rather than a guess`() {
        assertNull(
            pickSeedLocation(
                providers = listOf("gps", "passive"),
                lastKnown = { loc(lat = 0.0, lon = 0.0) },
                nowElapsedNanos = nowElapsedNanos,
                nowWallMs = nowWallMs,
            ),
        )
        assertNull(
            pickSeedLocation(
                providers = emptyList(),
                lastKnown = { null },
                nowElapsedNanos = nowElapsedNanos,
                nowWallMs = nowWallMs,
            ),
        )
    }
}
