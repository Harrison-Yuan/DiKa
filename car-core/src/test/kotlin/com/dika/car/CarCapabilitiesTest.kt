package com.dika.car

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarCapabilitiesTest {

    private val reads = AddressTable.of(
        listOf(
            ReadTarget("speed", FidAddress(1013, 1), 7),
            ReadTarget("windowFL", FidAddress(1001, 2), 5),
            ReadTarget("tirePressFL", FidAddress(1016, 3), 5),
            ReadTarget("lightDayNightMode", FidAddress(1004, 4), 5),
        ),
    )

    private val writes = WriteTable.build(
        listOf(
            WriteAction("drive_mode_normal", FidAddress(1000, 5), category = "drive_mode"),
            // Optional hardware candidate entries are present on every car's shipped table.
            WriteAction("hud_on", FidAddress(1000, 6), category = "hud"),
        ),
    )

    @Test
    fun `derives the capabilities that follow from profile facts`() {
        val caps = CarCapabilities.derive(
            CarIdentity(powertrain = Powertrain.HYBRID),
            reads,
            writes,
            ChannelStrategies(),
        )
        assertTrue(Capability.HYBRID_POWERTRAIN in caps)
        assertTrue(Capability.TPMS_IDS in caps)
        assertTrue(Capability.THEME_DAY_NIGHT_READ in caps)
        assertTrue(Capability.DRIVE_MODE in caps)
        assertTrue(Capability.WINDOW_FID_POSITION in caps)
        assertFalse(Capability.WINDOW_METHOD_CHANNEL in caps)
        assertFalse("optional hardware is not inferred from candidate writes", Capability.HUD in caps)
    }

    @Test
    fun `window strategy selects the window capability`() {
        val method = CarCapabilities.derive(
            CarIdentity(), reads, writes, ChannelStrategies(windows = WindowStrategy.METHOD_AREA),
        )
        assertTrue(Capability.WINDOW_METHOD_CHANNEL in method)
        assertFalse(Capability.WINDOW_FID_POSITION in method)

        val unavailable = CarCapabilities.derive(
            CarIdentity(), reads, writes, ChannelStrategies(windows = WindowStrategy.UNAVAILABLE),
        )
        assertFalse(Capability.WINDOW_METHOD_CHANNEL in unavailable)
        assertFalse(Capability.WINDOW_FID_POSITION in unavailable)
    }

    @Test
    fun `missing facts produce no capability`() {
        val empty = CarCapabilities.derive(
            CarIdentity(),
            AddressTable.of(emptyList()),
            WriteTable.EMPTY,
            ChannelStrategies(),
        )
        assertTrue(empty.isEmpty())
    }
}
