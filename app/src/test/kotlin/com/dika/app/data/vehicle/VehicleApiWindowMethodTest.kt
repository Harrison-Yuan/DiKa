package com.dika.app.data.vehicle

import com.dika.app.car.AppCarProfileSource
import com.dika.app.data.autoservice.AutoserviceClient
import com.dika.app.data.local.dao.VehicleWriteLogDao
import com.dika.app.data.nativestack.FidCatalog
import com.dika.car.BuiltinWrites
import com.dika.car.ProfileBlocks
import com.dika.car.ProfileOverride
import com.dika.car.WindowStateEncoding
import com.dika.car.WindowStrategy
import com.dika.car.WriteTable
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 549: the method-level detent channel for cars whose passenger/rear windows answer NOTHING on
 * the fid paths (Song Pro DM-i, fidrec 2026-12-20: accepted writes, zero state events even for
 * the physical switches). The area and state numbers come from this car's own catalog — the test
 * pins the gate (switch + probe + resolved symbols), the detent mapping and the untouched driver
 * pane.
 */
class VehicleApiWindowMethodTest {

    private companion object {
        const val DEV = 1001
        const val DRIVER_POS_FID = 1276219408
        const val PASSENGER_POS_FID = 1276219424
        const val AREA_RF = 3
        const val AREA_RL = 4
        const val AREA_RR = 5
        const val STATE_OPEN = 1
        const val STATE_CLOSED = 2
        // 553: the Song Pro's dedicated window family — values deliberately distinct from the door
        // codes so the tests can prove which table the write came from.
        const val WIN_AREA_RF = 11
        const val WIN_AREA_RR = 13
        const val CTRL_FULL = 1
        const val CTRL_CLOSE = 2
        const val CTRL_HALF = 4
        const val CTRL_BREATH = 5
        const val BINARY_CLOSED = 0
    }

    private val autoservice: AutoserviceClient = mockk(relaxed = true)
    private val writeLogDao: VehicleWriteLogDao = mockk(relaxed = true)

    private val writes = WriteTable.build(
        BuiltinWrites.LIVE_VALIDATED + BuiltinWrites.CANDIDATE_UNVALIDATED
    )
    private val profile = AppCarProfileSource().apply { publishWrites(writes) }

    private val seatStore = object : SeatChannelStore {
        override fun winner() = SeatChannel.UNKNOWN
        override fun setWinner(channel: SeatChannel) = Unit
        override fun reprobeExhausted() = false
        override fun claimReprobe() = true
    }

    private fun store(channel: WindowChannel, methodOn: Boolean) = object : WindowChannelStore {
        override fun winner() = channel
        override fun setWinner(channel: WindowChannel) = Unit
        override fun ctrlCandidateAtMs() = 0L
        override fun setCtrlCandidateAtMs(ts: Long) = Unit
        override fun methodChannelEnabled() = methodOn
    }

    private val catalog = FidCatalog(
        symbols = mapOf(
            "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_LEFT_FRONT" to 1,
            "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_RIGHT_FRONT" to AREA_RF,
            "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_LEFT_REAR" to AREA_RL,
            "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_RIGHT_REAR" to AREA_RR,
            "BYDAutoBodyworkDevice.BODYWORK_STATE_OPEN" to STATE_OPEN,
            "BYDAutoBodyworkDevice.BODYWORK_STATE_CLOSED" to STATE_CLOSED,
            // Present so the percent fid writes keep the normal helper.write path (the symbol-
            // absent watcher would otherwise reroute them through writeStatus).
            "Bodywork.BODYWORK_LF_WINDOW_TARGET_POSITION_SET" to DRIVER_POS_FID,
            "Bodywork.BODYWORK_LR_WINDOW_TARGET_POSITION_SET" to 1276219416,
            "Bodywork.BODYWORK_RF_WINDOW_TARGET_POSITION_SET" to PASSENGER_POS_FID,
            "Bodywork.BODYWORK_RR_WINDOW_TARGET_POSITION_SET" to 1276219432,
        ),
        devices = emptyMap(),
    )

