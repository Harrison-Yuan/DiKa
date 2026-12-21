package com.dika.app.diagnostics

import android.content.Context
import com.dika.app.car.CarProfileFormat
import com.dika.car.CarProfile
import com.dika.car.CarProfileSource
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * The car-profile facts every upload to the debug site carries.
 *
 * The recorded log's header already prints the profile, but the upload's metadata is what the
 * site lists and filters by without downloading the body. Sending the same identity, override
 * block and strategies here lets an upload be grouped by the configuration that was in force —
 * the new architecture's answer to "which car profile produced this log".
 */
object DebugUploadHeaders {
    const val AUTO_TYPE = "X-Car-Auto-Type"
    const val POWERTRAIN = "X-Car-Powertrain"
    const val PROFILE = "X-Car-Profile"
    const val FINGERPRINT = "X-Car-Fingerprint"
    const val STRATEGIES = "X-Car-Strategies"
    const val MAX_VALUE_CHARS = 240

    fun of(profile: CarProfile): Map<String, String> = mapOf(
        AUTO_TYPE to (profile.identity.autoType?.toString() ?: ""),
        POWERTRAIN to profile.identity.powertrain.name,
        PROFILE to sanitize(profile.identity.overrideId ?: ""),
        FINGERPRINT to sanitize(profile.identity.firmwareFingerprint),
        STRATEGIES to CarProfileFormat.strategySummary(profile.strategies),
    )

    private fun sanitize(value: String): String =
        value.replace(Regex("[\\r\\n]"), "_").take(MAX_VALUE_CHARS)
}

/**
 * Reads the current profile for reporters that are not Hilt-injected (BootScribe). Returns null
 * when no Hilt graph exists (unit tests, early boot): callers simply omit the car headers.
 */
internal fun debugCarProfile(context: Context): CarProfile? = runCatching {
    EntryPointAccessors.fromApplication(
        context.applicationContext,
        DiagnosticsEntryPoint::class.java,
    ).carProfileSource().profile
}.getOrNull()

/** Bridges the singleton [CarProfileSource] into framework-instantiated diagnostics code. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface DiagnosticsEntryPoint {
    fun carProfileSource(): CarProfileSource
}
