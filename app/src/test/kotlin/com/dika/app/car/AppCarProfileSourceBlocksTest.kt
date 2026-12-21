package com.dika.app.car

import com.dika.car.Capability
import com.dika.car.ChannelStrategies
import com.dika.car.HvCurrentStrategy
import com.dika.car.Powertrain
import com.dika.car.ProfileBlocks
import com.dika.car.ProfileOverride
import com.dika.car.WindowStrategy
import com.dika.car.WriteTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The profile source recomputes the merged profile whenever the runtime base moves, so a block
 * matched on the model (autoType/powertrain) applies the moment both identity halves are known,
 * and a later runtime publish cannot erase what the block configured.
 */
class AppCarProfileSourceBlocksTest {

    private val block = ProfileOverride.parse(
        """
        {
          "id": "song-pro-dmi",
          "match": { "autoTypes": [90], "powertrain": "HYBRID" },
          "capabilities": { "add": ["WINDOW_METHOD_CHANNEL"], "remove": ["WINDOW_FID_POSITION"] },
          "strategies": { "windows": "METHOD_AREA" }
        }
        """.trimIndent(),
    )

    private fun source(rejected: List<ProfileBlocks.Rejected> = emptyList()) =
        AppCarProfileSource(WriteTable.EMPTY, ProfileBlocks.Loaded(listOf(block), rejected))

    @Test
    fun `block applies only once model and powertrain are both known`() {
        val source = source()
        assertEquals("no identity yet", emptyList<String>(), source.appliedBlocks)
        assertTrue(source.skippedBlocks.any { it.id == "song-pro-dmi" })

        source.publishAutoType(90)
        assertEquals("powertrain still unknown", emptyList<String>(), source.appliedBlocks)

        source.publishPowertrain(Powertrain.HYBRID)
        assertEquals(listOf("song-pro-dmi"), source.appliedBlocks)
        assertEquals(WindowStrategy.METHOD_AREA, source.profile.strategies.windows)
        assertTrue(Capability.WINDOW_METHOD_CHANNEL in source.profile.capabilities)
        assertFalse(Capability.WINDOW_FID_POSITION in source.profile.capabilities)
        assertEquals("song-pro-dmi", source.profile.identity.overrideId)
    }

    @Test
    fun `base profile derives capabilities from its own facts`() {
        val source = AppCarProfileSource()
        assertTrue(Capability.WINDOW_FID_POSITION in source.profile.capabilities)
        assertTrue(Capability.TPMS_IDS in source.profile.capabilities)
        assertTrue(Capability.HYBRID_POWERTRAIN !in source.profile.capabilities)

        source.publishPowertrain(Powertrain.HYBRID)

        assertTrue(Capability.HYBRID_POWERTRAIN in source.profile.capabilities)
    }

    @Test
    fun `a runtime strategy publish does not erase the block's window strategy`() {
        val source = source()
        source.publishAutoType(90)
        source.publishPowertrain(Powertrain.HYBRID)
        val before = source.profile.revision

        source.publishStrategies(ChannelStrategies(hvCurrent = HvCurrentStrategy.CAN_INT))

        assertEquals(WindowStrategy.METHOD_AREA, source.profile.strategies.windows)
        assertEquals(HvCurrentStrategy.CAN_INT, source.profile.strategies.hvCurrent)
        assertEquals(listOf("song-pro-dmi"), source.appliedBlocks)
        assertTrue("revision moves on every publish", source.profile.revision > before)
    }

    @Test
    fun `dump lines name applied, skipped and rejected blocks`() {
        val source = source(listOf(ProfileBlocks.Rejected("user:broken.json", "malformed JSON")))
        source.publishAutoType(90)
        source.publishPowertrain(Powertrain.HYBRID)

        val lines = source.overrideDumpLines()
        assertTrue(lines.any { it.startsWith("override applied: song-pro-dmi") })
        assertTrue(lines.any { it.startsWith("override skipped: (none)") })
        assertTrue(lines.any { it.contains("user:broken.json (malformed JSON)") })
    }
}