    /** The 552 on-car table: CMD_WINDOW_* areas, the WINDOW_* detent grid, and STATE_CLOSED=0
     *  (= WINDOW_INVALID on the control input) exactly as the real firmware declares it. */
    private val ctrlCatalog = FidCatalog(
        symbols = mapOf(
            "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_RIGHT_FRONT" to AREA_RF,
            "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_LEFT_REAR" to AREA_RL,
            "BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_RIGHT_REAR" to AREA_RR,
            "BYDAutoBodyworkDevice.BODYWORK_CMD_WINDOW_RIGHT_FRONT" to WIN_AREA_RF,
            "BYDAutoBodyworkDevice.BODYWORK_CMD_WINDOW_RIGHT_REAR" to WIN_AREA_RR,
            "BYDAutoBodyworkDevice.WINDOW_OPEN_FULL" to CTRL_FULL,
            "BYDAutoBodyworkDevice.WINDOW_CLOSE" to CTRL_CLOSE,
            "BYDAutoBodyworkDevice.WINDOW_OPEN_HALF" to CTRL_HALF,
            "BYDAutoBodyworkDevice.WINDOW_BREATH" to CTRL_BREATH,
            "BYDAutoBodyworkDevice.BODYWORK_STATE_OPEN" to STATE_OPEN,
            "BYDAutoBodyworkDevice.BODYWORK_STATE_CLOSED" to 0,
            "Bodywork.BODYWORK_LF_WINDOW_TARGET_POSITION_SET" to DRIVER_POS_FID,
            "Bodywork.BODYWORK_LR_WINDOW_TARGET_POSITION_SET" to 1276219416,
            "Bodywork.BODYWORK_RF_WINDOW_TARGET_POSITION_SET" to PASSENGER_POS_FID,
            "Bodywork.BODYWORK_RR_WINDOW_TARGET_POSITION_SET" to 1276219432,
        ),
        devices = emptyMap(),
    )

    private fun helper(
        probe: String?,
        writeRc: Int?,
        percent: Int? = null,
        permit: Int? = null,
    ): HelperClient = mockk<HelperClient>().also {
        coEvery { it.write(any(), any(), any()) } returns true
        coEvery { it.writeStatus(any(), any(), any()) } returns 1
        coEvery { it.windowMethodProbe() } returns probe
        coEvery { it.windowMethodWrite(any(), any()) } returns writeRc
        coEvery { it.windowMethodRead(any()) } returns writeRc
        coEvery { it.windowMethodPercent(any()) } returns percent
        coEvery { it.windowMethodPermit() } returns permit
    }

    /**
     * 557: the method channel has no position feedback this app is allowed to trust — on the car it
     * exists for, every write answered rc=0 while the glass never moved. A dispatched write is
     * therefore reported as sent-and-unconfirmed, never as done.
     */
    private fun assertUnconfirmed(result: Result<Unit>, action: String) {
        val err = result.exceptionOrNull()
        assertTrue("expected Unconfirmed for $action, got $result", err is VehicleWriteError.Unconfirmed)
        assertEquals(action, (err as VehicleWriteError.Unconfirmed).action)
    }

    private fun api(
        helper: HelperClient,
        methodOn: Boolean,
        catalog: FidCatalog? = this.catalog,
    ): VehicleApiImpl = VehicleApiImpl(
        autoservice, helper, writeLogDao, seatStore, store(WindowChannel.PERCENT, methodOn),
        rearCatalog = { catalog },
        windowMethod = WindowMethodChannel(helper, { catalog }, store(WindowChannel.PERCENT, methodOn)),
        carProfile = profile).also { it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }

