package com.dika.app.diagnostics

import android.os.Build
import com.dika.app.data.car.CarVisualCatalog
import com.dika.app.platform.LegacyHeadUnit

/**
 * The device and vehicle facts every upload carries as searchable metadata.
 *
 * The log body already prints `device:` and `android:` lines, but a developer asking "which head
 * unit generation is failing" needs those facts in the stored meta, filterable without opening
 * 4 MB of logcat. Until now the upload only carried the numeric AutoType, the powertrain, the
 * firmware fingerprint and Build.MODEL -- brand, hardware platform and Android version were not
 * queryable at all.
 *
 * Everything here is a fixed, non-identifying device attribute: no VIN, no plate, no coordinates,
 * no user text, nothing the owner could be singled out by beyond the six-letter [DeviceCode] the
 * owner reads aloud to support anyway.
 *
 * Values are ASCII-safe by construction. An HTTP header cannot carry a localized model name
 * («汉», «Тан»), so the car model travels as the stable ASCII preset key plus the numeric AutoType,
 * which the site maps back through the same table the app uses.
 */
object DeviceIdentityHeaders {
    const val BRAND = "X-Device-Brand"
    const val MANUFACTURER = "X-Device-Manufacturer"
    const val HARDWARE = "X-Device-Hardware"
    const val ANDROID_VERSION = "X-Android-Version"
    const val ANDROID_SDK = "X-Android-Sdk"
    const val HEAD_UNIT = "X-Head-Unit"
    const val CAR_MODEL = "X-Car-Model"

    internal const val MAX_VALUE_CHARS = 64

    internal const val HEAD_UNIT_LEGACY = "dilink3-4"
    internal const val HEAD_UNIT_MODERN = "dilink5-plus"
    internal const val HEAD_UNIT_UNKNOWN = "unknown"

    /** [autoType] is the BYD body-code when a car profile has resolved one; null sends no model key. */
    fun of(autoType: Int?): Map<String, String> = mapOf(
        BRAND to clean(Build.BRAND),
        MANUFACTURER to clean(Build.MANUFACTURER),
        HARDWARE to clean(Build.HARDWARE),
        ANDROID_VERSION to clean(Build.VERSION.RELEASE),
        ANDROID_SDK to Build.VERSION.SDK_INT.toString(),
        HEAD_UNIT to headUnit(Build.VERSION.SDK_INT),
        CAR_MODEL to modelKey(autoType),
    )

    /**
     * The DiLink generation, inferred from the SDK level. Only the Android 10 side is a claim the app
     * actually relies on -- [LegacyHeadUnit] documents those firmwares as DiLink 3.0, its trinket
     * variant and 4.0 -- so SDK 30, which matches no BYD branch in this codebase, is reported as
     * unknown rather than rounded into either bucket. The raw SDK travels alongside, so a reader can
     * always check the inference instead of trusting it.
     */
    internal fun headUnit(sdkInt: Int): String = when {
        // An absent SDK level (0, before Build is populated) must not read as "Android 10 or older".
        sdkInt <= 0 -> HEAD_UNIT_UNKNOWN
        LegacyHeadUnit.isAndroid10(sdkInt) -> HEAD_UNIT_LEGACY
        sdkInt >= 31 -> HEAD_UNIT_MODERN
        else -> HEAD_UNIT_UNKNOWN
    }

    /** Stable ASCII preset key, empty for an unmapped or sentinel AutoType: unknown stays unknown. */
    internal fun modelKey(autoType: Int?): String =
        if (autoType == null || CarVisualCatalog.modelLabelForAutoType(autoType) == null) {
            ""
        } else {
            CarVisualCatalog.presetForAutoType(autoType).key
        }

    /** A header value cannot carry CR/LF or non-ASCII, and some firmwares ship both in these fields. */
    internal fun clean(value: String?): String =
        (value ?: "").map { if (it.code in 32..126) it else '_' }.joinToString("").take(MAX_VALUE_CHARS)
}
