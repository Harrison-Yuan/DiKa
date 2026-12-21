package com.dika.car

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the write-safety policy the builtin table and every override block are built through.
 * A regression here is a car-state write with the wrong boundary, so the carve-outs and the
 * restricted-value rule are checked at the contract level.
 */
class WriteTableTest {

    @Test
    fun `a carve-out pair is admitted while the same device stays banned elsewhere`() {
        val table = WriteTable.build(
            listOf(
                WriteAction("hud_on", 1023, WriteConstants.HUD_SWITCH_FID, null, 1, 1, "hud", true),
                WriteAction("hud_read", 1023, WriteConstants.HUD_SWITCH_STATUS_FID, null, 0, 0, "hud", true),
            ),
        )
        assertNotNull(table.find("hud_on"))
        assertNull("the status fid is not carved out", table.find("hud_read"))
    }

    @Test
    fun `restricted value fids only admit their allowed exact values`() {
        assertTrue(WritePolicy.valuesAllowed(WriteConstants.HUD_DEV, WriteConstants.HUD_SWITCH_FID, 1, 1))
        // A ranged entry on a restricted fid is refused like an out-of-set value.
        assertFalse(WritePolicy.valuesAllowed(WriteConstants.HUD_DEV, WriteConstants.HUD_SWITCH_FID, 1, 2))
        assertFalse(WritePolicy.valuesAllowed(WriteConstants.HUD_DEV, WriteConstants.HUD_SWITCH_FID, 3, 3))
    }

    @Test
    fun `builtin table keeps carved-out actions and drops nothing it is supposed to ship`() {
        val table = BuiltinWrites.loadProduction { "{}" }
        for (action in listOf("hud_on", "drive_mode_sport", "wiper_service_up", "battery_preheat_on", "ac_on")) {
            assertNotNull("$action must survive WriteTable.build", table.find(action))
        }
        assertEquals(table.size, table.entries.size)
    }

    @Test
    fun `competitor entry on a restricted fid with a disallowed value is dropped`() {
        val json = JSONObject(
            """
            {
              "hud_bad": { "featureId": ${WriteConstants.HUD_SWITCH_FID}, "deviceType": ${WriteConstants.HUD_DEV}, "value": 3 },
              "hud_good": { "featureId": ${WriteConstants.HUD_SWITCH_FID}, "deviceType": ${WriteConstants.HUD_DEV}, "value": 1 }
            }
            """.trimIndent(),
        ).toString()
        val table = BuiltinWrites.loadProduction { json }
        assertNull(table.find("hud_bad"))
        assertNotNull(table.find("hud_good"))
    }

    @Test
    fun `percent reset exists only for the percent window actions`() {
        val table = BuiltinWrites.loadProduction { "{}" }
        val driver = table.find("window_driver_pos")!!
        val reset = BuiltinWrites.percentResetFor(driver)!!
        assertEquals("window_driver_pos_reset", reset.actionName)
        assertEquals(WriteConstants.PERCENT_RESET_VALUE, reset.valueMin)
        assertEquals(WriteConstants.PERCENT_RESET_VALUE, reset.valueMax)
        assertNull(BuiltinWrites.percentResetFor(table.find("ac_on")!!))
    }

    @Test
    fun `override block may target an existing carve-out but not widen one`() {
        val allowed = ProfileOverride.parse(
            """
            {
              "id": "hud-block",
              "match": { "autoTypes": [1] },
              "writes": [ { "action": "hud_on", "device": 1023, "writeFid": ${WriteConstants.HUD_SWITCH_FID}, "valueMin": 1, "valueMax": 1 } ]
            }
            """.trimIndent(),
        )
        assertEquals("hud_on", allowed.writes.single().actionName)

        val badValue = runCatching {
            ProfileOverride.parse(
                """
                {
                  "id": "hud-bad",
                  "match": { "autoTypes": [1] },
                  "writes": [ { "action": "hud_on", "device": 1023, "writeFid": ${WriteConstants.HUD_SWITCH_FID}, "valueMin": 3, "valueMax": 3 } ]
                }
                """.trimIndent(),
            )
        }
        assertTrue(badValue.exceptionOrNull() is ProfileOverride.Invalid)
    }
}
