package com.dika.app.agent

import com.dika.app.data.local.dao.RuleDao
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.agent.AgentReply
import com.dika.voice.agent.AgentToolCall
import com.dika.voice.agent.AgentMessage
import com.dika.voice.agent.AgentBackend
import com.dika.voice.core.AgentOutcome

/**
 * Wave 6, offline half: the eval set itself has to be valid before it is worth spending tokens
 * on a live model. Every expected tool must exist in the schema the model is shown, every
 * command id must exist in the catalog, and the loop must carry each expectation end to end
 * when a fake model produces it. The live half lives in scripts/agent-eval.sh.
 */
class AgentEvalOfflineTest {

    private class FakeBackend(private val scripted: List<Result<AgentReply>>) : AgentBackend {
        private var index = 0
        override suspend fun isConfigured() = true
        override suspend fun chat(
            messages: List<AgentMessage>,
            tools: JSONArray?,
            onDelta: ((String) -> Unit)?,
        ): Result<AgentReply> = scripted[index++]
    }

    private fun realTools() = agentTools(
        ruleDao = mockk<RuleDao>().also {
            coEvery { it.getEnabled() } returns emptyList()
            every { it.getAll() } returns MutableStateFlow(emptyList())
        },
    ).also { it.ruleWatchScope = CoroutineScope(Dispatchers.Unconfined) }

    @Test fun the_set_has_no_duplicate_utterances_and_keeps_its_traps() {
        val duplicates = AgentEvalCases.ALL.groupBy { it.utterance }.filterValues { it.size > 1 }
        assertTrue("duplicate utterances: ${duplicates.keys}", duplicates.isEmpty())
        // Traps are the point of the automation class: at least two must expect a question.
        assertTrue(AgentEvalCases.AUTOMATION.count { it.tool == null } >= 2)
    }

    @Test fun every_expected_tool_exists_in_the_schema() = runTest {
        val schemas = realTools().schemas()
        val names = (0 until schemas.length())
            .map { schemas.getJSONObject(it).getJSONObject("function").getString("name") }
            .toSet()
        val missing = AgentEvalCases.ALL.mapNotNull { it.tool }.distinct().filterNot { it in names }
        assertTrue("eval expects tools the model is never shown: $missing", missing.isEmpty())
    }

    @Test fun every_expected_command_id_exists_in_the_catalog() {
        val ids = AgentCommandCatalog.ALL.map { it.id }.toSet()
        val missing = AgentEvalCases.ALL
            .filter { it.tool == "vehicle_control" }
            .flatMap { it.args }
            .filterNot { it in ids }
        assertTrue("eval expects command ids that do not exist: $missing", missing.isEmpty())
    }

    // The harness, not the model: a scripted tool call must actually reach AgentTools and come
    // back as an answer, for every acting case in the set.
    @Test fun an_acting_case_runs_through_the_loop() = runTest {
        val tools = mockk<AgentTools>()
        coEvery { tools.schemas() } returns JSONArray()
        val calls = mutableListOf<String>()
        coEvery { tools.execute(any(), any()) } coAnswers {
            calls += (firstArg<AgentToolCall>()).name
            """{"ok":true}"""
        }
        for (case in AgentEvalCases.ACT) {
            val toolReply = Result.success(AgentReply(null, listOf(
                AgentToolCall("c1", case.tool!!, """{"command":"${case.args.firstOrNull() ?: ""}"}"""))))
            val replies = if (case.tool in setOf("vehicle_control", "media_volume")) {
                listOf(toolReply)
            } else {
                listOf(toolReply, Result.success(AgentReply("Готово", emptyList())))
            }
            val backend = FakeBackend(replies)
            val result = AgentOrchestrator(backend, tools).ask(case.utterance)
            assertTrue(case.utterance, result is AgentOutcome.Answer)
        }
        assertEquals(AgentEvalCases.ACT.map { it.tool }, calls)
    }

    // A "don't act" case that the model answers in words must leave the car alone.
    @Test fun a_no_act_case_touches_nothing() = runTest {
        val tools = mockk<AgentTools>()
        coEvery { tools.schemas() } returns JSONArray()
        for (case in AgentEvalCases.NO_ACT) {
            val backend = FakeBackend(listOf(Result.success(AgentReply("Понял", emptyList()))))
            val result = AgentOrchestrator(backend, tools).ask(case.utterance)
            assertEquals(case.utterance, "Понял", (result as AgentOutcome.Answer).text)
        }
        // tools.execute is not stubbed at all: any call would fail the test with a mockk error.
    }

