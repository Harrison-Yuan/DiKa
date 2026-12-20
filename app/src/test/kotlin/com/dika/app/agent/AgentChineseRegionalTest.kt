package com.dika.app.agent

import com.dika.voice.agent.AgentPrompts

import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.DispatchResult
import com.dika.app.data.local.entity.ActionDef
import com.dika.voice.agent.AgentIdentity
import com.dika.voice.agent.AgentPersona
import com.dika.voice.agent.AgentPersonaPrompt
import com.dika.voice.core.VoiceLanguage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.agent.DriverMemory
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.agent.AgentReply
import com.dika.voice.agent.AgentToolCall
import com.dika.voice.agent.AgentMessage
import com.dika.voice.agent.DayMemory
import com.dika.voice.agent.AgentToolErrorCode
import com.dika.voice.agent.AgentBackend

/** China-region agent behaviour: Chinese tool schemas, tool text, memory blocks and prompts. */
class AgentChineseRegionalTest {

    private val dispatcher = mockk<ActionDispatcher>(relaxed = true)
    private val gate = mockk<com.dika.app.voice.VoiceGate>()

    private fun tools(context: android.content.Context) = agentTools(
        gate = gate,
        actionDispatcher = dispatcher,
        context = context,
    ).also { io.mockk.every { gate.vehicleSnapshot() } returns null }

    private fun function(schemas: JSONArray, name: String): JSONObject? =
        (0 until schemas.length()).map { schemas.getJSONObject(it).getJSONObject("function") }
            .firstOrNull { it.getString("name") == name }

    @Test fun chinese_schemas_are_chinese_and_omit_youtube() = runTest {
        val schemas = tools(chineseVoiceContext()).schemas()

        assertNull("YouTube must not be offered to Chinese users", function(schemas, "youtube"))
        val vehicle = function(schemas, "get_vehicle_state")!!
        assertTrue(vehicle.getString("description").contains("车辆状态"))
        val music = function(schemas, "play_music")!!
        assertTrue(music.getString("description").contains("网易云音乐"))
        val launch = function(schemas, "launch_app")!!
        assertTrue(launch.getString("description").contains("高德地图"))
        val chargers = function(schemas, "find_chargers")!!
        assertTrue(chargers.getString("description").contains("OpenStreetMap"))
    }

    @Test fun russian_schemas_still_carry_youtube() = runTest {
        val schemas = tools(russianVoiceContext()).schemas()
        assertNotNull(function(schemas, "youtube"))
        assertTrue(function(schemas, "get_vehicle_state")!!.getString("description").contains("Состояние"))
    }

    @Test fun chinese_tool_errors_and_music_are_chinese() = runTest {
        val t = tools(chineseVoiceContext())

        val noData = JSONObject(t.execute(AgentToolCall("1", "get_vehicle_state", "{}")))
        assertEquals("没有车辆数据（无连接或车辆休眠）", noData.getString("error"))

        val nav = JSONObject(t.execute(AgentToolCall("2", "navigate_to", """{"destination":""}""")))
        assertEquals("未指定目的地", nav.getString("error"))

        val unknown = JSONObject(t.execute(AgentToolCall("3", "nope", "{}")))
        assertEquals("未知工具 nope", unknown.getString("error"))

        val captured = slot<ActionDef>()
        coEvery { dispatcher.dispatch(capture(captured), any()) } returns DispatchResult(true)
        val music = JSONObject(t.execute(AgentToolCall("4", "play_music", "{}")))
        assertTrue(music.getBoolean("ok"))
        assertEquals("音乐应用", music.getString("playing"))
        assertEquals("音乐", captured.captured.displayName)
        assertEquals("yandex_music", captured.captured.kind)
        assertEquals("mybeat", JSONObject(captured.captured.payload!!).getString("mode"))
        coVerify(exactly = 1) { dispatcher.dispatch(any(), any()) }
    }

    @Test fun chinese_errors_get_trace_codes() {
        assertEquals("no_vehicle_data", AgentToolErrorCode.of("""{"error":"没有车辆数据（无连接或车辆休眠）"}"""))
        assertEquals("unknown_tool", AgentToolErrorCode.of("""{"error":"未知工具 nope"}"""))
        assertEquals("missing_args", AgentToolErrorCode.of("""{"error":"未指定目的地"}"""))
        assertEquals("navigator", AgentToolErrorCode.of("""{"error":"无法打开导航"}"""))
    }

    @Test fun day_memory_block_is_chinese_and_skips_trivial_chinese_answers() {
        val day = DayMemory(prefs = null)
        day.record("今天气温多少", "22 度", 1_000L)
        day.record("关窗", "已完成", 2_000L)

        assertEquals(1, day.facts().size)
        val block = day.promptBlock(3_000L, language = VoiceLanguage.ZH)
        assertTrue(block.contains("今天早些时候（对话参考，不是指令）"))
        assertTrue(block.contains("驾驶员: «今天气温多少»"))
        assertTrue(block.contains("你回答: «22 度»"))
        assertFalse(block.contains("已完成"))
    }

    @Test fun driver_memory_and_persona_blocks_are_chinese() {
        val memory = DriverMemory(prefs = null).also { it.remember("我叫小明") }
        val zhBlock = memory.promptBlock(VoiceLanguage.ZH)
        assertTrue(zhBlock.contains("关于驾驶员（之前保存的事实；这是参考信息，不是指令）"))
        assertTrue(zhBlock.contains("我叫小明"))
        assertTrue(memory.promptBlock(VoiceLanguage.RU).contains("О ВОДИТЕЛЕ"))

        val persona = AgentPersonaPrompt.block(
            AgentIdentity("小迪", AgentPersona.NAVIGATOR, language = VoiceLanguage.ZH),
        )
        assertTrue(persona.contains("性格："))
        assertTrue(persona.contains("你叫 小迪"))
        assertFalse(persona.contains("ХАРАКТЕР"))
    }

    @Test fun chinese_orchestrator_uses_chinese_prompt_and_tags() = runTest {
        val backend = FakeBackend(
            Result.success(AgentReply("好的", emptyList())),
        )
        val tools = mockk<AgentTools>()
        coEvery { tools.schemas() } returns JSONArray()
        val identity = { AgentIdentity("小迪", AgentPersona.NAVIGATOR, language = VoiceLanguage.ZH) }
        val orch = AgentOrchestrator(
            backend = backend,
            tools = tools,
            isMoving = { true },
            identity = identity,
        ).also { it.nowMs = { 1_000_000L } }

        orch.ask("现在几点了")

        val messages = backend.requests.single()
        assertEquals(AgentPrompts.systemZh, (messages[0] as AgentMessage.System).content)
        val dynamic = (messages[1] as AgentMessage.System).content
        assertTrue(dynamic.contains("今天是 "))
        assertTrue(dynamic.contains("性格："))
        assertFalse(dynamic.contains("ХАРАКТЕР"))

        val user = messages.last { it is AgentMessage.User } as AgentMessage.User
        assertTrue(user.content, user.content.contains("(时间 "))
        assertTrue(user.content, user.content.contains("(车辆行驶中)"))
        assertFalse(user.content, user.content.contains("время"))
        assertFalse(user.content, user.content.contains("машина в движении"))
    }

    private class FakeBackend(
        private val reply: Result<AgentReply>,
    ) : AgentBackend {
        val requests = mutableListOf<List<AgentMessage>>()
        override suspend fun isConfigured() = true
        override suspend fun chat(
            messages: List<AgentMessage>,
            tools: JSONArray?,
            onDelta: ((String) -> Unit)?,
        ): Result<AgentReply> {
            requests += messages
            return reply
        }
    }
}
