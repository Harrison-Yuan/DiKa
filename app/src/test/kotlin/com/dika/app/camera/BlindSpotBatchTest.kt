package com.dika.app.camera

import com.dika.app.car.AppCarProfileSource
import com.dika.app.data.nativestack.FidMap
import com.dika.app.data.nativestack.profileWithConstants
import com.dika.app.data.nativestack.tableOf
import com.dika.app.data.vehicle.BatchReadItem
import com.dika.car.FidAddress
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The fast loop must ask for its telemetry at the addresses the catalog resolved, not at the
 * Leopard 3 constants. Field case (Song DiLink 4.0, dump 2026-09-18): the firmware keeps
 * `Speed.SPEED_AUTO_SPEED` under fid 303038472, the compiled constant answered a sentinel, the
 * snapshot never became valid and the loss watchdog closed the camera on every tick.
 */
class BlindSpotBatchTest {

    /** Speed fid this firmware uses, from the `fid resolve` section of that dump. */
    private val songSpeedFid = 303038472

    private fun installMoved(source: AppCarProfileSource, field: String, fid: Int) {
        source.publishMain(
            tableOf(*FidMap.all.map { entry ->
                entry.field to FidAddress(entry.device, if (entry.field == field) fid else entry.fid)
            }.toTypedArray()),
        )
    }

    @Test fun `the batch follows a catalog-moved speed address`() {
        val source = profileWithConstants()
        installMoved(source, "speed", songSpeedFid)

        val items = blindSpotBatchItems(source.profile.reads, withBsd = false)

        assertEquals(BatchReadItem(BLIND_SPOT_TX_FLOAT, 1013, songSpeedFid), items[1])
    }

    @Test fun `the constants come back once the resolved table is dropped`() {
        val source = profileWithConstants()
        installMoved(source, "speed", songSpeedFid)
        source.resetToConstants()

        val items = blindSpotBatchItems(source.profile.reads, withBsd = false)

        assertEquals(BatchReadItem(BLIND_SPOT_TX_FLOAT, 1013, -1807745016), items[1])
    }

    /** Order is load-bearing: the controller decodes the answer by fixed INDEX_* positions. */
    @Test fun `the core batch is turn signal, speed, gear in that order`() {
        val items = blindSpotBatchItems(profileWithConstants().profile.reads, withBsd = false)

        assertEquals(
            listOf(
                BatchReadItem(BLIND_SPOT_TX_INT, 1004, 950009900),
                BatchReadItem(BLIND_SPOT_TX_FLOAT, 1013, -1807745016),
                BatchReadItem(BLIND_SPOT_TX_INT, 1011, 555745336),
            ),
            items,
        )
    }

    @Test fun `the glow batch appends both BSD fids`() {
        val reads = profileWithConstants().profile.reads
        val items = blindSpotBatchItems(reads, withBsd = true)

        assertEquals(blindSpotBatchItems(reads, withBsd = false), items.take(3))
        assertEquals(
            listOf(
                BatchReadItem(BLIND_SPOT_TX_INT, 1038, 1098907664),
                BatchReadItem(BLIND_SPOT_TX_INT, 1038, 1098907666),
            ),
            items.drop(3),
        )
    }
}