    @Test fun `an enabled passenger pane goes out on the method channel, not the fid`() = runTest {
        val helper = helper("class=BYDAutoBodyworkDevice write=true read=true all=false", writeRc = 0)

        val result = api(helper, methodOn = true).doWrite("window_passenger_pos", 100)

        assertUnconfirmed(result, "window_passenger_pos")
        coVerify(exactly = 1) { helper.windowMethodWrite(AREA_RF, STATE_OPEN) }
        coVerify(exactly = 0) { helper.write(DEV, PASSENGER_POS_FID, any()) }
    }

    @Test fun `a zero target maps to the firmware CLOSED state`() = runTest {
        val helper = helper("write=true", writeRc = 0)

        assertUnconfirmed(api(helper, methodOn = true).doWrite("window_passenger_pos", 0), "window_passenger_pos")
        coVerify(exactly = 1) { helper.windowMethodWrite(AREA_RF, STATE_CLOSED) }
    }

    @Test fun `the driver pane never uses the method channel`() = runTest {
        val helper = helper("write=true", writeRc = 0)
        coEvery { autoservice.getIntRaw(any(), any()) } returns null

        assertTrue(api(helper, methodOn = true).doWrite("window_driver_pos", 50).isSuccess)
        coVerify(exactly = 0) { helper.windowMethodWrite(any(), any()) }
        coVerify(exactly = 1) { helper.write(DEV, DRIVER_POS_FID, 50) }
    }

    @Test fun `a profile selecting METHOD_AREA enables the channel without the manual switch`() = runTest {
        val helper = helper("class=BYDAutoBodyworkDevice write=true read=true all=false", writeRc = 0)
        val off = store(WindowChannel.PERCENT, methodOn = false)
        val channel = WindowMethodChannel(
            helper, { catalog }, off,
            strategy = { WindowStrategy.METHOD_AREA },
        )
        assertTrue(channel.enabled())
        val api = VehicleApiImpl(
            autoservice, helper, writeLogDao, seatStore, off,
            rearCatalog = { catalog }, windowMethod = channel, carProfile = profile,
        ).also { it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }

        assertUnconfirmed(api.doWrite("window_passenger_pos", 100), "window_passenger_pos")
        coVerify(exactly = 1) { helper.windowMethodWrite(AREA_RF, STATE_OPEN) }
        coVerify(exactly = 0) { helper.write(DEV, PASSENGER_POS_FID, any()) }
    }

    @Test fun `the channel reports whether the profile enabled it`() {
        val byProfile = WindowMethodChannel(
            helper("write=true", writeRc = 0), { catalog }, store(WindowChannel.PERCENT, false),
            strategy = { WindowStrategy.METHOD_AREA },
        )
        assertTrue(byProfile.enabledByProfile())
        assertTrue(byProfile.enabled())
        val bySwitch = WindowMethodChannel(
            helper("write=true", writeRc = 0), { catalog }, store(WindowChannel.PERCENT, true),
        )
        assertFalse(bySwitch.enabledByProfile())
        assertTrue(bySwitch.enabled())
    }

    @Test fun `a profile marking windows unavailable refuses the write without dispatching`() = runTest {
        val helper = helper("write=true", writeRc = 0)
        val block = ProfileOverride.parse(
            """{ "id": "no-windows", "match": { "autoTypes": [1] }, "strategies": { "windows": "UNAVAILABLE" } }""",
        )
        val source = AppCarProfileSource(WriteTable.EMPTY, ProfileBlocks.Loaded(listOf(block), emptyList())).apply {
            publishAutoType(1)
            publishWrites(writes)
        }
        val api = VehicleApiImpl(
            autoservice, helper, writeLogDao, seatStore, store(WindowChannel.PERCENT, true),
            rearCatalog = { catalog },
            windowMethod = WindowMethodChannel(helper, { catalog }, store(WindowChannel.PERCENT, true)),
            carProfile = source,
        ).also { it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }

        val err = api.doWrite("window_passenger_pos", 100).exceptionOrNull()
        assertTrue("got $err", err is VehicleWriteError.NotEquipped)
        coVerify(exactly = 0) { helper.write(any(), any(), any()) }
        coVerify(exactly = 0) { helper.windowMethodWrite(any(), any()) }
    }

