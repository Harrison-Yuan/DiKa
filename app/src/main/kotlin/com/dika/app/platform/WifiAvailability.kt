package com.dika.app.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Whether the car is sitting on a Wi-Fi network right now.
 *
 * This is the gate in front of the 74-160 MB model downloads, so it is deliberately not "the default
 * network is Wi-Fi": a head unit often keeps a cellular default while the owner's hotspot is what
 * actually carries big transfers, and it is the transfer, not the route, that costs him money
 * (TrackingService, 2026-12). Any attached or configured Wi-Fi counts.
 */
object WifiAvailability {

    fun hasWifi(context: Context): Boolean = hasWifi(
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager,
    )

    /** False on a missing manager, a denied call or an empty device: no Wi-Fi means no silent download. */
    fun hasWifi(manager: ConnectivityManager?): Boolean = runCatching {
        manager?.allNetworks?.any { network ->
            manager.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: false
    }.getOrDefault(false)
}
