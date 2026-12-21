package com.dika.car

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract tests for the profile layer. The safety invariant and the merge precedence are the
 * two things an owner-supplied configuration block could plausibly break, so they are pinned
 * here rather than left to the app-side suite.
 */
class CarProfileTest {

    private fun baseReads() = AddressTable.of(
        listOf(
            ReadTarget("speed", FidAddress(1013, 111), transact = 7),
            ReadTarget("gear", FidAddress(1011, 222), transact = 5),
        ),
    )

    private fun baseProfile() = CarProfile(
        identity = CarIdentity(autoType = 162, firmwareFingerprint = "byd/song_plus/1234"),
        reads = baseReads(),
        writes = WriteTable.build(
            listOf(
                WriteAction("hud_toggle", FidAddress(1000, 900), validated = true),
                WriteAction("seat_heat", FidAddress(1001, 901)),
            ),
        ),
        capabilities = setOf(Capability.WINDOW_FID_POSITION, Capability.HUD, Capability.DRIVE_MODE),
        strategies = ChannelStrategies(),
    )

    // ─── addresses ───────────────────────────────────────────────────────────

    @Test
    fun `table is self-describing, scale needs no external lookup`() {
        val table = AddressTable.of(
            listOf(ReadTarget("mileage", FidAddress(1014, 55), transact = 5, scale = 0.1)),
        )
        assertEquals(0.1, table.scale("mileage"), 1e-9)
        assertEquals(5, table.transact("mileage"))
        assertEquals(FidAddress(1014, 55), table.address("mileage"))
    }

    @Test
    fun `supports reports absence instead of throwing`() {
        val table = baseReads()
        assertTrue(table.supports("speed"))
        assertFalse(table.supports("tirePressFL"))
    }

    @Test
    fun `withTarget rewrites one field and leaves the rest`() {
        val updated = baseReads().withTarget(
            ReadTarget("gear", FidAddress(1007, 999), transact = 5),
            AddressNote("gear", null, FidAddress(1011, 222), FidAddress(1007, 999), null, AddressSource.CATALOG),
        )
        assertEquals(1007, updated.device("gear"))
        assertEquals(1013, updated.device("speed"))
        // The original value is untouched: a table is immutable.
        assertEquals(1011, baseReads().device("gear"))
    }

    // ─── write safety ────────────────────────────────────────────────────────

    @Test
    fun `write table refuses a forbidden device even when built programmatically`() {
        val rejected = mutableListOf<WriteAction>()
        val table = WriteTable.build(
            listOf(
                WriteAction("gear_write", FidAddress(1011, 1), validated = true),
                WriteAction("bms_write", FidAddress(1014, 2)),
                WriteAction("hud_toggle", FidAddress(1000, 3)),
            ),
            rejected = { action, _ -> rejected += action },
        )
        assertEquals("only the comfort-tier entry survives", 1, table.size)
        assertNull(table.find("gear_write"))
        assertNull(table.find("bms_write"))
        assertEquals(listOf("gear_write", "bms_write"), rejected.map { it.actionName })
    }

    @Test
    fun `a readback may point at a telemetry device, only the write is banned`() {
        // Confirming a write usually means reading 1014 or 1009 afterwards. Banning that would
        // make every verified write impossible, so the rule is about the write address only.
        val table = WriteTable.build(
            listOf(
                WriteAction(
                    actionName = "charge_start",
                    address = FidAddress(1000, 500),
                    readback = FidAddress(1009, 600),
                    validated = true,
                ),
            ),
        )
        assertEquals(1, table.size)
        assertEquals(FidAddress(1009, 600), table.find("charge_start")?.readback)
    }

    @Test
    fun `override block cannot widen what is writable`() {
        val json = JSONObject(
            """
            {
              "id": "evil",
              "match": { "autoTypes": [162] },
              "writes": [ { "action": "unlock_forever", "device": 1032, "writeFid": 7 } ]
            }
            """.trimIndent(),
        )
        val failure = runCatching { ProfileOverride.parse(json) }.exceptionOrNull()
        assertTrue(
            "expected a named refusal, got $failure",
            failure is ProfileOverride.Invalid && failure.message!!.contains("forbidden device 1032"),
        )
    }

    // ─── configuration blocks ────────────────────────────────────────────────

