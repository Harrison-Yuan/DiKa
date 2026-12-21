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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * Issue #197 (alibek44, DiLink 3.0 trinket, 3.15.5): the dedicated open/close fid is accepted
 * and moves nothing, while the percent fid on the same door works. The log shape:
 *
 *   doWrite OK: action=window_driver_open dev=1001 fid=1125122104 value=1 ...
 *   window readback action=window_driver_open ... before=0 after=0,0 verdict=не сдвинулось
 *   window readback action=window_driver_pos ... before=0 after=10 verdict=moved
 *   window channel: PERCENT
 *
 * The retry fires only on a car that is on the PERCENT channel — decided or decided by the
 * probe the retry runs once a pane is SEEN stuck — and must leave percent-capable DiLink 5.0
 * cars (where the dedicated fids work, so nothing is ever seen stuck) untouched.
 */
class VehicleApiWindowFallbackTest {

    /** The car the api reads its window/trunk addresses from; the stubs are set at the same ones. */
    private val writes = WriteTable.build(BuiltinWrites.LIVE_VALIDATED + BuiltinWrites.CANDIDATE_UNVALIDATED)
    private val profile = AppCarProfileSource().apply { publishWrites(writes) }

    private companion object {
        const val DEV = 1001
        const val DRIVER_OPEN_FID = 1125122104
        const val DRIVER_POS_FID = 1276219408
        const val PASSENGER_POS_FID = 1276219424
        const val REAR_LEFT_POS_FID = 1276219416
        const val REAR_RIGHT_POS_FID = 1276219432
        const val DRIVER_READ_FID = 947912728
        const val PASSENGER_READ_FID = 1267728400
        const val REAR_LEFT_READ_FID = 947912736
        const val REAR_RIGHT_READ_FID = 947912752
        const val PASSENGER_CTRL_FID = 1125122107
    }

    private val autoservice: AutoserviceClient = mockk(relaxed = true)
    private val writeLogDao: VehicleWriteLogDao = mockk(relaxed = true)
    private val helper: HelperClient = mockk<HelperClient>().also {
        coEvery { it.write(any(), any(), any()) } returns true
    }

    private val seatStore = object : SeatChannelStore {
        override fun winner() = SeatChannel.UNKNOWN
        override fun setWinner(channel: SeatChannel) = Unit
        override fun reprobeExhausted() = false
        override fun claimReprobe() = true
    }

    private fun fixedStore(channel: WindowChannel) = object : WindowChannelStore {
        override fun winner() = channel
        override fun setWinner(channel: WindowChannel) = Unit
        override fun ctrlCandidateAtMs() = 0L
        override fun setCtrlCandidateAtMs(ts: Long) = Unit
    }

    /** Unconfined readback scope so every "before" sample is taken before its write. */
    private fun api(channel: WindowChannel): VehicleApiImpl = VehicleApiImpl(
        autoservice, helper, writeLogDao, seatStore, fixedStore(channel),
        carProfile = profile,
    ).also { it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }

    /** Window positions the readback sees, in order; the last one repeats once used up. */
    private fun positions(vararg samples: Int?) {
        val queue = ArrayDeque(samples.toList())
        coEvery { autoservice.getIntRaw(any(), any()) } coAnswers {
            if (queue.size > 1) queue.removeFirst() else queue.first()
        }
    }

