package com.dika.app.car

import com.dika.car.CarProfile
import com.dika.car.ChannelStrategies

/**
 * The single wording of the profile facts carried by every diagnostic surface: the recording
 * header, the recording's end snapshot, the local boot/window reports and the upload metadata.
 *
 * Living in one place keeps the header, the end snapshot and the debug site from drifting apart
 * after a profile change (a new strategy or capability should appear everywhere or nowhere).
 */
object CarProfileFormat {

    fun identityLine(profile: CarProfile): String =
        "identity: autoType=${profile.identity.autoType ?: "?"} " +
            "powertrain=${profile.identity.powertrain} " +
            "override=${profile.identity.overrideId ?: "(none)"}"

    fun strategiesLine(profile: CarProfile): String =
        "strategies: windows=${profile.strategies.windows} " +
            "windowEncoding=${profile.strategies.windowEncoding} tpms=${profile.strategies.tpms} " +
            "seatHeat=${profile.strategies.seatHeat} hvCurrent=${profile.strategies.hvCurrent}"

    fun capabilitiesLine(profile: CarProfile): String =
        "capabilities: " +
            profile.capabilities.map { it.name }.sorted().joinToString(",").ifEmpty { "(none)" }

    fun dumpLines(profile: CarProfile): List<String> = listOf(
        identityLine(profile),
        strategiesLine(profile),
        capabilitiesLine(profile),
    )

    /** Compact single-line form for local report headers and log lines. */
    fun summary(profile: CarProfile): String =
        "profile=${profile.identity.overrideId ?: "-"} " +
            "autoType=${profile.identity.autoType ?: "?"} " +
            "powertrain=${profile.identity.powertrain} " +
            "strategies=${strategySummary(profile.strategies)}"

    /** Stable machine-readable strategies string for the upload headers. */
    fun strategySummary(strategies: ChannelStrategies): String =
        "windows=${strategies.windows},windowEncoding=${strategies.windowEncoding},tpms=${strategies.tpms}," +
            "seatHeat=${strategies.seatHeat},hvCurrent=${strategies.hvCurrent}"
}