    @Test
    fun `block pins a read and adds a capability`() {
        val block = ProfileOverride.parse(
            """
            {
              "id": "song-pro-dmi",
              "match": { "autoTypes": [162, 173] },
              "capabilities": { "add": ["WINDOW_METHOD_CHANNEL"], "remove": ["WINDOW_FID_POSITION"] },
              "strategies": { "windows": "METHOD_AREA" },
              "reads": { "speed": { "device": 1013, "fid": 999999, "transact": 7, "scale": 1.0 } }
            }
            """.trimIndent(),
        )
        val merged = CarProfileMerge.applyAll(baseProfile(), listOf(block))

        assertEquals(999999, merged.profile.reads.fid("speed"))
        assertTrue(Capability.WINDOW_METHOD_CHANNEL in merged.profile.capabilities)
        assertFalse(Capability.WINDOW_FID_POSITION in merged.profile.capabilities)
        assertEquals(WindowStrategy.METHOD_AREA, merged.profile.strategies.windows)
        assertEquals("song-pro-dmi", merged.profile.identity.overrideId)
        assertEquals(1, merged.profile.revision)
        assertEquals(listOf("song-pro-dmi"), merged.applied)
    }

    @Test
    fun `block that does not match is skipped, not silently merged`() {
        val block = ProfileOverride.parse(
            """{ "id": "tang", "match": { "autoTypes": [52] }, "reads": { "speed": { "device": 1, "fid": 2, "transact": 5 } } }""",
        )
        val merged = CarProfileMerge.applyAll(baseProfile(), listOf(block))
        assertEquals(111, merged.profile.reads.fid("speed"))
        assertEquals(emptyList<String>(), merged.applied)
        assertEquals("tang", merged.skipped.single().id)
    }

    @Test
    fun `a block naming model and firmware requires both axes to match`() {
        val base = baseProfile() // autoType=162, fingerprint=byd/song_plus/1234
        val combo = ProfileOverride.parse(
            """
            {
              "id": "combo",
              "match": { "autoTypes": [162], "fingerprintPrefixes": ["byd/song_plus/"] },
              "reads": { "gear": { "device": 1011, "fid": 3, "transact": 5 } }
            }
            """.trimIndent(),
        )
        assertEquals("both axes match", 3, CarProfileMerge.applyAll(base, listOf(combo)).profile.reads.fid("gear"))

        val wrongModel = ProfileOverride.parse(
            """
            {
              "id": "wrong-model",
              "match": { "autoTypes": [999], "fingerprintPrefixes": ["byd/song_plus/"] },
              "reads": { "gear": { "device": 1011, "fid": 4, "transact": 5 } }
            }
            """.trimIndent(),
        )
        assertEquals("model mismatch must skip", 222, CarProfileMerge.applyAll(base, listOf(wrongModel)).profile.reads.fid("gear"))

        val wrongFirmware = ProfileOverride.parse(
            """
            {
              "id": "wrong-firmware",
              "match": { "autoTypes": [162], "fingerprintPrefixes": ["byd/tang/"] },
              "reads": { "gear": { "device": 1011, "fid": 5, "transact": 5 } }
            }
            """.trimIndent(),
        )
        assertEquals("firmware mismatch must skip", 222, CarProfileMerge.applyAll(base, listOf(wrongFirmware)).profile.reads.fid("gear"))
    }

    @Test
    fun `a block restricted to a powertrain does not match an unknown powertrain`() {
        val block = ProfileOverride.parse(
            """{ "id": "hybrid-only", "match": { "powertrain": "HYBRID" }, "reads": { "gear": { "device": 1011, "fid": 6, "transact": 5 } } }""",
        )
        // baseProfile's powertrain is UNKNOWN.
        assertEquals(222, CarProfileMerge.applyAll(baseProfile(), listOf(block)).profile.reads.fid("gear"))
        val hybridBase = baseProfile().copy(identity = baseProfile().identity.copy(powertrain = Powertrain.HYBRID))
        assertEquals(6, CarProfileMerge.applyAll(hybridBase, listOf(block)).profile.reads.fid("gear"))
    }