    @Test fun `a disabled switch keeps every write on the fid path`() = runTest {
        val helper = helper("write=true", writeRc = 0)
        coEvery { autoservice.getIntRaw(any(), any()) } returns null

        assertTrue(api(helper, methodOn = false).doWrite("window_passenger_pos", 100).isSuccess)
        coVerify(exactly = 0) { helper.windowMethodProbe() }
        coVerify(exactly = 0) { helper.windowMethodWrite(any(), any()) }
        coVerify(exactly = 1) { helper.write(DEV, PASSENGER_POS_FID, 100) }
    }

    @Test fun `a refused method dispatch falls back to the fid write`() = runTest {
        val helper = helper("write=true", writeRc = null)
        coEvery { autoservice.getIntRaw(any(), any()) } returns null

        assertTrue(api(helper, methodOn = true).doWrite("window_rear_right_pos", 100).isSuccess)
        coVerify(exactly = 1) { helper.windowMethodWrite(AREA_RR, STATE_OPEN) }
        coVerify(exactly = 1) { helper.write(DEV, 1276219432, 100) }
    }

    @Test fun `unresolved symbols keep the fid path`() = runTest {
        val helper = helper("write=true", writeRc = 0)
        coEvery { autoservice.getIntRaw(any(), any()) } returns null

        assertTrue(api(helper, methodOn = true, catalog = FidCatalog.EMPTY)
            .doWrite("window_rear_left_pos", 100).isSuccess)
        coVerify(exactly = 0) { helper.windowMethodWrite(any(), any()) }
    }

    /** 550 auto-report: first verdict reports, the 10-minute throttle holds, the window opens again. */
    @Test fun `a dispatched write auto-reports once and respects the throttle`() = runTest {
        val reports = mutableListOf<String>()
        var now = 1_000L
        val ctx = mockk<android.content.Context>(relaxed = true)
        coEvery { autoservice.getIntRaw(any(), any()) } returns null
        val helper = helper("class=BYDAutoBodyworkDevice write=true read=true all=false", writeRc = 0)
        coEvery { helper.windowMethodRead(any()) } returns 2
        val channel = WindowMethodChannel(
            helper, { catalog }, store(WindowChannel.PERCENT, true), ctx,
            reporter = { _, body -> reports += body }, clock = { now },
        )
        val api = VehicleApiImpl(
            autoservice, helper, writeLogDao, seatStore, store(WindowChannel.PERCENT, true),
            rearCatalog = { catalog }, windowMethod = channel,
            carProfile = profile).also { it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }

        api.doWrite("window_passenger_pos", 100)
        assertEquals(1, reports.size)
        val body = reports.single()
        assertTrue(body, body.contains("write pane=passenger target=100 area=$AREA_RF state=$STATE_OPEN rc=0"))
        // 553: every verdict names the encoding family that went out (this fixture: state fallback).
        assertTrue(body, body.contains("family=state"))
        assertTrue(body, body.contains("read pane=passenger area=$AREA_RF getWindowState=2"))

        api.doWrite("window_rear_left_pos", 0) // inside the throttle window
        assertEquals(1, reports.size)
        now += WindowMethodChannel.REPORT_MIN_GAP_MS + 1
        api.doWrite("window_rear_left_pos", 0)
        assertEquals(2, reports.size)
        assertTrue(reports[1], reports[1].contains("write pane=rear_left target=0 area=$AREA_RL state=$STATE_CLOSED rc=0"))
        // 551: the report self-proves with the whole bodywork constant block, not just the used codes.
        assertTrue(reports[1], reports[1].contains("BYDAutoBodyworkDevice.BODYWORK_CMD_DOOR_LEFT_REAR=$AREA_RL"))
        assertTrue(reports[1], reports[1].contains("BYDAutoBodyworkDevice.BODYWORK_STATE_OPEN=$STATE_OPEN"))
    }

