package com.dika.app.agent

import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.DispatchResult
import com.dika.app.data.repository.PlaceRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import com.dika.voice.agent.AgentToolCall

/**
 * startActivity "success" only means "no exception was thrown", so the navigate tools wait for the
 * map to actually come to the front. The package they wait for is the one the intent was pinned to
 * ([ActionDispatcher.willOpenPinned]); an UNPINNED intent — the `geo:` handoff to a map this build
 * has never seen — has nothing to prove, and must be reported as unverified rather than guessed ok.
 */
class AgentToolsNavigateVerifyTest {

    private val dispatcher = mockk<ActionDispatcher>(relaxed = true)
    private val places = mockk<PlaceRepository>(relaxed = true)
    private val weather = mockk<WeatherClient>(relaxed = true)

    init {
        // The route lands on BYD's own map unless a test says otherwise.
        every { dispatcher.willOpenPinned(any()) } returns BYD_MAP
    }

    private fun tools() = agentTools(
        actionDispatcher = dispatcher,
        placeRepository = places,
        weatherClient = weather,
    )

    private fun call(name: String, args: String) = AgentToolCall("1", name, args)

    /** Dispatcher succeeds but the pinned map never surfaces: error must name it and explain. */
    @Test fun `navigate error when the pinned map never surfaces`() = runTest {
        coEvery { dispatcher.dispatch(any(), any()) } returns DispatchResult(true)
        val t = tools().also {
            it.pinnedForegroundCheck = { _, _ -> false }
            it.naviVerifyAttempts = 2
            it.naviVerifyIntervalMs = 1L
        }
        val out = JSONObject(t.execute(call("navigate_to", """{"lat":55.0,"lon":37.0}""")))
        assertTrue(out.has("error"))
        assertTrue(out.getString("error").contains("не вышел на передний план"))
        assertTrue(out.getString("error"), out.getString("error").contains(BYD_MAP))
    }

    /** The check answers false on the first poll, true on the second: dispatch must be reported ok. */
    @Test fun `navigate ok when the map surfaces on the second attempt`() = runTest {
        coEvery { dispatcher.dispatch(any(), any()) } returns DispatchResult(true)
        val callCount = AtomicInteger(0)
        val t = tools().also {
            it.pinnedForegroundCheck = { _, _ -> callCount.incrementAndGet() >= 2 }
            it.naviVerifyAttempts = 3
            it.naviVerifyIntervalMs = 1L
        }
        val out = JSONObject(t.execute(call("navigate_to", """{"lat":55.0,"lon":37.0}""")))
        assertTrue(out.getBoolean("ok"))
    }

    /** When dispatch itself fails the foreground seam must never be invoked. */
    @Test fun `verification skipped when dispatch fails`() = runTest {
        coEvery { dispatcher.dispatch(any(), any()) } returns
            DispatchResult(false, "Нет приложения для обработки: x")
        val t = tools().also {
            it.pinnedForegroundCheck = { _, _ -> throw AssertionError("must not be called") }
            it.naviVerifyAttempts = 1
            it.naviVerifyIntervalMs = 1L
        }
        val out = JSONObject(t.execute(call("navigate_to", """{"lat":55.0,"lon":37.0}""")))
        assertTrue(out.has("error"))
        assertFalse(out.has("ok"))
    }

    /** When the home shortcut dispatches but the map never surfaces, the error must say
     *  "не вышел на передний план" rather than the generic "адрес не найден" fallback. */
    @Test fun `home shortcut failure reports the foreground reason`() = runTest {
        coEvery { places.getAllSnapshot() } returns emptyList()
        coEvery { dispatcher.dispatch(any(), any()) } returns DispatchResult(true)
        val t = tools().also {
            it.pinnedForegroundCheck = { _, _ -> false }
            it.naviVerifyAttempts = 1
            it.naviVerifyIntervalMs = 1L
        }
        val out = JSONObject(t.execute(call("navigate_to", """{"destination":"домой"}""")))
        assertTrue(out.has("error"))
        assertTrue(out.getString("error").contains("не вышел на передний план"))
        assertFalse(out.getString("error").contains("адрес не найден"))
    }

    /** The wait is for the package that was pinned, not for any map: a check that answers only for
     *  another build must fail. */
    @Test fun `the check waits for exactly the pinned package`() = runTest {
        every { dispatcher.willOpenPinned(any()) } returns "com.autonavi.amapauto"
        coEvery { dispatcher.dispatch(any(), any()) } returns DispatchResult(true)
        val ok = tools().also {
            it.pinnedForegroundCheck = { _, pkg -> pkg == "com.autonavi.amapauto" }
            it.naviVerifyAttempts = 2
            it.naviVerifyIntervalMs = 1L
        }.execute(call("navigate_to", """{"lat":55.0,"lon":37.0}"""))
        assertTrue(JSONObject(ok).toString(), JSONObject(ok).optBoolean("ok"))

        every { dispatcher.willOpenPinned(any()) } returns BYD_MAP
        val wrong = tools().also {
            it.pinnedForegroundCheck = { _, pkg -> pkg == "com.autonavi.amapauto" }
            it.naviVerifyAttempts = 2
            it.naviVerifyIntervalMs = 1L
        }.execute(call("navigate_to", """{"lat":55.0,"lon":37.0}"""))
        assertTrue(JSONObject(wrong).getString("error").contains(BYD_MAP))
    }

    /** No candidate means the unpinned `geo:` handoff: sending the intent is not proof a map opened. */
    @Test fun `an unpinned handoff reports unverified instead of a built route`() = runTest {
        every { dispatcher.willOpenPinned(any()) } returns null
        coEvery { dispatcher.dispatch(any(), any()) } returns DispatchResult(true)
        val t = tools().also {
            it.pinnedForegroundCheck = { _, _ -> throw AssertionError("nothing is pinned to wait for") }
            it.naviVerifyAttempts = 1
            it.naviVerifyIntervalMs = 1L
        }
        val out = JSONObject(t.execute(call("navigate_to", """{"lat":55.0,"lon":37.0}""")))
        assertTrue(out.has("error"))
        assertTrue(out.getString("error"), out.getString("error").contains("не определено"))
    }

    private companion object {
        const val BYD_MAP = "com.byd.automap"
    }
}
