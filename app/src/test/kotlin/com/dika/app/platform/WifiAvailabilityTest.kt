package com.dika.app.platform

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The question the model downloads ask before spending the owner's data.
 *
 * The one that matters is the second: a head unit that keeps a cellular default while the owner's
 * hotspot is also attached has to answer "Wi-Fi", because it is the transfer, not the route, that is
 * on his bill. Everything else is the shape of "we do not know", which must never read as permission.
 */
class WifiAvailabilityTest {

    private fun caps(vararg transports: Int): NetworkCapabilities = mockk {
        every { hasTransport(any()) } returns false
        transports.forEach { every { hasTransport(it) } returns true }
    }

    @Test fun `an attached Wi-Fi network is Wi-Fi`() {
        val wifi = mockk<Network>()
        val cm = mockk<ConnectivityManager> {
            every { allNetworks } returns arrayOf(wifi)
            every { getNetworkCapabilities(wifi) } returns caps(NetworkCapabilities.TRANSPORT_WIFI)
        }

        assertTrue(WifiAvailability.hasWifi(cm))
    }

    @Test fun `a cellular default with a hotspot attached still counts`() {
        val cell = mockk<Network>()
        val wifi = mockk<Network>()
        val cm = mockk<ConnectivityManager> {
            every { allNetworks } returns arrayOf(cell, wifi)
            every { getNetworkCapabilities(cell) } returns caps(NetworkCapabilities.TRANSPORT_CELLULAR)
            every { getNetworkCapabilities(wifi) } returns caps(NetworkCapabilities.TRANSPORT_WIFI)
        }

        assertTrue(WifiAvailability.hasWifi(cm))
    }

    @Test fun `cellular alone is not permission to download`() {
        val cell = mockk<Network>()
        val cm = mockk<ConnectivityManager> {
            every { allNetworks } returns arrayOf(cell)
            every { getNetworkCapabilities(cell) } returns caps(NetworkCapabilities.TRANSPORT_CELLULAR)
        }

        assertFalse(WifiAvailability.hasWifi(cm))
    }

    @Test fun `no network at all answers false`() {
        val cm = mockk<ConnectivityManager> { every { allNetworks } returns emptyArray() }

        assertFalse(WifiAvailability.hasWifi(cm))
    }

    @Test fun `a network whose capabilities cannot be read is not Wi-Fi`() {
        val stale = mockk<Network>()
        val cm = mockk<ConnectivityManager> {
            every { allNetworks } returns arrayOf(stale)
            every { getNetworkCapabilities(stale) } returns null
        }

        assertFalse(WifiAvailability.hasWifi(cm))
    }

    @Test fun `no connectivity service answers false`() {
        assertFalse(WifiAvailability.hasWifi(null))
    }

    @Test fun `a manager that throws answers false`() {
        // Some DiLink builds refuse getAllNetworks() to a non-system app; a refused call must not be
        // read as "go ahead and use the owner's data".
        val cm = mockk<ConnectivityManager> { every { allNetworks } throws SecurityException("denied") }

        assertFalse(WifiAvailability.hasWifi(cm))
    }
}
