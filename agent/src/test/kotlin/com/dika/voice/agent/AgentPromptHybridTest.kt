package com.dika.voice.agent

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fuel sentence of the system prompt depends on the car type; the EV prompt is the default. */
class AgentPromptHybridTest {

    private class FakeBackend : AgentBackend {
        val requests = mutableListOf<List<AgentMessage>>()
        override suspend fun isConfigured() = true
        override suspend fun chat(
            messages: List<AgentMessage>,
            tools: JSONArray?,
            onDelta: ((String) -> Unit)?,
        ): Result<AgentReply> {
            requests += messages
            return Result.success(AgentReply("ок", emptyList()))
        }
    }

    private suspend fun staticPrompt(hybrid: Boolean = false): String {
        val tools = mockk<AgentToolbox>()
        coEvery { tools.schemas() } returns JSONArray()
        val backend = FakeBackend()
        AgentOrchestrator(backend, tools, isHybrid = { hybrid }).ask("привет")
        return (backend.requests.single().first() as AgentMessage.System).content
    }

    @Test fun ev_and_unknown_cars_get_the_ev_prompt() = runTest {
        assertEquals(AgentPrompts.systemRu, staticPrompt())
    }

    @Test fun a_hybrid_may_speak_about_the_tank() = runTest {
        val prompt = staticPrompt(hybrid = true)
        assertEquals(AgentPrompts.systemRuHybrid, prompt)
        assertNotEquals(AgentPrompts.systemRu, prompt)
        assertFalse(prompt.contains("данных о топливе и ДВС у тебя нет"))
        assertTrue(prompt.contains("подключаемый гибрид"))
        assertTrue(prompt.contains("fuel_range_km"))
        assertTrue(prompt.contains("ev_range_km"))
    }
}
