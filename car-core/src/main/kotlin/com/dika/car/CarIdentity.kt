package com.dika.car

/** Drivetrain, as detected from the car rather than as configured by the user. */
enum class Powertrain {
    ELECTRIC,
    HYBRID,
    UNKNOWN,
}

/**
 * Which head unit and firmware this profile describes.
 *
 * Diagnostic and cache-key material only. Nothing may branch on these values — branching
 * on them is exactly what the capability and strategy fields exist to replace. The
 * fingerprint identifies a firmware build, which is why the resolved profile is cached per
 * fingerprint: the same car model updated to a new firmware can move its addresses.
 */
data class CarIdentity(
    val autoType: Int? = null,
    val powertrain: Powertrain = Powertrain.UNKNOWN,
    val firmwareFingerprint: String = "",
    /** The override block that matched, for the diagnostic dump. Null when running on defaults. */
    val overrideId: String? = null,
)