    @Test fun `the channel status reports the switch, the probe and the resolved codes`() = runTest {
        val helper = helper("class=BYDAutoBodyworkDevice write=true read=false all=false", writeRc = 0)
        val api = api(helper, methodOn = true)
        api.doWrite("window_passenger_pos", 100)
        // statusLine is reached through the dump; assert on a fresh instance instead (same wiring):
        val channel = WindowMethodChannel(helper, { catalog }, store(WindowChannel.PERCENT, true))
        channel.probe()
        val line = channel.statusLine()
        assertTrue(line, line.contains("write=true"))
        assertTrue(line, line.contains("passenger=$AREA_RF"))
        assertTrue(line, line.contains("rear_right=$AREA_RR"))
        assertTrue(line, line.contains("states=$STATE_OPEN/$STATE_CLOSED"))
        assertEquals(STATE_CLOSED, channel.stateOf(0))
        assertNull(channel.areaOf(WindowPane.DRIVER))
    }

    /** 553: the car's own CMD_WINDOW_* areas beat the door-code fallback. */
    @Test fun `the window command family wins over the door fallback`() = runTest {
        val helper = helper("write=true", writeRc = 0)
        coEvery { autoservice.getIntRaw(any(), any()) } returns null

        assertUnconfirmed(
            api(helper, methodOn = true, catalog = ctrlCatalog).doWrite("window_passenger_pos", 100),
            "window_passenger_pos",
        )
        coVerify(exactly = 1) { helper.windowMethodWrite(WIN_AREA_RF, CTRL_FULL) }
        coVerify(exactly = 0) { helper.windowMethodWrite(AREA_RF, any()) }
    }

    /** 553: the on-car bug — close through STATE_CLOSED=0 is WINDOW_INVALID on the control input,
     *  accepted (rc=0) and dead. With the WINDOW_* family the detent that goes out is CLOSE=2. */
    @Test fun `close sends the control CLOSE detent, never the read-state zero`() = runTest {
        val helper = helper("write=true", writeRc = 0)
        coEvery { autoservice.getIntRaw(any(), any()) } returns null

        assertUnconfirmed(
            api(helper, methodOn = true, catalog = ctrlCatalog).doWrite("window_rear_right_pos", 0),
            "window_rear_right_pos",
        )
        coVerify(exactly = 1) { helper.windowMethodWrite(WIN_AREA_RR, CTRL_CLOSE) }
        coVerify(exactly = 0) { helper.windowMethodWrite(any(), 0) }
    }

    /** 553: the percent target maps onto the 1/2/4/5 detent grid, and the family marker follows
     *  the catalog — ctrl when the WINDOW_* table resolved, state on the fallback. */
    @Test fun `percent targets map onto the WINDOW detent grid`() {
        val helper = helper("write=true", writeRc = 0)
        val ctrl = WindowMethodChannel(helper, { ctrlCatalog }, store(WindowChannel.PERCENT, true))
        assertEquals(CTRL_CLOSE, ctrl.stateOf(0))
        assertEquals(CTRL_BREATH, ctrl.stateOf(20))
        assertEquals(CTRL_HALF, ctrl.stateOf(50))
        assertEquals(CTRL_FULL, ctrl.stateOf(100))
        assertTrue(ctrl.usesControlFamily())
        assertTrue(ctrl.statusLine(), ctrl.statusLine().contains("family=ctrl"))

        val fallback = WindowMethodChannel(helper, { catalog }, store(WindowChannel.PERCENT, true))
        assertFalse(fallback.usesControlFamily())
        assertEquals(STATE_CLOSED, fallback.stateOf(0))
        assertTrue(fallback.statusLine(), fallback.statusLine().contains("family=state"))
    }

