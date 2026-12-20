package com.dika.app.agent

import android.content.Context
import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.data.local.dao.ChargeDao
import com.dika.app.data.local.dao.RuleDao
import com.dika.app.data.local.dao.TripDao
import com.dika.app.data.remote.OpenRouterClient
import com.dika.app.data.repository.PlaceRepository
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.domain.battery.BatteryStateRepository
import com.dika.app.domain.calculator.RangeCalculator
import com.dika.app.domain.calculator.RangeEstimate
import com.dika.app.navdata.NavGuidance
import com.dika.app.navdata.NavGuidanceHub
import com.dika.app.voice.VoiceGate
import io.mockk.coEvery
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

/**
 * «导航还有多久» reads [NavGuidanceHub] and nothing else: the notification and window parses this
 * tool used to merge belonged to the foreign guidance source that is gone. With no writer the hub
 * always reads inactive, so the honest answer is the error — and these tests pin both halves of
 * that contract, the fields a live hub produces and the refusal when there is none.
 */
class AgentToolsRouteInfoTest {

    private val gate = mockk<VoiceGate>(relaxed = true)
    private val battery = mockk<BatteryStateRepository>(relaxed = true)
    private val range = mockk<RangeCalculator>(relaxed = true)
    private val tripDao = mockk<TripDao>(relaxed = true)
    private val chargeDao = mockk<ChargeDao>(relaxed = true)
    private val dispatcher = mockk<ActionDispatcher>(relaxed = true)
    private val ruleDao = mockk<RuleDao>(relaxed = true)
    private val engine = mockk<AutomationEngine>(relaxed = true)
    private val places = mockk<PlaceRepository>(relaxed = true)
    private val weather = mockk<WeatherClient>(relaxed = true)
    private val openRouterClient = mockk<OpenRouterClient>(relaxed = true)
    private val settingsRepository = mockk<SettingsRepository>(relaxed = true)

    private val context = russianVoiceContext()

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
    ).also { it.nowMs = { T0 } }

    @Before
    @After
    fun resetHub() {
        NavGuidanceHub.reset()
    }

    @Test fun get_route_info_errors_when_the_hub_is_empty() = runTest {
        val out = JSONObject(tools().execute(AgentToolCall("1", "get_route_info", "{}")))
        assertTrue(out.has("error"))
    }

    /** A hub older than the route timeout is not a route: the tool must say so rather than read out
     *  the last maneuver it happened to hold. */
    @Test fun `stale hub is not reported as guidance`() = runTest {
        NavGuidanceHub.update(
            NavGuidance(maneuverGaode = 2, distanceMeters = 300),
            NavGuidanceHub.Source.A11Y,
            nowMs = T0 - NavGuidanceHub.ACTIVE_TIMEOUT_MS - 1,
        )
        val out = JSONObject(tools().execute(AgentToolCall("1", "get_route_info", "{}")))
        assertTrue(out.has("error"))
    }

    @Test fun `a live hub gives the maneuver, street and limit with its age`() = runTest {
        NavGuidanceHub.update(
            NavGuidance(maneuverGaode = 2, distanceMeters = 300, road = "пр. Мира", speedLimit = 60),
            NavGuidanceHub.Source.A11Y,
            nowMs = T0 - 30_000L,
        )
        val out = JSONObject(tools().execute(AgentToolCall("1", "get_route_info", "{}")))
        assertFalse(out.has("error"))
        assertEquals("направо", out.getString("maneuver"))
        assertEquals("300 м", out.getString("maneuver_distance"))
        assertEquals("пр. Мира", out.getString("street"))
        assertEquals("60", out.getString("speed_limit"))
        assertEquals(30L, out.getLong("hub_age_sec"))
        assertTrue(out.has("note"))
    }

    @Test fun `the hub gives the remaining distance and time`() = runTest {
        NavGuidanceHub.update(
            NavGuidance(maneuverGaode = 2, distanceMeters = 300, road = "пр. Мира",
                etaSeconds = 3900, totalDistMeters = 12_000),
            NavGuidanceHub.Source.A11Y,
            nowMs = T0 - 30_000L,
        )
        val out = JSONObject(tools().execute(AgentToolCall("1", "get_route_info", "{}")))
        assertEquals("12.0 км", out.getString("remaining_distance"))
        assertEquals("1 ч 05 мин", out.getString("remaining_time"))
    }

    @Test fun `short remaining time is formatted in minutes`() = runTest {
        NavGuidanceHub.update(
            NavGuidance(maneuverGaode = 2, distanceMeters = 300, etaSeconds = 600, totalDistMeters = 500),
            NavGuidanceHub.Source.A11Y,
            nowMs = T0,
        )
        val out = JSONObject(tools().execute(AgentToolCall("1", "get_route_info", "{}")))
        assertEquals("10 мин", out.getString("remaining_time"))
        assertEquals("500 м", out.getString("remaining_distance"))
    }

    /** An unrecognised maneuver code simply leaves the field out; nothing is invented for it. */
    @Test fun `a maneuver the tables do not name leaves the field out`() = runTest {
        NavGuidanceHub.update(
            NavGuidance(maneuverGaode = 999, distanceMeters = 300),
            NavGuidanceHub.Source.A11Y,
            nowMs = T0,
        )
        val out = JSONObject(tools().execute(AgentToolCall("1", "get_route_info", "{}")))
        assertFalse(out.has("error"))
        assertFalse(out.has("maneuver"))
        assertEquals("300 м", out.getString("maneuver_distance"))
    }

    @Test fun get_route_info_appends_soc_and_range() = runTest {
        NavGuidanceHub.update(
            NavGuidance(maneuverGaode = 2, distanceMeters = 300, etaSeconds = 600, totalDistMeters = 5_000),
            NavGuidanceHub.Source.A11Y,
            nowMs = T0,
        )
        val t = tools()
        every { gate.vehicleSnapshot() } returns AgentToolsReadTest.snapshot(soc = 80, totalElec = 1234.5)
        coEvery { range.estimateDetailed(80, 1234.5) } returns
            RangeEstimate(rangeKm = 320.0, avgKwhPer100 = 18.0, capacityKwh = 72.9, remainingKwh = 200.0)
        val out = JSONObject(t.execute(AgentToolCall("1", "get_route_info", "{}")))
        assertEquals(80, out.getInt("soc"))
        assertEquals(320, out.getInt("range_km"))
    }

    private companion object {
        const val T0 = 1_000_000_000_000L
    }
}
