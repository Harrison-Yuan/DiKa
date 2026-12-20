package com.dika.voice.agent

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.core.AgentOutcome

/** askDetached(): automation-origin agent turn — isolated from the live conversation. */
class AgentOrchestratorDetachedTest {

    // Reuse the fake backend pattern from AgentOrchestratorTest.kt: a stub AgentBackend whose
    // chat() returns a scripted reply, mockk AgentTools with schemas() returning JSONArray().

    private class FakeBackend(
        var configured: Boolean = true,
        val reply: Result<AgentReply>? = null,
    ) : AgentBackend {
        val requests = mutableListOf<List<AgentMessage>>()
        override suspend fun isConfigured() = configured
        override suspend fun chat(
            messages: List<AgentMessage>,
            tools: JSONArray?,
            onDelta: ((String) -> Unit)?,
        ): Result<AgentReply> {
            requests += messages
            return reply ?: Result.failure(IllegalStateException("no scripted reply"))
        }
    }

    private fun answer(text: String) = Result.success(AgentReply(text, emptyList()))

    private fun defaultTools(): AgentToolbox = mockk<AgentToolbox>().also { t ->
        coEvery { t.schemas(includeAutomationTools = false) } returns JSONArray()
    }

    private fun makeOrchestrator(
        reply: Result<AgentReply>? = null,
        configured: Boolean = true,
        tools: AgentToolbox = defaultTools(),
        backend: FakeBackend = FakeBackend(configured = configured, reply = reply),
    ): AgentOrchestrator =
        AgentOrchestrator(backend, tools, isMoving = { moving }).also { it.nowMs = { clock } }

    private var moving = false
    private var clock = java.util.Calendar.getInstance().apply {
        clear(); set(2026, java.util.Calendar.SEPTEMBER, 25, 7, 30)
    }.timeInMillis

    // A detached turn talks to an automation rule, not the driver: the memory tools are
    // withheld there, and the driver facts must not ride in its system prompt either.
    @Test
    fun `detached prompt carries no driver memory block`() = runTest {
        val backend = FakeBackend(reply = answer("ок"))
        val orch = AgentOrchestrator(
            backend, defaultTools(), isMoving = { false },
            memoryBlock = { "\nО ВОДИТЕЛЕ (факты):\n- Водителя зовут Андрей" },
        )
        orch.askDetached("сводка")
        val sys = (backend.requests.single().first() as AgentMessage.System).content
        assertFalse(sys.contains("Водителя зовут Андрей"))
    }

    @Test
    fun `answer is returned without touching the shared history`() = runTest {
        val orch = makeOrchestrator(reply = answer("Погода солнечная"))
        val r = orch.askDetached("сводка погоды")
        assertEquals("Погода солнечная", (r as AgentOutcome.Answer).text)
        // Shared conversation stays untouched: no follow-up window opened.
        assertFalse(orch.expectsFollowUp())
    }

    @Test
    fun `detached question does not open a follow-up window`() = runTest {
        val orch = makeOrchestrator(reply = answer("Какое окно?"))  // ends with "?"
        orch.askDetached("открой окно")
        assertFalse(orch.expectsFollowUp())
    }

    @Test
    fun `unconfigured backend returns Error`() = runTest {
        val orch = makeOrchestrator(configured = false)
        assertTrue(orch.askDetached("привет") is AgentOutcome.Error)
    }

    @Test
    fun `blank prompt returns Disabled`() = runTest {
        assertEquals(AgentOutcome.Disabled, makeOrchestrator(reply = answer("x")).askDetached("   "))
    }

    // An automation prompt is not the driver talking: the moving tag would be a lie about who
    // is asking, and it would push the answer to a single word.
    @Test
    fun `detached prompt is not tagged while the car moves`() = runTest {
        moving = true
        val backend = FakeBackend(reply = answer("Погода солнечная"))
        makeOrchestrator(backend = backend).askDetached("сводка погоды")
        val user = backend.requests.single().last() as AgentMessage.User
        assertEquals("сводка погоды (время 07:30)", user.content)
    }

    // No memory rides in a detached prompt, so both system messages must be byte-identical
    // between two turns minutes apart: the time lives only on the user line.
    @Test
    fun `detached system messages do not change with the clock`() = runTest {
        val first = FakeBackend(reply = answer("ок"))
        makeOrchestrator(backend = first).askDetached("сводка")
        clock += 17 * 60_000L
        val second = FakeBackend(reply = answer("ок"))
        makeOrchestrator(backend = second).askDetached("сводка")
        val a = first.requests.single().filterIsInstance<AgentMessage.System>()
        val b = second.requests.single().filterIsInstance<AgentMessage.System>()
        assertEquals(2, a.size)
        assertEquals(a, b)
        assertEquals("сводка (время 07:47)", (second.requests.single().last() as AgentMessage.User).content)
    }

    @Test
    fun `schemas are requested without automation tools`() = runTest {
        // verify tools.schemas(includeAutomationTools = false) was called (mockk coVerify)
        val tools = mockk<AgentToolbox>(relaxed = true)
        coEvery { tools.schemas(includeAutomationTools = false) } returns JSONArray()
        val orch = makeOrchestrator(reply = answer("ок"), tools = tools)
        orch.askDetached("тест")
        io.mockk.coVerify(exactly = 1) { tools.schemas(includeAutomationTools = false) }
    }
}
