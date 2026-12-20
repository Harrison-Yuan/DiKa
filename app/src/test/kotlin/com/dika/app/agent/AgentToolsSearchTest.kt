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
import com.dika.app.voice.VoiceGate
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.agent.LlmConnection
import com.dika.voice.agent.AgentToolCall

class AgentToolsSearchTest {

    private val gate = mockk<VoiceGate>()
    private val battery = mockk<BatteryStateRepository>()
    private val range = mockk<RangeCalculator>()
    private val tripDao = mockk<TripDao>()
    private val chargeDao = mockk<ChargeDao>()
    private val dispatcher = mockk<ActionDispatcher>(relaxed = true)
    private val ruleDao = mockk<RuleDao>()
    private val engine = mockk<AutomationEngine>()
    private val places = mockk<PlaceRepository>()
    private val weather = mockk<WeatherClient>()
    private val openRouterClient = mockk<OpenRouterClient>()
    private val settingsRepository = mockk<SettingsRepository>()
    private val llmConnections = mockk<LlmConnectionResolver>()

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
        llmConnections = llmConnections,
    )

    private fun toolNames(arr: JSONArray): List<String> {
        val names = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            names += arr.getJSONObject(i).getJSONObject("function").getString("name")
        }
        return names
    }

    private fun openRouterConn() = LlmConnection(
        LlmConnectionResolver.ID_OPENROUTER, "OpenRouter", LlmConnectionResolver.OPENROUTER_BASE_URL, "or-key", "m",
    )

    // web_search is declared unconditionally as a function tool; the openrouter:web_search
    // server tool exists only inside the one-shot search request, never in the model's schema.
    @Test fun schemas_declare_web_search_as_a_function_tool_not_a_server_tool() = runTest {
        val arr = tools().schemas()
        assertTrue(toolNames(arr).contains("web_search"))
        for (i in 0 until arr.length()) {
            assertFalse(arr.getJSONObject(i).optString("type") == "openrouter:web_search")
        }
    }

    // A blank query never reaches a connection: it is answered from the args alone.
    @Test fun execute_web_search_blank_query_reports_missing_query() = runTest {
        val out = JSONObject(tools().execute(AgentToolCall("1", "web_search", """{"query":"  "}""")))
        assertEquals("не указан запрос", out.getString("error"))
        coVerify(exactly = 0) { llmConnections.primary() }
        coVerify(exactly = 0) { openRouterClient.chatRaw(any(), any(), any(), any(), any(), any()) }
    }

    // Primary = openrouter -> one-shot completion carrying the openrouter:web_search server tool;
    // the assistant message content is the tool result.
    @Test fun execute_web_search_primary_openrouter_uses_the_native_server_tool() = runTest {
        coEvery { llmConnections.primary() } returns openRouterConn()
        coEvery {
            openRouterClient.chatRaw(
                LlmConnectionResolver.OPENROUTER_BASE_URL, "or-key", "m", any(),
                match<JSONArray> { toolsArg ->
                    toolsArg.length() == 1 && toolsArg.getJSONObject(0).getString("type") == "openrouter:web_search"
                },
                any(),
            )
        } returns Result.success(JSONObject().put("content", "в Москве +20"))
        val out = tools().execute(AgentToolCall("1", "web_search", """{"query":"погода в Москве"}"""))
        assertEquals("в Москве +20", out)
    }

    // Custom connections have no native search: fixed Russian error, no request is made.
    @Test fun execute_web_search_primary_custom_reports_fixed_error() = runTest {
        coEvery { llmConnections.primary() } returns LlmConnection(
            LlmConnectionResolver.ID_CUSTOM, "Своё", "https://example.com/v1", "ck", "custom-model",
        )
        val out = JSONObject(tools().execute(AgentToolCall("1", "web_search", """{"query":"x"}""")))
        assertEquals("поиск недоступен", out.getString("error"))
        coVerify(exactly = 0) { openRouterClient.chatRaw(any(), any(), any(), any(), any(), any()) }
    }

    // No configured connection at all -> same fixed error.
    @Test fun execute_web_search_without_primary_reports_fixed_error() = runTest {
        coEvery { llmConnections.primary() } returns null
        val out = JSONObject(tools().execute(AgentToolCall("1", "web_search", """{"query":"x"}""")))
        assertEquals("поиск недоступен", out.getString("error"))
    }

    // The search chain collapsing must not leak the engine's English exception text to the LLM;
    // an empty or absent content maps to the same fixed error.
    @Test fun execute_web_search_search_failure_hides_the_raw_exception_message() = runTest {
        coEvery { llmConnections.primary() } returns openRouterConn()
        coEvery { openRouterClient.chatRaw(any(), any(), any(), any(), any(), any()) } returns
            Result.failure(RuntimeException("HTTP 401 Unauthorized: invalid key"))
        val out = tools().execute(AgentToolCall("1", "web_search", """{"query":"x"}"""))
        assertEquals("""{"error":"поиск недоступен"}""", out)
        assertFalse(out.contains("401"))
    }

    @Test fun execute_web_search_openrouter_blank_content_reports_fixed_error() = runTest {
        coEvery { llmConnections.primary() } returns openRouterConn()
        coEvery { openRouterClient.chatRaw(any(), any(), any(), any(), any(), any()) } returns
            Result.success(JSONObject().put("content", "   "))
        val out = JSONObject(tools().execute(AgentToolCall("1", "web_search", """{"query":"x"}""")))
        assertEquals("поиск недоступен", out.getString("error"))
    }
}
