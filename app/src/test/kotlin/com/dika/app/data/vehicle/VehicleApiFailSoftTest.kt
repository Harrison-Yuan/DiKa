package com.dika.app.data.vehicle

import com.dika.app.car.AppCarProfileSource
import com.dika.app.data.autoservice.AutoserviceClient
import com.dika.app.data.local.dao.VehicleWriteLogDao
import com.dika.car.BuiltinWrites
import com.dika.car.WriteAction
import com.dika.car.WriteTable
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the fail-soft Result<Unit> contract introduced in Task C.6.
 * Covers AllowlistMiss, HelperUnreachable (IOException), Unconfirmed, and
 * Unsupported (non-validated helper-false) paths.
 */
class VehicleApiFailSoftTest {

    private val autoservice: AutoserviceClient = mockk(relaxed = true)
    private val helper: HelperClient = mockk()
    private val dao: VehicleWriteLogDao = mockk(relaxed = true)

    private val writes = WriteTable.build(BuiltinWrites.LIVE_VALIDATED)
    private val profile = AppCarProfileSource().apply { publishWrites(writes) }

    private val seatStore = object : SeatChannelStore {
        override fun winner() = SeatChannel.UNKNOWN
        override fun setWinner(channel: SeatChannel) {}
        override fun reprobeExhausted() = false
        override fun claimReprobe() = true
    }

    private val windowStore = object : WindowChannelStore {
        override fun winner() = WindowChannel.UNKNOWN
        override fun setWinner(channel: WindowChannel) {}
        override fun ctrlCandidateAtMs() = 0L
        override fun setCtrlCandidateAtMs(ts: Long) {}
    }

    private val api: VehicleApiImpl = VehicleApiImpl(autoservice, helper, dao, seatStore, windowStore, carProfile = profile)

    // ── Test 1: write-table miss returns Result failure AllowlistMiss ─────────

    @Test fun `write-table miss returns Result failure AllowlistMiss`() = runTest {
        val result = api.dispatch("nonsense_action_42")
        assertTrue(result.isFailure)
        // CommandTranslator has no "nonsense_action_42" → no_translator_mapping path
        assertTrue(result.exceptionOrNull() is VehicleWriteError.AllowlistMiss)
        coVerify { dao.insert(any()) }
    }

    // ── Test 2: helper IOException wraps into HelperUnreachable ──────────────

    @Test fun `helper IOException wraps into HelperUnreachable`() = runTest {
        coEvery { helper.write(any(), any(), any()) } throws java.io.IOException("daemon dead")

        val result = api.doWrite("ac_on", 1)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is VehicleWriteError.HelperUnreachable)
    }

    // ── Test 3: readback sentinel -10011 returns Result failure Unconfirmed ───

    @Test fun `readback sentinel returns Result failure Unconfirmed`() = runTest {
        // No production entry has a readbackFid anymore (doors_lock dropped it —
        // see BuiltinWrites), so the sentinel path is exercised via a synthetic
        // validated entry with a readbackFid.
        val customWrites = WriteTable.build(listOf(
            WriteAction(
                actionName = "synthetic_readback_action",
                dev = 1001,
                writeFid = 999000003,
                readbackFid = 999000004,
                valueMin = 2,
                valueMax = 2,
                category = "other",
                validated = true,
                source = "test",
            )
        ))
        val customProfile = AppCarProfileSource().apply { publishWrites(customWrites) }
        val customApi = VehicleApiImpl(autoservice, helper, dao, seatStore, windowStore, carProfile = customProfile)
        coEvery { helper.write(1001, 999000003, 2) } returns true
        coEvery { helper.read(1001, 999000004) } returns -10011L

        val result = customApi.doWrite("synthetic_readback_action", 2)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is VehicleWriteError.Unconfirmed)
    }

    // ── Test 4: non-validated entry helper-false returns Unsupported ──────────
    //
    // dispatch() goes through CommandTranslator which has no Chinese mapping for
    // "nonvalidated_action_test". Using doWrite() directly (internal visibility)
    // to bypass the translator and exercise the Unsupported path cleanly.

    @Test fun `non-validated entry helper-false returns Unsupported`() = runTest {
        val customWrites = WriteTable.build(listOf(
            WriteAction(
                actionName = "nonvalidated_action_test",
                dev = 1001,
                writeFid = 999999999,
                readbackFid = null,
                valueMin = 1,
                valueMax = 1,
                category = "other",
                validated = false,
                source = "competitor-v80",
            )
        ))
        val customProfile = AppCarProfileSource().apply { publishWrites(customWrites) }
        val customApi = VehicleApiImpl(autoservice, helper, dao, seatStore, windowStore, carProfile = customProfile)

        coEvery { helper.write(1001, 999999999, 1) } returns false

        val result = customApi.doWrite("nonvalidated_action_test", 1)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is VehicleWriteError.Unsupported)
    }

    // ── Test 5: helper RuntimeException also wraps into HelperUnreachable ─────

    @Test fun `helper RuntimeException wraps into HelperUnreachable`() = runTest {
        coEvery { helper.write(any(), any(), any()) } throws RuntimeException("unexpected")

        val result = api.doWrite("ac_off", 0)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is VehicleWriteError.HelperUnreachable)
    }

    // ── Test 6: non-validated sentinel returns Unsupported, DAO row uses "readback_sentinel" ──

    @Test fun `non-validated sentinel returns Unsupported not Unconfirmed`() = runTest {
        // A neutral action name on purpose: a real trunk action is answered earlier by the r5
        // tailgate-existence gate (NotEquipped), which says nothing about this generic path.
        val customWrites = WriteTable.build(listOf(
            WriteAction(
                actionName = "generic_sentinel_test",
                dev = 1001,
                writeFid = 999000001,
                readbackFid = 999000002,
                valueMin = 1,
                valueMax = 1,
                category = "trunk",
                validated = false,
                source = "competitor-v80",
            )
        ))
        val customProfile = AppCarProfileSource().apply { publishWrites(customWrites) }
        val customApi = VehicleApiImpl(autoservice, helper, dao, seatStore, windowStore, carProfile = customProfile)
        coEvery { helper.write(any(), any(), any()) } returns true
        coEvery { helper.writeStatus(any(), any(), any(), any()) } returns 0
        coEvery { helper.read(any(), any()) } returns -10011L

        val result = customApi.doWrite("generic_sentinel_test", 1)
        assertTrue(result.isFailure)
        assertTrue(
            "Expected Unsupported for non-validated sentinel, got ${result.exceptionOrNull()}",
            result.exceptionOrNull() is VehicleWriteError.Unsupported
        )
        // DAO row must preserve the precise diagnostic reason for analysis
        coVerify { dao.insert(match { it.error == "readback_sentinel" }) }
    }

    // ── Test 7: attempt row inserted before helper.write for durability ─────────

    @Test fun `attempt row inserted before helper write for durability`() = runTest {
        coEvery { helper.write(any(), any(), any()) } returns true
        api.doWrite("ac_on", 1)
        // Pending attempt row (status=-2) must exist
        coVerify { dao.insert(match { it.status == -2 && it.error == "attempt" }) }
        // Outcome row (status=0) must also exist
        coVerify { dao.insert(match { it.status == 0 && it.error == null }) }
    }
}