    @Test
    fun `higher priority block wins over a family block`() {
        val family = ProfileOverride.parse(
            """{ "id": "family", "priority": 1, "match": { "autoTypes": [162] }, "reads": { "gear": { "device": 1011, "fid": 1, "transact": 5 } } }""",
        )
        val specific = ProfileOverride.parse(
            """{ "id": "specific", "priority": 9, "match": { "fingerprints": ["byd/song_plus/1234"] }, "reads": { "gear": { "device": 1011, "fid": 2, "transact": 5 } } }""",
        )
        val merged = CarProfileMerge.applyAll(baseProfile(), listOf(specific, family))
        assertEquals("specific must win", 2, merged.profile.reads.fid("gear"))
        assertEquals(listOf("family", "specific"), merged.applied)
    }

    @Test
    fun `window strategy keeps its capability and its strategy in step`() {
        val method = ProfileOverride.parse(
            """{ "id": "m", "match": { "autoTypes": [162] }, "strategies": { "windows": "METHOD_AREA" } }""",
        )
        val methodMerged = CarProfileMerge.apply(baseProfile(), method)
        assertTrue(Capability.WINDOW_METHOD_CHANNEL in methodMerged.capabilities)
        assertFalse(Capability.WINDOW_FID_POSITION in methodMerged.capabilities)

        val unavailable = ProfileOverride.parse(
            """{ "id": "u", "match": { "autoTypes": [162] }, "strategies": { "windows": "UNAVAILABLE" } }""",
        )
        val unavailableMerged = CarProfileMerge.apply(baseProfile(), unavailable)
        assertFalse(Capability.WINDOW_METHOD_CHANNEL in unavailableMerged.capabilities)
        assertFalse(Capability.WINDOW_FID_POSITION in unavailableMerged.capabilities)
    }

    @Test
    fun `tpms unavailable drops the tyre pressure reads`() {
        val base = CarProfile(
            identity = CarIdentity(autoType = 162),
            reads = AddressTable.of(
                listOf(
                    ReadTarget("speed", FidAddress(1013, 1), 7),
                    ReadTarget("tirePressFL", FidAddress(1016, 2), 5),
                    ReadTarget("tirePressRR", FidAddress(1016, 3), 5),
                ),
            ),
        )
        val block = ProfileOverride.parse(
            """{ "id": "no-tpms", "match": { "autoTypes": [162] }, "strategies": { "tpms": "UNAVAILABLE" } }""",
        )
        val merged = CarProfileMerge.apply(base, block)
        assertFalse(merged.reads.supports("tirePressFL"))
        assertFalse(merged.reads.supports("tirePressRR"))
        assertTrue(merged.reads.supports("speed"))
        assertEquals(2, merged.reads.notes.count { it.reason == "tpms unavailable by no-tpms" })
    }

    @Test
    fun `remove drops a field the car does not have`() {
        val block = ProfileOverride.parse(
            """{ "id": "no-tpms", "match": { "autoTypes": [162] }, "reads": { "speed": { "remove": true } } }""",
        )
        val merged = CarProfileMerge.apply(baseProfile(), block)
        assertFalse(merged.reads.supports("speed"))
        assertTrue(merged.reads.supports("gear"))
    }

    @Test
    fun `method-area strategy keeps its capability without window area reads`() {
        // The area/state codes come from the firmware catalog, not the reads table, so the
        // merge must not drop a block's declaration just because reads know no windowArea* field.
        val base = baseProfile().copy(reads = AddressTable.of(listOf(ReadTarget("speed", FidAddress(1013, 1), 7))))
        val block = ProfileOverride.parse(
            """{ "id": "x", "match": { "autoTypes": [162] }, "strategies": { "windows": "METHOD_AREA" }, "capabilities": { "add": ["WINDOW_METHOD_CHANNEL"] } }""",
        )
        val merged = CarProfileMerge.apply(base, block)
        assertTrue(Capability.WINDOW_METHOD_CHANNEL in merged.capabilities)
        assertEquals(WindowStrategy.METHOD_AREA, merged.strategies.windows)
    }

    // ─── strict parsing ──────────────────────────────────────────────────────

    @Test
    fun `unconditioned block is refused`() {
        val failure = runCatching {
            ProfileOverride.parse("""{ "id": "sweep", "match": {}, "reads": { "speed": { "device": 1, "fid": 2, "transact": 5 } } }""")
        }.exceptionOrNull()
        assertTrue(failure is ProfileOverride.Invalid)
    }

