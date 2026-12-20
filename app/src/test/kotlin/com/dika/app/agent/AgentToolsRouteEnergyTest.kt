package com.dika.app.agent

import android.content.Context
import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.data.automation.DispatchResult
import com.dika.app.data.charging.ChargeConnector
import com.dika.app.data.local.dao.ChargeDao
import com.dika.app.data.local.dao.RuleDao
import com.dika.app.data.local.dao.TripDao
import com.dika.app.data.local.entity.PlaceEntity
import com.dika.app.data.remote.OpenRouterClient
import com.dika.app.data.repository.PlaceRepository
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.domain.battery.BatteryState
import com.dika.app.domain.battery.BatteryStateRepository
import com.dika.app.domain.calculator.RangeCalculator
import com.dika.app.domain.calculator.RangeEstimate
import com.dika.app.navdata.NavGuidance
import com.dika.app.navdata.NavGuidanceHub
import com.dika.app.voice.VoiceGate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import com.dika.voice.agent.AgentToolCall

class AgentToolsRouteEnergyTest {

    private val gate = mockk<VoiceGate>(relaxed = true)
    private val battery = mockk<BatteryStateRepository>(relaxed = true)
    private val range = mockk<RangeCalculator>(relaxed = true)
    private val tripDao = mockk<TripDao>(relaxed = true)
    private val chargeDao = mockk<ChargeDao>(relaxed = true)
    private val dispatcher = mockk<ActionDispatcher>(relaxed = true)
        // The route goes to BYD's Automap; that package coming to the front is the proof the tool waits for.
        .also { every { it.willOpenPinned(any()) } returns "com.byd.automap" }
    private val ruleDao = mockk<RuleDao>(relaxed = true)
    private val engine = mockk<AutomationEngine>(relaxed = true)
    private val places = mockk<PlaceRepository>(relaxed = true)
    private val weather = mockk<WeatherClient>(relaxed = true)
    private val openRouterClient = mockk<OpenRouterClient>(relaxed = true)
    private val settingsRepository = mockk<SettingsRepository>(relaxed = true)
    private val chargerSearchClient = mockk<ChargerSearchClient>(relaxed = true)
    private val context = mockk<Context>(relaxed = true)

    private fun tools() = agentTools(
        gate = gate,
        batteryStateRepository = battery,
        rangeCalculator = range,
        tripDao = tripDao,
        chargeDao = chargeDao,
        actionDispatcher = dispatcher,
        ruleDao = ruleDao,
        automationEngine = engine,
        placeRepository = places,
        weatherClient = weather,
        openRouterClient = openRouterClient,
        settingsRepository = settingsRepository,
        context = context,
        chargerSearchClient = chargerSearchClient,
    ).also { it.nowMs = { 1_000_000_000_000L } }

    @Before
    @After
    fun resetState() {
        NavGuidanceHub.reset()
    }

    // --- routeInfo energy_estimate tests ---

    @Test fun `energy_estimate present when hub active with soc=50`() = runTest {
        NavGuidanceHub.update(
            NavGuidance(
                maneuverGaode = 2, distanceMeters = 300, road = "тест",
                etaSeconds = 1800, totalDistMeters = 50_000,
            ),
            NavGuidanceHub.Source.A11Y,
            nowMs = 1_000_000_000_000L,
        )
        val t = tools()
        every { gate.vehicleSnapshot() } returns AgentToolsReadTest.snapshot(soc = 50, totalElec = 1234.5)
        coEvery { range.estimateDetailed(50, 1234.5) } returns RangeEstimate(
            rangeKm = 202.5, avgKwhPer100 = 18.0, capacityKwh = 72.9, remainingKwh = 36.45,
        )
        val out = JSONObject(t.execute(AgentToolCall("1", "get_route_info", "{}")))
        assertTrue(out.has("energy_estimate"))
        val ee = out.getJSONObject("energy_estimate")
        // remaining_km = hub.totalDistMeters / 1000.0 = 50000 / 1000 = 50.0
        assertEquals(50.0, ee.getDouble("remaining_km"), 0.01)
        // avg from estimateDetailed
        assertEquals(18.0, ee.getDouble("avg_consumption_kwh_100km"), 0.01)
        // needed = 50.0 * 18.0 / 100.0 = 9.0
        assertEquals(9.0, ee.getDouble("energy_needed_kwh"), 0.01)
        // battery_now_kwh = (36.45 * 10).roundToInt() / 10.0 = 36.5
        assertEquals(36.5, ee.getDouble("battery_now_kwh"), 0.01)
        // soc_at_arrival = (36.45 - 9.0) / 72.9 * 100 = 37.65 -> 38
        assertEquals(38, ee.getInt("soc_at_arrival_percent"))
        assertTrue(ee.getBoolean("enough"))
        assertFalse(ee.has("warning"))
    }

    @Test fun `energy_estimate warning when soc=14 arrival below 10pct`() = runTest {
        NavGuidanceHub.update(
            NavGuidance(
                maneuverGaode = 2, distanceMeters = 300, road = "тест",
                etaSeconds = 600, totalDistMeters = 50_000,
            ),
            NavGuidanceHub.Source.A11Y,
            nowMs = 1_000_000_000_000L,
        )
        val t = tools()
        every { gate.vehicleSnapshot() } returns AgentToolsReadTest.snapshot(soc = 14, totalElec = 1234.5)
        // remainingKwh = 14/100 * 72.9 = 10.206; needed = 9.0; soc_at_arrival = 1.655 -> 2
        coEvery { range.estimateDetailed(14, 1234.5) } returns RangeEstimate(
            rangeKm = 56.7, avgKwhPer100 = 18.0, capacityKwh = 72.9, remainingKwh = 10.206,
        )
        val out = JSONObject(t.execute(AgentToolCall("1", "get_route_info", "{}")))
        val ee = out.getJSONObject("energy_estimate")
        assertEquals(2, ee.getInt("soc_at_arrival_percent"))
        // 10.206 >= 9.0 -> still enough, but warn about low arrival
        assertTrue(ee.getBoolean("enough"))
        assertTrue(ee.has("warning"))
    }