    /**
     * 557: the only two signals that can tell "the firmware ignored the detent" from "the car will
     * not let the pane move" are `getWindowOpenPercent` and `getWindowPermitState`. Both are read on
     * a dispatched write and must reach the site without a stick — and the driver-facing failure must
     * carry the numbers too, so a support question about a pane that "didn't move" is answerable
     * from the app's own reply.
     */
    @Test fun `a dispatched write reports the percent read-back and the car's window permit`() = runTest {
        val reports = mutableListOf<String>()
        val ctx = mockk<android.content.Context>(relaxed = true)
        coEvery { autoservice.getIntRaw(any(), any()) } returns null
        val helper = helper(
            "class=BYDAutoBodyworkDevice write=true read=true all=false percent=true permit=true",
            writeRc = 0, percent = 98, permit = 1,
        )
        val channel = WindowMethodChannel(
            helper, { catalog }, store(WindowChannel.PERCENT, true), ctx,
            reporter = { _, body -> reports += body },
        )
        val api = VehicleApiImpl(
            autoservice, helper, writeLogDao, seatStore, store(WindowChannel.PERCENT, true),
            rearCatalog = { catalog }, windowMethod = channel, carProfile = profile,
        ).also { it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }

        val err = api.doWrite("window_passenger_pos", 100).exceptionOrNull() as VehicleWriteError.Unconfirmed
        assertTrue(err.details, err.details.contains("rc=0"))
        assertTrue(err.details, err.details.contains("getWindowOpenPercent=98"))

        val body = reports.single()
        assertTrue(body, body.contains("percent pane=passenger area=$AREA_RF getWindowOpenPercent=98"))
        assertTrue(body, body.contains("permit=1"))
        // A firmware the daemon says has no percent method leaves the read out entirely, never a 0.
        assertTrue(body, body.contains("percent_read=true"))
    }

    /** 560: a block can select plain 0/1 open/closed for the on-car encoding test; half/vent have
     *  no code in that pair, so a mid target degrades to OPEN. */
    @Test fun `a BINARY block sends plain open and closed codes`() = runTest {
        val helper = helper("write=true", writeRc = 0)
        coEvery { autoservice.getIntRaw(any(), any()) } returns null
        val channel = WindowMethodChannel(
            helper, { ctrlCatalog }, store(WindowChannel.PERCENT, true),
            strategy = { WindowStrategy.METHOD_AREA },
            stateEncoding = { WindowStateEncoding.BINARY },
        )
        val api = VehicleApiImpl(
            autoservice, helper, writeLogDao, seatStore, store(WindowChannel.PERCENT, true),
            rearCatalog = { ctrlCatalog }, windowMethod = channel, carProfile = profile,
        ).also { it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined) }

        assertEquals(STATE_OPEN, channel.stateOf(50))
        assertUnconfirmed(api.doWrite("window_passenger_pos", 50), "window_passenger_pos")
        coVerify(exactly = 1) { helper.windowMethodWrite(WIN_AREA_RF, STATE_OPEN) }

        assertEquals(BINARY_CLOSED, channel.stateOf(0))
        assertUnconfirmed(api.doWrite("window_passenger_pos", 0), "window_passenger_pos")
        coVerify(exactly = 1) { helper.windowMethodWrite(WIN_AREA_RF, BINARY_CLOSED) }
        assertFalse(channel.usesControlFamily())
        assertTrue(channel.statusLine(), channel.statusLine().contains("family=binary"))
    }

    /** 557: a daemon too old for the extra methods (or a firmware without them) reports them absent. */
    @Test fun `an old daemon reports no position read instead of a fake one`() = runTest {
        val helper = helper("class=BYDAutoBodyworkDevice write=true read=true all=false", writeRc = 0)
        val channel = WindowMethodChannel(helper, { catalog }, store(WindowChannel.PERCENT, true))
        channel.probe()
        val line = channel.statusLine()
        assertTrue(line, line.contains("percent_read=false"))
        assertTrue(line, line.contains("permit=-"))
    }
}
