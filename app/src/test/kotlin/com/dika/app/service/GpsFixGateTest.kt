package com.dika.app.service

import android.location.Location
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsFixGateTest {

    private val nowNanos = 1_000_000_000_000L

    private fun fix(
        lat: Double = 22.5431,
        lon: Double = 114.0579,
        accuracy: Float? = 8f,
        elapsedNanos: Long = nowNanos,
    ): Location = mockk<Location>().also { loc ->
        every { loc.latitude } returns lat
        every { loc.longitude } returns lon
        every { loc.hasAccuracy() } returns (accuracy != null)
        every { loc.accuracy } returns (accuracy ?: 0f)
        every { loc.elapsedRealtimeNanos } returns elapsedNanos
    }

    @Test
    fun `fresh precise fix is accepted`() {
        assertTrue(isUsableGpsFix(fix(), nowNanos))
    }

    @Test
    fun `fix older than the max age is rejected`() {
        val stale = fix(elapsedNanos = nowNanos - (GPS_MAX_AGE_MS + 1_000L) * 1_000_000L)
        assertFalse(isUsableGpsFix(stale, nowNanos))
    }

    @Test
    fun `fix timestamped in the future is rejected`() {
        assertFalse(isUsableGpsFix(fix(elapsedNanos = nowNanos + 1_000_000_000L), nowNanos))
    }

    @Test
    fun `fix without an accuracy figure is accepted`() {
        assertTrue(isUsableGpsFix(fix(accuracy = null), nowNanos))
    }

    @Test
    fun `fix with no elapsed timestamp is accepted`() {
        assertTrue(isUsableGpsFix(fix(elapsedNanos = 0L), nowNanos))
    }

    @Test
    fun `imprecise fix is rejected`() {
        assertFalse(isUsableGpsFix(fix(accuracy = GPS_MAX_ACCURACY_M + 1f), nowNanos))
    }

    @Test
    fun `fix at the accuracy boundary is accepted`() {
        assertTrue(isUsableGpsFix(fix(accuracy = GPS_MAX_ACCURACY_M), nowNanos))
    }

    @Test
    fun `null island is rejected`() {
        assertFalse(isUsableGpsFix(fix(lat = 0.0, lon = 0.0), nowNanos))
    }

    @Test
    fun `out of range coordinates are rejected`() {
        assertFalse(isUsableGpsFix(fix(lat = 91.0, lon = 114.0), nowNanos))
        assertFalse(isUsableGpsFix(fix(lat = 22.0, lon = 181.0), nowNanos))
    }

    @Test
    fun `non finite coordinates are rejected`() {
        assertFalse(isUsableGpsFix(fix(lat = Double.NaN, lon = 114.0), nowNanos))
        assertFalse(isUsableGpsFix(fix(lat = 22.0, lon = Double.POSITIVE_INFINITY), nowNanos))
    }
}