    private class ScriptedConversationBackend(private val turns: List<EvalTurn>) : AgentBackend {
        private var turnIndex = 0
        override suspend fun isConfigured() = true
        override suspend fun chat(
            messages: List<AgentMessage>,
            tools: JSONArray?,
            onDelta: ((String) -> Unit)?,
        ): Result<AgentReply> {
            if (messages.lastOrNull() is AgentMessage.Tool) {
                return Result.success(AgentReply("Готово", emptyList()))
            }
            val turn = turns[turnIndex++]
            val tool = turn.tool
                ?: return Result.success(AgentReply("Уточни, пожалуйста", emptyList()))
            val args = when (tool) {
                "vehicle_control" -> """{"command":"${turn.args.firstOrNull() ?: ""}"}"""
                "create_automation" ->
                    """{"name":"Правило","trigger":{"kind":"param","param":"SOC","operator":"<","value":"15"},""" +
                        """"actions":[{"kind":"param","command":"windows_close_all"}]}"""
                "query_trips" -> """{"period":"week"}"""
                else -> "{}"
            }
            return Result.success(
                AgentReply(null, listOf(AgentToolCall("c$turnIndex", tool, args))),
            )
        }
    }

    @Test fun `conversations are valid and reference real tools, commands and schemas`() = runTest {
        val schemas = realTools().schemas()
        val names = (0 until schemas.length())
            .map { schemas.getJSONObject(it).getJSONObject("function").getString("name") }
            .toSet()
        val ids = AgentCommandCatalog.ALL.map { it.id }.toSet()
        assertTrue("expected a few multi-turn scenarios", AgentEvalCases.CONVERSATIONS.size >= 4)
        val allUtterances = mutableListOf<String>()
        for (conv in AgentEvalCases.CONVERSATIONS) {
            assertTrue("${conv.name}: needs at least two turns", conv.turns.size >= 2)
            val duplicates = conv.turns.groupBy { it.utterance }.filterValues { it.size > 1 }
            assertTrue("${conv.name}: duplicate utterances: ${duplicates.keys}", duplicates.isEmpty())
            for (turn in conv.turns) {
                allUtterances += turn.utterance
                val tool = turn.tool
                if (tool == null) {
                    assertTrue("${conv.name}#${turn.utterance}: no-tool turn must not expect args",
                        turn.args.isEmpty())
                    continue
                }
                assertTrue("${conv.name}#${turn.utterance}: unknown tool $tool", tool in names)
                if (tool == "vehicle_control") {
                    val missing = turn.args.filterNot { it in ids }
                    assertTrue("${conv.name}#${turn.utterance}: unknown command ids $missing",
                        missing.isEmpty())
                }
            }
        }
        assertTrue("same utterance appears in more than one conversation",
            allUtterances.size == allUtterances.distinct().size)
    }

    @Test fun `multi-turn scenarios run through the full loop with tool execution`() = runTest {
        val schemas = realTools().schemas()
        for (conv in AgentEvalCases.CONVERSATIONS) {
            val calls = mutableListOf<AgentToolCall>()
            val tools = mockk<AgentTools>(relaxed = true)
            coEvery { tools.schemas() } returns schemas
            coEvery { tools.execute(any(), any()) } coAnswers {
                calls += firstArg<AgentToolCall>()
                """{"ok":true}"""
            }
            val backend = ScriptedConversationBackend(conv.turns)
            val orchestrator = AgentOrchestrator(backend, tools)
            for ((index, turn) in conv.turns.withIndex()) {
                val before = calls.size
                val result = orchestrator.ask(turn.utterance)
                assertTrue("${conv.name}#$index '${turn.utterance}': $result", result is AgentOutcome.Answer)
                val turnCalls = calls.subList(before, calls.size)
                if (turn.tool == null) {
                    assertTrue("${conv.name}#$index expected words only, got ${turnCalls.map { it.name }}",
                        turnCalls.isEmpty())
                } else {
                    val matched = turnCalls.any { call ->
                        call.name == turn.tool && turn.args.all { arg ->
                            call.arguments.contains(arg, ignoreCase = true)
                        }
                    }
                    assertTrue(
                        "${conv.name}#$index expected ${turn.tool}${turn.args}, got " +
                            turnCalls.joinToString { "${it.name}(${it.arguments})" },
                        matched,
                    )
                }
            }
        }
    }
}