    /** The hub is the only remaining source, so an inactive one answers with the error and never an
     *  invented energy estimate. */
    @Test fun `no energy_estimate when the hub is inactive`() = runTest {
        val t = tools()
        every { gate.vehicleSnapshot() } returns AgentToolsReadTest.snapshot(soc = 60, totalElec = 1234.5)
        coEvery { range.estimateDetailed(any(), any()) } returns RangeEstimate(
            rangeKm = 200.0, avgKwhPer100 = 18.0, capacityKwh = 72.9, remainingKwh = 36.0,
        )
        val out = JSONObject(t.execute(AgentToolCall("1", "get_route_info", "{}")))
        assertTrue(out.has("error"))
        assertFalse(out.has("energy_estimate"))
    }

    // --- vehicleState battery capacity / effective capacity tests ---

    @Test fun `vehicle_state includes battery capacity and avg consumption fields`() = runTest {
        every { gate.vehicleSnapshot() } returns AgentToolsReadTest.snapshot(soc = 50, totalElec = 1234.5)
        coEvery { battery.refresh() } throws RuntimeException("n/a")
        coEvery { range.estimateDetailed(50, 1234.5) } returns RangeEstimate(
            rangeKm = 202.5, avgKwhPer100 = 18.0, capacityKwh = 72.9, remainingKwh = 36.45,
        )
        val out = JSONObject(tools().execute(AgentToolCall("1", "get_vehicle_state", "{}")))
        assertEquals(72.9, out.getDouble("battery_capacity_kwh"), 0.001)
        assertEquals(18.0, out.getDouble("avg_consumption_kwh_100km"), 0.01)
        // (36.45 * 10).roundToInt() / 10.0 = 36.5
        assertEquals(36.5, out.getDouble("battery_remaining_kwh"), 0.01)
        // soh absent (refresh threw) -> no effective capacity
        assertFalse(out.has("battery_effective_capacity_kwh"))
    }

    @Test fun `vehicle_state includes battery_effective_capacity when soh in sanity range`() = runTest {
        coEvery { settingsRepository.getBatteryCapacity() } returns 80.0
        every { gate.vehicleSnapshot() } returns
            AgentToolsReadTest.snapshot(soc = 50, totalElec = 1234.5).copy(exteriorTemp = -5)
        coEvery { battery.refresh() } returns BatteryState(
            socNow = 50f, sohPercent = 90f,
            lifetimeKm = null, lifetimeKwh = null, autoserviceAvailable = true,
        )
        coEvery { range.estimateDetailed(50, 1234.5, null, -5) } returns RangeEstimate(
            rangeKm = 180.0, avgKwhPer100 = 20.0, capacityKwh = 72.0, remainingKwh = 36.0,
        )
        val out = JSONObject(tools().execute(AgentToolCall("1", "get_vehicle_state", "{}")))
        assertEquals(80.0, out.getDouble("battery_capacity_kwh"), 0.001)
        assertEquals(72.0, out.getDouble("battery_effective_capacity_kwh"), 0.01)
        coVerify { range.estimateDetailed(50, 1234.5, null, -5) }
    }

    @Test fun `route destination and charger tools forward exteriorTemp to rangeCalculator`() = runTest {
        NavGuidanceHub.update(
            NavGuidance(
                maneuverGaode = 2, distanceMeters = 300, road = "тест",
                etaSeconds = 1800, totalDistMeters = 50_000,
            ),
            NavGuidanceHub.Source.A11Y,
            nowMs = 1_000_000_000_000L,
        )
        val t = tools().apply {
            locationProvider = { 53.9 to 27.56 }
            pinnedForegroundCheck = { _, _ -> true }
            naviVerifyAttempts = 1
            naviVerifyIntervalMs = 1L
        }
        every { gate.vehicleSnapshot() } returns
            AgentToolsReadTest.snapshot(soc = 50, totalElec = 1234.5).copy(exteriorTemp = -10)
        coEvery { range.estimateDetailed(50, 1234.5, null, -10) } returns RangeEstimate(
            rangeKm = 180.0, avgKwhPer100 = 20.0, capacityKwh = 72.0, remainingKwh = 36.0,
        )
        coEvery { range.estimate(50, 1234.5, null, -10) } returns 180.0
        coEvery { places.getAllSnapshot() } returns listOf(
            PlaceEntity(name = "Дача", lat = 54.2, lon = 28.3, radiusM = 100),
        )
        every { dispatcher.willOpenPinned(any()) } returns "com.byd.automap"
        coEvery { dispatcher.dispatch(any(), any()) } returns DispatchResult(true)
        coEvery { settingsRepository.getChargeConnector() } returns ChargeConnector.GBT
        coEvery { chargerSearchClient.find(any(), any(), any(), any()) } returns
            Result.success(ChargerSearchClient.Found(ChargerSource.OSM, emptyList()))

        t.execute(AgentToolCall("1", "get_route_info", "{}"))
        coVerify(exactly = 1) { range.estimateDetailed(50, 1234.5, null, -10) }

        t.execute(AgentToolCall("2", "range_to_destination", """{"destination":"дача"}"""))
        t.execute(AgentToolCall("3", "navigate_to", """{"destination":"точка","lat":57.0,"lon":36.0}"""))
        t.execute(AgentToolCall("4", "find_chargers", "{}"))
        coVerify(exactly = 3) { range.estimate(50, 1234.5, null, -10) }
    }
}