    @Test fun `stuck open on a percent car is re-sent as a percent write`() = runTest {
        // before=0, two verification reads still 0 → stuck; the percent write then moves it.
        positions(0, 0, 0, 0, 60)

        val result = api(WindowChannel.PERCENT).dispatch("主驾打开100")

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_OPEN_FID, 1) }
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_POS_FID, 100) }
    }

    @Test fun `stuck close on a percent car is re-sent as a percent zero`() = runTest {
        positions(100, 100, 100, 100, 40)

        val result = api(WindowChannel.PERCENT).dispatch("主驾打开0")

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_POS_FID, 0) }
    }

    @Test fun `a percent write that also fails to move is reported as a failure`() = runTest {
        positions(0)

        val result = api(WindowChannel.PERCENT).dispatch("主驾打开100")

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as VehicleWriteError.ReadbackMismatch
        assertTrue(err.message!!, err.message!!.contains("не сдвинулось"))
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_POS_FID, 100) }
    }

    @Test fun `a pane that moved on the dedicated fid is never re-sent`() = runTest {
        positions(0, 70)

        assertTrue(api(WindowChannel.PERCENT).dispatch("主驾打开100").isSuccess)
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_OPEN_FID, 1) }
        coVerify(exactly = 0) { helper.write(DEV, DRIVER_POS_FID, any()) }
    }

    /** raw 255 on the passenger/rear doors of that firmware: their verdict is blind, so they
     *  ride along with the door that WAS seen stuck. A blind second readback claims nothing,
     *  so the command still reports success. */
    @Test fun `blind doors ride along with a door that was seen stuck`() = runTest {
        coEvery { autoservice.getIntRaw(DEV, DRIVER_READ_FID) } returns 0
        coEvery { autoservice.getIntRaw(DEV, PASSENGER_READ_FID) } returns null
        coEvery { autoservice.getIntRaw(DEV, REAR_LEFT_READ_FID) } returns null
        coEvery { autoservice.getIntRaw(DEV, REAR_RIGHT_READ_FID) } returns null

        assertTrue(api(WindowChannel.PERCENT).dispatch("车窗全开").isFailure)
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_POS_FID, 100) }
        coVerify(exactly = 1) { helper.write(DEV, PASSENGER_POS_FID, 100) }
        coVerify(exactly = 1) { helper.write(DEV, REAR_LEFT_POS_FID, 100) }
        coVerify(exactly = 1) { helper.write(DEV, REAR_RIGHT_POS_FID, 100) }
    }

    /** Fleet safety (#79): with nothing observed to be stuck, a percent-capable car makes
     *  exactly the writes it made before, even when its position reads all fail. */
    @Test fun `blind doors alone are never re-sent`() = runTest {
        positions(null)

        assertTrue(api(WindowChannel.PERCENT).dispatch("车窗全开").isSuccess)
        coVerify(exactly = 0) { helper.write(DEV, DRIVER_POS_FID, any()) }
        coVerify(exactly = 0) { helper.write(DEV, PASSENGER_POS_FID, any()) }
    }

    /** #242 e2 (bugtri/l242_b.txt): the driver window readback answers raw 255, which is not a
     *  sentinel [com.dika.app.data.autoservice.SentinelDecoder] knows but is not a real
     *  0..100 position either. Left undecoded, 255 read as a real "before" position made the
     *  pane look stuck (before=255, after=255, no movement) and triggered an extra +1 % write
     *  (nudgeSameTarget, 50 -> 51). Treated as blind like a failed read (null), the write is
     *  reported as a success with nothing to re-send. */
    @Test fun `raw 255 readback is blind, not a real position stuck at 255`() = runTest {
        coEvery { autoservice.getIntRaw(DEV, DRIVER_READ_FID) } returns 255

        val result = api(WindowChannel.PERCENT).doWrite("window_driver_pos", 50)

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_POS_FID, 50) }
        coVerify(exactly = 0) { helper.write(DEV, DRIVER_POS_FID, 51) }
    }

    /** Same #242 class on the verification read: a real "before" (100) followed by an
     *  out-of-range readback (101) is no evidence, not "did not move", so no +1 % nudge. */
    @Test fun `out of range verification read is blind, no nudge`() = runTest {
        positions(100, 101)

        val result = api(WindowChannel.PERCENT).doWrite("window_driver_pos", 50)

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_POS_FID, 50) }
        coVerify(exactly = 0) { helper.write(DEV, DRIVER_POS_FID, 51) }
    }

    @Test fun `a CTRL car never gets the percent retry`() = runTest {
        positions(0)

        val result = api(WindowChannel.CTRL).dispatch("主驾打开100")

        assertTrue(result.isFailure)
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_OPEN_FID, 1) }
        coVerify(exactly = 0) { helper.write(DEV, DRIVER_POS_FID, any()) }
    }

    /** The #197 car of 2026-12-19: a dedicated open/close command is never routed through
     *  WindowChannelRouter, so such a car stays UNKNOWN forever and the retry — gated on a
     *  decided PERCENT — could never fire. Once a pane is SEEN stuck the retry probes the
     *  channel: windowFL answers a real percent → PERCENT → the fallback re-sends the door. */
    @Test fun `an undecided car is probed once a pane is seen stuck`() = runTest {
        coEvery { helper.read(DEV, DRIVER_READ_FID, any()) } returns 0L
        positions(0, 0, 0, 0, 60)

        val result = api(WindowChannel.UNKNOWN).dispatch("主驾打开100")

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_POS_FID, 100) }
    }

    /** #79 fleet safety: the stuck-observed probe must not invent a channel — a car whose
     *  probe cannot decide (daemon silent, sentinels) never gets an extra write. */
    @Test fun `an undecided car with an inconclusive probe never gets the percent retry`() = runTest {
        positions(0)

        val result = api(WindowChannel.UNKNOWN).dispatch("主驾打开100")

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { helper.write(DEV, DRIVER_POS_FID, any()) }
    }

    @Test fun `all four doors stuck on a percent car fall back per door`() = runTest {
        positions(0)

        api(WindowChannel.PERCENT).dispatch("车窗全开")

        coVerify(exactly = 1) { helper.write(DEV, DRIVER_POS_FID, 100) }
        coVerify(exactly = 1) { helper.write(DEV, PASSENGER_POS_FID, 100) }
        coVerify(exactly = 1) { helper.write(DEV, REAR_LEFT_POS_FID, 100) }
        coVerify(exactly = 1) { helper.write(DEV, REAR_RIGHT_POS_FID, 100) }
    }

    /** Song L (#97) again: the fallback burst is a burst of window writes like any other, so the
     *  re-sends keep the same 150 ms spacing the composite dispatch uses — back-to-back writes
     *  are all accepted and the first panes never move. */
    @Test fun `the fallback writes keep the composite stagger`() = runTest {
        positions(0)
        val sentAt = mutableListOf<Long>()
        val clock = testScheduler
        val posFids = setOf(DRIVER_POS_FID, PASSENGER_POS_FID, REAR_LEFT_POS_FID, REAR_RIGHT_POS_FID)
        coEvery { helper.write(DEV, any(), any()) } coAnswers {
            if (secondArg<Int>() in posFids) sentAt += clock.currentTime
            true
        }

        api(WindowChannel.PERCENT).dispatch("车窗全开")

        assertEquals(4, sentAt.size)
        val gaps = sentAt.zipWithNext { a, b -> b - a }
        assertTrue(gaps.toString(), gaps.all { it >= 150 })
    }

    // ── Trunk without a tailgate subsystem (Song Pro DM-i, manual lid, driver log 2026-12-19) ──

    // The trunk fids come from the competitor JSON asset, which the JVM fixtures do not load;
    // the entries mirror it exactly (dev/fid/value, per the car's own fid-resolve dump).
    private fun trunkApi(channel: WindowChannel = WindowChannel.PERCENT): VehicleApiImpl {
        val trunkEntries = listOf(
            WriteAction("open_trunk", 1001, 1125122080, null, 1, 1, "trunk", true, "live-car-2026-12-19"),
            WriteAction("close_trunk", 1001, 1125122080, null, 3, 3, "trunk", true, "live-car-2026-12-19"),
        )
        val full = WriteTable.build(BuiltinWrites.LIVE_VALIDATED + BuiltinWrites.CANDIDATE_UNVALIDATED + trunkEntries)
        val fullProfile = AppCarProfileSource().apply { publishWrites(full) }
        return VehicleApiImpl(
            autoservice, helper, writeLogDao, seatStore, fixedStore(channel),
            carProfile = fullProfile,
        ).also { it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }
    }

    /** The voice-ctrl trunk fid is accepted and moves nothing when the body ECU has no tailgate
     *  at all — the position fid answers a definite no-data sentinel. The driver must hear
     *  "no powered tailgate", not "done". */
    @Test fun `trunk open refused when the car answers no tailgate position`() = runTest {
        val trunk = profile.profile.read("trunk").address
        coEvery { helper.read(trunk.device, trunk.fid) } returns -10011L

        val result = trunkApi().doWrite("open_trunk", 1)

        assertTrue(result.exceptionOrNull() is VehicleWriteError.NotEquipped)
        coVerify(exactly = 0) { helper.write(DEV, 1125122080, any()) }
    }

    @Test fun `trunk close still writes when a tailgate position is reported`() = runTest {
        val trunk = profile.profile.read("trunk").address
        coEvery { helper.read(trunk.device, trunk.fid) } returns 2L // 2=closed: the subsystem exists

        assertTrue(trunkApi().doWrite("close_trunk", 3).isSuccess)
        coVerify(exactly = 1) { helper.write(DEV, 1125122080, 3) }
    }

    /** A failed or hung read is not evidence of absence: the write goes out exactly as before. */
    @Test fun `a transient trunk state read failure is not evidence of absence`() = runTest {
        val trunk = profile.profile.read("trunk").address
        coEvery { helper.read(trunk.device, trunk.fid) } throws IllegalStateException("binder mute")

        assertTrue(trunkApi().doWrite("close_trunk", 3).isSuccess)
        coVerify(exactly = 1) { helper.write(DEV, 1125122080, 3) }
    }

    /** ATTO3 follow-up (car log 20:46): the passenger/rear doors read raw 255 on this firmware,
     *  so a stuck observation — the evidence the in-command retry needs — can NEVER form there,
     *  and every dedicated write to those doors died silently while the app claimed success.
     *  Once the driver door proved "ctrl stuck, percent moved", the next door must go straight
     *  to its percent twin without ever paying the dead ctrl write. */
    @Test fun `a confirmed dead family re-routes the next door without a ctrl write`() = runTest {
        var dead = false
        val store = object : WindowChannelStore {
            override fun winner() = WindowChannel.PERCENT
            override fun setWinner(channel: WindowChannel) = Unit
            override fun ctrlCandidateAtMs() = 0L
            override fun setCtrlCandidateAtMs(ts: Long) = Unit
            override fun ctrlFamilyDead() = dead
            override fun setCtrlFamilyDead(value: Boolean) { dead = value }
        }
        val impl = VehicleApiImpl(autoservice, helper, writeLogDao, seatStore, store, carProfile = profile)
            .also { it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }

        // Phase 1: the driver pane is SEEN stuck on ctrl and moved by the percent twin.
        positions(0, 0, 0, 0, 60)
        assertTrue(impl.dispatch("主驾打开100").isSuccess)
        assertTrue("the moved twin must arm the dead-family memory", dead)

        // Phase 2: the blind passenger door: percent twin written directly, ctrl fid untouched.
        coEvery { autoservice.getIntRaw(any(), any()) } returns 255
        assertTrue(impl.dispatch("副驾打开100").isSuccess)
        coVerify(exactly = 1) { helper.write(DEV, PASSENGER_POS_FID, 100) }
        coVerify(exactly = 0) { helper.write(DEV, PASSENGER_CTRL_FID, any()) }
    }
}
