package com.dika.app.data.vehicle

import com.dika.app.car.AppCarProfileSource
import com.dika.app.data.autoservice.AutoserviceClient
import com.dika.app.data.local.dao.VehicleWriteLogDao
import com.dika.app.data.nativestack.FidCatalog
import com.dika.car.BuiltinWrites
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The window write must land on the address THIS car's own catalog computes for the symbol.
 *
 * DiLink 3.0 derives the target-position family as small indices (宋PLUS dump: LF/RF/LR/RR =
 * 367/558/371/566) where DiLink 5 derives 12762194xx. The compiled table only ever held the
 * DiLink 5 numbers, so on a DiLink 3.0 unit every side-door percent write was accepted with
 * status=1 and moved nothing — the driver pane looked fine because its short-form ctrl fid is
 * identical on both generations.
 *
 * This is the wire-level half of that bug: it pins the (dev, fid, value) the daemon actually
 * receives, and that BYD's 255 release travels on the SAME substituted fid rather than on the
 * stale one. Reads answer 0 until a target-position write lands and 50 afterwards, which is the
 * movement the pane verification needs to call the command done.
 */
class VehicleApiWindowCatalogFidTest {

    private companion object {
        const val BODYWORK = 1001
        const val PASSENGER_POS_TABLE = 1276219424
        const val PASSENGER_POS_SONG = 558
        const val REAR_LEFT_POS_SONG = 371
        const val DRIVER_POS_SONG = 367
        const val RESET = 255
        const val BEFORE_PCT = 0
        const val AFTER_PCT = 50

        /** Target-position fids of either generation, so the fake can move the pane they address. */
        val TARGET_FIDS = setOf(1276219408, 1276219424, 1276219416, 1276219432, 367, 558, 371, 566)
    }

    private data class W(val dev: Int, val fid: Int, val value: Int)

    private val writeTable = BuiltinWrites.loadProduction { "{}" }
    private val profile = AppCarProfileSource().apply { publishWrites(writeTable) }
    private val writes = mutableListOf<W>()
    private var moved = false

    // The pane verification reads positions through autoservice, not through the helper.
    private val autoservice: AutoserviceClient = mockk(relaxed = true) {
        coEvery { getIntRaw(any(), any()) } coAnswers { if (moved) AFTER_PCT else BEFORE_PCT }
    }

    private val helper: HelperClient = mockk {
        coEvery { write(any(), any(), any()) } coAnswers {
            val fid = secondArg<Int>()
            val value = thirdArg<Int>()
            writes += W(firstArg(), fid, value)
            if (fid in TARGET_FIDS && value in 0..100) moved = true
            true
        }
        coEvery { read(any(), any()) } returns null
        // The 255 release of a percent write goes out as a status-classified write.
        coEvery { writeStatus(any(), any(), any()) } coAnswers {
            writes += W(firstArg(), secondArg(), thirdArg()); 1
        }
    }

    private val seatStore = object : SeatChannelStore {
        override fun winner() = SeatChannel.UNKNOWN
        override fun setWinner(channel: SeatChannel) = Unit
        override fun reprobeExhausted() = false
        override fun claimReprobe() = true
    }

    // PERCENT is already decided, so the channel probe never runs and the write is not re-targeted.
    private val windowStore = object : WindowChannelStore {
        override fun winner() = WindowChannel.PERCENT
        override fun setWinner(channel: WindowChannel) = Unit
        override fun ctrlCandidateAtMs() = 0L
        override fun setCtrlCandidateAtMs(ts: Long) = Unit
    }

    private fun catalog(name: String): FidCatalog {
        val text = checkNotNull(javaClass.classLoader?.getResourceAsStream(name)) { "missing fixture $name" }
            .bufferedReader().readText()
        return FidCatalog.parse(text)
    }

    private fun api(catalog: FidCatalog?): VehicleApiImpl = VehicleApiImpl(
        autoservice,
        helper,
        mockk<VehicleWriteLogDao>(relaxed = true),
        seatStore,
        windowStore,
        rearCatalog = { catalog },
        carProfile = profile,
    ).also {
        it.readbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        moved = false
        writes.clear()
    }

    @Test
    fun `song pro dilink 3 percent write and its 255 release both use the catalog fid`() = runTest {
        val result = api(catalog("fid-catalog-songplus.txt")).doWrite("window_passenger_pos", 50)

        assertTrue(result.exceptionOrNull()?.toString() ?: "success", result.isSuccess)
        assertEquals(listOf(W(BODYWORK, PASSENGER_POS_SONG, 50), W(BODYWORK, PASSENGER_POS_SONG, RESET)), writes)
    }

    @Test
    fun `every door follows its own symbol on the dilink 3 catalog`() = runTest {
        for ((action, fid) in listOf(
            "window_driver_pos" to DRIVER_POS_SONG,
            "window_rear_left_pos" to REAR_LEFT_POS_SONG,
        )) {
            val result = api(catalog("fid-catalog-songplus.txt")).doWrite(action, 100)

            assertTrue(action + ": " + (result.exceptionOrNull() ?: "success"), result.isSuccess)
            assertEquals(action, listOf(W(BODYWORK, fid, 100), W(BODYWORK, fid, RESET)), writes)
        }
    }

    @Test
    fun `a leopard 3 car keeps the live-validated numbers`() = runTest {
        val result = api(catalog("fid-catalog-leopard3.txt")).doWrite("window_passenger_pos", 50)

        assertTrue(result.exceptionOrNull()?.toString() ?: "success", result.isSuccess)
        assertEquals(listOf(W(BODYWORK, PASSENGER_POS_TABLE, 50), W(BODYWORK, PASSENGER_POS_TABLE, RESET)), writes)
    }

    @Test
    fun `no catalog keeps the table address`() = runTest {
        val result = api(null).doWrite("window_passenger_pos", 50)

        assertTrue(result.exceptionOrNull()?.toString() ?: "success", result.isSuccess)
        assertEquals(listOf(W(BODYWORK, PASSENGER_POS_TABLE, 50), W(BODYWORK, PASSENGER_POS_TABLE, RESET)), writes)
    }
}
