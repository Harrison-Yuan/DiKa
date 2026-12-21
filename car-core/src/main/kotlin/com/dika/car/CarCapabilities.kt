package com.dika.car

/**
 * Derives the capabilities that follow directly from the resolved profile.
 *
 * These are facts the profile already carries: a HYBRID powertrain has an engine, a resolved
 * `lightDayNightMode` address means the branch exposes the theme read, and the window strategy
 * names which window mechanism this car can answer. Optional hardware capabilities (HUD,
 * spoiler, battery preheat, ...) are deliberately not derived from the write table: the shipped
 * table carries candidate actions for every car, so their presence says nothing about this
 * vehicle. Those are asserted by configuration blocks, and later by the feature probes
 * themselves.
 */
object CarCapabilities {

    fun derive(
        identity: CarIdentity,
        reads: AddressTable,
        writes: WriteTable,
        strategies: ChannelStrategies,
    ): Set<Capability> = buildSet {
        if (identity.powertrain == Powertrain.HYBRID) add(Capability.HYBRID_POWERTRAIN)
        if (reads.supports("tirePressFL")) add(Capability.TPMS_IDS)
        if (reads.supports("lightDayNightMode")) add(Capability.THEME_DAY_NIGHT_READ)
        if (reads.supports("speed") && writes.entries.any { it.category == "drive_mode" }) {
            add(Capability.DRIVE_MODE)
        }
        addAll(windowCapabilities(strategies.windows, reads))
    }

    /**
     * The window capabilities implied by [strategy]. Window capability and strategy are one
     * fact: keeping them in sync here means a block (or a runtime publish) cannot leave a
     * contradictory pair behind for a consumer to trip over.
     */
    fun windowCapabilities(strategy: WindowStrategy, reads: AddressTable): Set<Capability> = when (strategy) {
        WindowStrategy.FID_POSITION ->
            if (reads.supports("windowFL")) setOf(Capability.WINDOW_FID_POSITION) else emptySet()
        WindowStrategy.METHOD_AREA -> setOf(Capability.WINDOW_METHOD_CHANNEL)
        WindowStrategy.UNAVAILABLE -> emptySet()
    }
}
