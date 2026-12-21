package com.dika.app.data.nativestack

import androidx.test.core.app.ApplicationProvider
import com.dika.app.car.AppCarProfileSource
import com.dika.app.data.autoservice.AutoserviceClient
import com.dika.app.data.push.PushStateTrace
import com.dika.app.data.vehicle.BatchReadItem
import com.dika.app.data.vehicle.DumpFidsResult
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.data.vehicle.RearSeatHeat
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The once-guard means "a catalog was loaded and installed", not "someone called me": a
 * daemon that was unreachable at startup can be respawned by the watchdog mid-session, and
 * that second call must still get the catalog.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class FidCatalogManagerTest {

    /** Answers the dump from a script, and every probe read with a plausible value. */
    private class FakeHelper(
        private val answers: List<DumpFidsResult>,
        private val probeAnswers: Boolean = true,
        private val probeValue: Int = 50,
    ) : HelperClient by mockk(relaxed = true) {
        var dumps = 0
        var batches = 0
        override suspend fun dumpFids(): DumpFidsResult {
            val answer = answers[minOf(dumps, answers.size - 1)]
            dumps++
            return answer
        }
        override suspend fun readBatch(items: List<BatchReadItem>): List<Pair<Int, Int>>? {
            batches++
            return if (probeAnswers) items.map { 0 to probeValue } else null
        }
    }

    private val dump = javaClass.classLoader!!.getResource("fid-catalog-songplus.txt")!!.readText()

    /** Single reads are the probe's fallback; a silent car answers null to every one. */
    private fun silentAutoservice() = mockk<AutoserviceClient>(relaxed = true).also {
        coEvery { it.getIntRaw(any(), any()) } returns null
        coEvery { it.getFloat(any(), any()) } returns null
    }

    private fun manager(helper: HelperClient, source: AppCarProfileSource) = FidCatalogManager(
        ApplicationProvider.getApplicationContext(),
        helper,
        silentAutoservice(),
        source,
    )

    @After fun clearCache() {
        java.io.File(
            ApplicationProvider.getApplicationContext<android.content.Context>().filesDir,
            "fid-catalog.txt",
        ).delete()
    }

    @Test fun `an unreachable daemon leaves the constants and allows a later retry`() = runTest {
        val source = profileWithConstants()
        val helper = FakeHelper(listOf(DumpFidsResult.BinderAbsent, DumpFidsResult.Success(dump)))
        val subject = manager(helper, source)

        subject.ensureResolved()
        assertEquals("constants", source.mainTable.origin)
        assertFalse(source.resolved)
        assertEquals(null, subject.catalog)

        // The watchdog respawned the daemon: the second call must do the work.
        subject.ensureResolved()
        assertTrue(source.mainTable.origin.startsWith("daemon"))
        assertTrue(source.mainTable.catalogCount > 0)
        assertTrue(source.resolved)

        // A third call is a no-op: the catalog is in force.
        subject.ensureResolved()
        assertEquals(2, helper.dumps)
    }

    @Test fun `a profile block matched after resolution reapplies the tpms source strategy`() = runTest {
        val block = com.dika.car.ProfileOverride.parse(
            """{ "id": "inst", "match": { "autoTypes": [1] }, "strategies": { "tpms": "INSTRUMENT_PREFERRED" } }""",
        )
        val source = AppCarProfileSource(
            com.dika.car.WriteTable.EMPTY,
            com.dika.car.ProfileBlocks.Loaded(listOf(block), emptyList()),
        )
        val tyreDump = listOf(
            "BYDAutoConstants.BYDAUTO_DEVICE_TYRE=1016",
            "BYDAutoConstants.BYDAUTO_DEVICE_INSTRUMENT=1007",
            "Tyre.TYRE_PRESSURE_VALUE_LEFT_FRONT=-1728052956",
            "Tyre.TYRE_PRESSURE_VALUE_RIGHT_FRONT=-1728052952",
            "Tyre.TYRE_PRESSURE_VALUE_LEFT_REAR=-1728052948",
            "Tyre.TYRE_PRESSURE_VALUE_RIGHT_REAR=-1728052944",
            "Instrument.INSTRUMENT_2IN1_LF_TYRE_PRESSURE=1246781456",
            "Instrument.INSTRUMENT_2IN1_RF_TYRE_PRESSURE=1246781468",
            "Instrument.INSTRUMENT_2IN1_LB_TYRE_PRESSURE=1246781480",
            "Instrument.INSTRUMENT_2IN1_RB_TYRE_PRESSURE=1246781492",
        ).joinToString("\n")
        val subject = manager(FakeHelper(listOf(DumpFidsResult.Success(tyreDump)), probeValue = 250), source)

        subject.ensureResolved()
        assertEquals(1016, source.mainTable.device("tirePressFL"))

        source.publishAutoType(1)
        subject.reapplyTpmsStrategyIfNeeded()

        assertEquals(1007, source.mainTable.device("tirePressFL"))
        assertEquals(1246781456, source.mainTable.fid("tirePressFL"))
    }

    @Test fun `a failing dump also allows a later retry`() = runTest {
        val source = profileWithConstants()
        val helper = FakeHelper(listOf(DumpFidsResult.ReadError("status=2"), DumpFidsResult.Success(dump)))
        val subject = manager(helper, source)

        subject.ensureResolved()
        assertEquals("constants", source.mainTable.origin)
        assertFalse(source.resolved)

        subject.ensureResolved()
        assertTrue(source.mainTable.origin.startsWith("daemon"))
        assertTrue(source.resolved)
    }

    /** The push channel confirms the ADAS states by symbol, so a catalog read back from the cache must still carry them. */
    @Test fun `the cached catalog keeps the ADAS symbols the push channel confirms`() = runTest {
        val adas = PushStateTrace.ADAS_STATES.joinToString("\n") { "${it.symbol}=${it.fid}" }
        val source = profileWithConstants()
        manager(FakeHelper(listOf(DumpFidsResult.Success("$dump\n$adas"))), source).ensureResolved()

        val fromFile = manager(FakeHelper(listOf(DumpFidsResult.BinderAbsent)), source)
        fromFile.ensureResolved()

        val catalog = fromFile.catalog!!
        PushStateTrace.ADAS_STATES.forEach { assertEquals(it.symbol, it.fid, catalog.fidOf(it.symbol)) }
    }

    /** The rear seat heat gate (#327) reads its six symbols by name, so a catalog read back from the cache must still carry them. */
    @Test fun `the cached catalog keeps the rear seat heat symbols`() = runTest {
        val rear = """
            Setting.SET_HAS_REAR_LEFT_SEAT_HEATING=-933232629
            Setting.SET_HAS_REAR_RIGHT_SEAT_HEATING=-933232621
            Setting.SET_REAR_LEFT_SEAT_HEATING_STATE=1214251019
            Setting.SET_REAR_RIGHT_SEAT_HEATING_STATE=1214251027
            Setting.SET_REAR_LEFT_SEAT_HEATING_STATE_SET=1125122091
            Setting.SET_REAR_RIGHT_SEAT_HEATING_STATE_SET=1125122099
        """.trimIndent()
        val source = profileWithConstants()
        manager(FakeHelper(listOf(DumpFidsResult.Success("$dump\n$rear"))), source).ensureResolved()

        val fromFile = manager(FakeHelper(listOf(DumpFidsResult.BinderAbsent)), source)
        fromFile.ensureResolved()

        val catalog = fromFile.catalog!!
        assertEquals(6, RearSeatHeat.SYMBOLS.size)
        RearSeatHeat.SYMBOLS.forEach { assertTrue(it, catalog.fidOf(it) != null) }
        assertEquals(1125122091, catalog.fidOf("Setting.SET_REAR_LEFT_SEAT_HEATING_STATE_SET"))
    }

    /** #443: a firmware that dumps only the flat namespace is installed and cached with nested keys. */
    @Test fun `a flat-only dump is installed and cached with nested keys`() = runTest {
        val flat = javaClass.classLoader!!.getResource("fid-catalog-yuanpro-flat.txt")!!.readText()
        val subject = manager(FakeHelper(listOf(DumpFidsResult.Success(flat))), profileWithConstants())
        subject.ensureResolved()

        assertTrue(subject.resolveStatus, subject.resolveStatus.contains("installed"))
        assertEquals(1033543720, subject.catalog!!.fidOf("Statistic.STATISTIC_ELEC_PERCENTAGE"))

        val cache = java.io.File(
            ApplicationProvider.getApplicationContext<android.content.Context>().filesDir,
            "fid-catalog.txt",
        ).readText()
        assertTrue(cache.contains("Statistic.STATISTIC_ELEC_PERCENTAGE=1033543720"))
        assertFalse(cache.contains("BYDAutoFeatureIds."))

        val fromFile = manager(FakeHelper(listOf(DumpFidsResult.BinderAbsent)), profileWithConstants())
        fromFile.ensureResolved()
        assertEquals(1033543720, fromFile.catalog!!.fidOf("Statistic.STATISTIC_ELEC_PERCENTAGE"))
    }

    /** #429: the battery current probe reads these three by name, so a cached catalog must keep them. */
    @Test fun `the cached catalog keeps the battery current candidates`() = runTest {
        val candidates = """
            Charging.CHARGING_CHARGE_CURRENT_NOT_CONVERT=-1002438632
            Gb.GB_BATTERY_CCURRENT=677380120
            Instrument.INSTRUMENT_PSPK_BATTERY_CURRENT=1298153504
        """.trimIndent()
        manager(FakeHelper(listOf(DumpFidsResult.Success("$dump\n$candidates"))), profileWithConstants())
            .ensureResolved()

        val cache = java.io.File(
            ApplicationProvider.getApplicationContext<android.content.Context>().filesDir,
            "fid-catalog.txt",
        ).readText()
        assertTrue(cache.contains("Charging.CHARGING_CHARGE_CURRENT_NOT_CONVERT=-1002438632"))
        assertTrue(cache.contains("Gb.GB_BATTERY_CCURRENT=677380120"))
        assertTrue(cache.contains("Instrument.INSTRUMENT_PSPK_BATTERY_CURRENT=1298153504"))
    }

    /**
     * A silent autoservice under a healthy daemon leaves the resolution PENDING, which is the
     * signal the service's poll tick retries on — the watchdog respawn would never fire here.
     * The retry that finally gets an answer installs the table and closes the pending state.
     */
    @Test fun `a pending resolution is retried until it installs the table`() = runTest {
        var probeSilent = true
        val helper = object : HelperClient by mockk(relaxed = true) {
            var batches = 0
            override suspend fun dumpFids(): DumpFidsResult = DumpFidsResult.Success(dump)
            override suspend fun readBatch(items: List<BatchReadItem>): List<Pair<Int, Int>>? {
                batches++
                return if (probeSilent) null else items.map { 0 to 50 }
            }
        }
        val source = profileWithConstants()
        val subject = manager(helper, source)

        subject.ensureResolved()
        assertEquals("constants", source.mainTable.origin)
        assertFalse(source.resolved)
        assertTrue("a silent car must leave the resolution pending", subject.resolvePending)
        assertTrue(subject.resolveStatus.contains("pending"))

        probeSilent = false
        subject.ensureResolved()
        // Source is "file" here, not "daemon": the first attempt already cached the catalog.
        assertTrue(source.mainTable.origin != "constants")
        assertTrue(source.mainTable.origin.startsWith("file"))
        assertTrue(source.mainTable.catalogCount > 0)
        assertTrue(source.resolved)
        assertFalse("an installed table ends the pending state", subject.resolvePending)
        assertTrue(subject.resolveStatus.contains("installed"))
    }

    /**
     * The retry budget is bounded: a car that never answers must not have its poll tick probing
     * for the rest of the session. Once the budget is spent the pending flag drops and the dump
     * says so; only a daemon respawn asks again.
     */
    @Test fun `the pending retries stop once the budget is spent`() = runTest {
        val helper = FakeHelper(listOf(DumpFidsResult.Success(dump)), probeAnswers = false)
        val source = profileWithConstants()
        val subject = manager(helper, source)

        var rounds = 0
        do {
            subject.ensureResolved()
            rounds++
        } while (subject.resolvePending && rounds < 20)

        assertFalse("the budget must stop the retries", subject.resolvePending)
        assertFalse("a spent budget closes the retry timer too", subject.resolveOpen)
        assertTrue("the budget must be a small number of attempts, was $rounds", rounds <= 10)
        assertTrue(subject.resolveStatus, subject.resolveStatus.contains("gave up"))
        assertEquals("constants", source.mainTable.origin)
        assertFalse(source.resolved)
    }

    /**
     * The retry timer runs off [FidCatalogManager.resolveOpen], which — unlike `resolvePending` —
     * is already true before the startup attempt, so the timer can start with the service and
     * simply wait. It closes only when a table is installed or the budget is spent.
     */
    @Test fun `resolveOpen is true before the first attempt, while pending, and false once installed`() = runTest {
        var probeSilent = true
        val helper = object : HelperClient by mockk(relaxed = true) {
            override suspend fun dumpFids(): DumpFidsResult = DumpFidsResult.Success(dump)
            override suspend fun readBatch(items: List<BatchReadItem>): List<Pair<Int, Int>>? =
                if (probeSilent) null else items.map { 0 to 50 }
        }
        val subject = manager(helper, profileWithConstants())

        assertTrue("open before any attempt ran", subject.resolveOpen)
        assertFalse("nothing is pending before the first attempt", subject.resolvePending)

        subject.ensureResolved()
        assertTrue("still open while the resolution is pending", subject.resolveOpen)
        assertTrue(subject.resolvePending)

        probeSilent = false
        subject.ensureResolved()
        assertFalse("an installed table closes the retry timer", subject.resolveOpen)
    }

    /** A silent probe says nothing about the candidates, so nothing is installed and the
     *  next call probes again instead of freezing this car on constants for the session. */
    @Test fun `a silent probe leaves the constants and is retried`() = runTest {
        val helper = FakeHelper(listOf(DumpFidsResult.Success(dump)), probeAnswers = false)
        val source = profileWithConstants()
        val subject = manager(helper, source)

        subject.ensureResolved()
        assertEquals("constants", source.mainTable.origin)
        assertFalse(source.resolved)
        // The catalog itself was read, so the diagnostic dump can still show it.
        assertTrue(subject.catalog!!.symbols.isNotEmpty())
        val firstRound = helper.batches
        assertTrue(firstRound > 0)

        subject.ensureResolved()
        assertTrue(helper.batches > firstRound)
        assertEquals("constants", source.mainTable.origin)
        assertFalse(source.resolved)
    }
}
