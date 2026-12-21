package com.dika.app.data.vehicle

import com.dika.app.car.AppCarProfileSource
import com.dika.app.data.autoservice.AutoserviceClient
import com.dika.app.data.local.dao.VehicleWriteLogDao
import com.dika.app.data.local.entity.VehicleWriteLogEntity
import com.dika.app.data.nativestack.FidCatalog
import com.dika.car.BuiltinWrites
import com.dika.car.ProfileBlocks
import com.dika.car.ProfileOverride
import com.dika.car.SeatHeatStrategy
import com.dika.car.WriteTable
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** dispatch() routes the rear seat heat commands (#327) through the gate, the write and the readback. */
class VehicleApiRearSeatHeatTest {
    private val helper: HelperClient = mockk()
    private val writes = BuiltinWrites.loadProduction { "{}" }
    private val profile = AppCarProfileSource().apply { publishWrites(writes) }
    private val seatStore = object : SeatChannelStore {
        override fun winner() = SeatChannel.UNKNOWN
        override fun setWinner(channel: SeatChannel) = Unit
        override fun reprobeExhausted() = false
        override fun claimReprobe() = true
    }
    private val windowStore = object : WindowChannelStore {
        override fun winner() = WindowChannel.UNKNOWN
        override fun setWinner(channel: WindowChannel) = Unit
        override fun ctrlCandidateAtMs() = 0L
        override fun setCtrlCandidateAtMs(ts: Long) = Unit
    }
    private val audit = mutableListOf<VehicleWriteLogEntity>()
    private val dao = mockk<VehicleWriteLogDao> { coEvery { insert(capture(audit)) } returns Unit }

    private fun api(
        catalog: FidCatalog? = RearSeatCatalogs.dl4,
        source: AppCarProfileSource = profile,
    ) = VehicleApiImpl(
        mockk<AutoserviceClient>(relaxed = true), helper,
        dao, seatStore, windowStore, rearCatalog = { catalog },
        carProfile = source)

    private fun trimProfile(strategy: SeatHeatStrategy): AppCarProfileSource {
        val block = ProfileOverride.parse(
            """{ "id": "trim", "match": { "autoTypes": [1] }, "strategies": { "seatHeat": "${strategy.name}" } }""",
        )
        return AppCarProfileSource(WriteTable.EMPTY, ProfileBlocks.Loaded(listOf(block), emptyList())).apply {
            publishAutoType(1)
            publishWrites(writes)
        }
    }

    private fun verdictRow() = audit.single { it.error?.startsWith("verdict=") == true }

    @Test fun `left level 1 writes 2 and succeeds when the state follows`() = runTest {
        coEvery { helper.read(1023, -933232629, any()) } returns 1L
        coEvery { helper.read(1023, 1214251019, any()) } returnsMany listOf(1L, 2L)
        coEvery { helper.writeStatus(1001, 1125122091, 2) } returns 1
        assertTrue(api().dispatch("后左座椅加热1档").isSuccess)
        val row = verdictRow()
        assertEquals("verdict=OK", row.error)
        assertEquals(2, row.readback)
    }

    @Test fun `a state that cannot be read after the write is unconfirmed, not unreachable`() = runTest {
        coEvery { helper.read(1023, -933232629, any()) } returns 1L
        coEvery { helper.read(1023, 1214251019, any()) } returnsMany listOf(1L, null)
        coEvery { helper.writeStatus(1001, 1125122091, 2) } returns 1
        val err = api().dispatch("后左座椅加热1档").exceptionOrNull()
        assertTrue("got $err", err is VehicleWriteError.Unconfirmed)
        coVerify(exactly = 1) { helper.writeStatus(1001, 1125122091, 2) }
    }

    @Test fun `a car without rear heat fails with NotEquipped and writes nothing`() = runTest {
        coEvery { helper.read(1023, -933232629, any()) } returns 0L
        val err = api().dispatch("后左座椅加热1档").exceptionOrNull()
        assertTrue("got $err", err is VehicleWriteError.NotEquipped)
        coVerify(exactly = 0) { helper.writeStatus(any(), any(), any()) }
    }

    @Test fun `without a catalog the command fails and writes nothing`() = runTest {
        val err = api(catalog = null).dispatch("后左座椅加热1档").exceptionOrNull()
        assertTrue("got $err", err != null)
        coVerify(exactly = 0) { helper.writeStatus(any(), any(), any()) }
    }

    @Test fun `the default constructor has no catalog and writes nothing`() = runTest {
        val plain = VehicleApiImpl(
            mockk<AutoserviceClient>(relaxed = true), helper,
            dao, seatStore, windowStore,
            carProfile = profile)
        assertTrue(plain.dispatch("后左座椅加热1档").isFailure)
        coVerify(exactly = 0) { helper.writeStatus(any(), any(), any()) }
    }

    @Test fun `a front seat command never reads the rear fids`() = runTest {
        coEvery { helper.writeStatus(any(), any(), any()) } returns 1
        coEvery { helper.read(any(), any(), any()) } returns 1L
        api().dispatch("主驾座椅加热1档")
        coVerify(exactly = 0) { helper.read(1023, -933232629, any()) }
        coVerify(exactly = 0) { helper.read(1023, 1214251019, any()) }
    }

    @Test fun `a front-only profile reports no rear heat and refuses the write without probing`() = runTest {
        val api = api(source = trimProfile(SeatHeatStrategy.FRONT_ONLY))
        assertEquals(emptySet<RearSeat>(), api.rearSeatHeatSides())
        val err = api.dispatch("后左座椅加热1档").exceptionOrNull()
        assertTrue("got $err", err is VehicleWriteError.NotEquipped)
        coVerify(exactly = 0) { helper.read(1023, -933232629, any()) }
        coVerify(exactly = 0) { helper.writeStatus(any(), any(), any()) }
    }

    @Test fun `an unavailable seat profile refuses front seat commands too`() = runTest {
        val api = api(source = trimProfile(SeatHeatStrategy.UNAVAILABLE))
        val err = api.dispatch("主驾座椅加热1档").exceptionOrNull()
        assertTrue("got $err", err is VehicleWriteError.NotEquipped)
        coVerify(exactly = 0) { helper.writeStatus(any(), any(), any()) }
    }

    @Test fun `only the sides whose has reads 1 are offered`() = runTest {
        coEvery { helper.read(1023, -933232629, any()) } returns 1L
        coEvery { helper.read(1023, -933232621, any()) } returns 0L
        assertEquals(setOf(RearSeat.LEFT), api().rearSeatHeatSides())
    }
}