    @Test
    fun `typo in a capability name is reported, not dropped`() {
        val failure = runCatching {
            ProfileOverride.parse("""{ "id": "t", "match": { "autoTypes": [1] }, "capabilities": { "add": ["WINDOW_METHODE_CHANNEL"] } }""")
        }.exceptionOrNull()
        assertTrue(
            "expected the typo to be named, got $failure",
            failure is ProfileOverride.Invalid && failure.message!!.contains("WINDOW_METHODE_CHANNEL"),
        )
    }

    @Test
    fun `hvCurrent strategy is parsed and merged into the profile`() {
        val block = ProfileOverride.parse(
            """{ "id": "song-plus-can", "match": { "autoTypes": [162] }, "strategies": { "hvCurrent": "CAN_INT" } }""",
        )
        assertEquals(HvCurrentStrategy.CAN_INT, block.hvCurrentStrategy)
        val merged = CarProfileMerge.applyAll(baseProfile(), listOf(block))
        assertEquals(HvCurrentStrategy.CAN_INT, merged.profile.strategies.hvCurrent)
    }

    @Test
    fun `windowEncoding strategy is parsed and merged into the profile`() {
        val block = ProfileOverride.parse(
            """{ "id": "song-pro-binary", "match": { "autoTypes": [162] }, "strategies": { "windowEncoding": "BINARY" } }""",
        )
        assertEquals(WindowStateEncoding.BINARY, block.windowEncoding)
        val merged = CarProfileMerge.applyAll(baseProfile(), listOf(block))
        assertEquals(WindowStateEncoding.BINARY, merged.profile.strategies.windowEncoding)
        // An unset block leaves the default detent grid in place.
        assertEquals(WindowStateEncoding.DETENT, baseProfile().strategies.windowEncoding)
    }

    @Test
    fun `unknown strategy key is refused`() {
        val failure = runCatching {
            ProfileOverride.parse(
                """{ "id": "t", "match": { "autoTypes": [1] }, "strategies": { "hvCurrentt": "CAN_INT" } }""",
            )
        }.exceptionOrNull()
        assertTrue(failure is ProfileOverride.Invalid && failure.message!!.contains("hvCurrentt"))
    }

    @Test
    fun `unknown top-level key is refused`() {
        val failure = runCatching {
            ProfileOverride.parse("""{ "id": "t", "match": { "autoTypes": [1] }, "capabilitiez": {} }""")
        }.exceptionOrNull()
        assertTrue(failure is ProfileOverride.Invalid && failure.message!!.contains("capabilitiez"))
    }

    @Test
    fun `transact must be a known call kind`() {
        val failure = runCatching {
            ProfileOverride.parse("""{ "id": "t", "match": { "autoTypes": [1] }, "reads": { "speed": { "device": 1, "fid": 2, "transact": 9 } } }""")
        }.exceptionOrNull()
        assertTrue(failure is ProfileOverride.Invalid && failure.message!!.contains("transact"))
    }

    @Test
    fun `remove and an address together is contradictory`() {
        val failure = runCatching {
            ProfileOverride.parse("""{ "id": "t", "match": { "autoTypes": [1] }, "reads": { "speed": { "remove": true, "device": 1, "fid": 2, "transact": 5 } } }""")
        }.exceptionOrNull()
        assertTrue(failure is ProfileOverride.Invalid)
    }

    // ─── profile as the injection seam ───────────────────────────────────────

    @Test
    fun `unknown profile answers cannot rather than guessing`() {
        val profile = CarProfile.UNKNOWN
        assertFalse(profile.canWrite("hud_toggle"))
        assertFalse(profile.supports(Capability.HUD))
        assertFalse(profile.reads.supports("speed"))
    }

    @Test
    fun `note render keeps the address transition legible for the dump`() {
        val line = AddressNote(
            field = "mileage",
            symbol = "Statistic.STATISTIC_TOTAL_MILEAGE",
            constant = FidAddress(1014, 100),
            used = FidAddress(1014, 200),
            candidate = FidAddress(1014, 300),
            source = AddressSource.REJECTED,
            reason = "out of range",
        ).render()
        assertTrue(line.contains("mileage"))
        assertTrue(line.contains("fid=100→200"))
        assertTrue(line.contains("catalog=300"))
        assertTrue(line.contains("rejected (out of range)"))
    }
}
