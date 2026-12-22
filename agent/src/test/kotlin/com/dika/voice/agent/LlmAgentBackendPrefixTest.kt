package com.dika.voice.agent

import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the request carries beyond the messages: domestic OpenAI-compatible endpoints get plain
 * string content (no Anthropic/OpenRouter cache breakpoint) and only the custom slot gets the
 * user's own extra fields.
 */
class LlmAgentBackendPrefixTest {

    private val client = mockk<LlmTransport>()
    private val resolver = mockk<LlmConnectionProvider>()
    private val backend = LlmAgentBackend(client, resolver)

    private fun conn(id: String, extraJson: String = "") =
        LlmConnection(id, id, "https://$id/v1", "key-$id", "model-$id", extraJson)

    private val messages = listOf(
        AgentMessage.System("СТАТИКА"),
        AgentMessage.System("динамика"),
        AgentMessage.User("какой заряд"),
    )

    private suspend fun wireFor(id: String): JSONArray {
        coEvery { resolver.primary() } returns conn(id)
        coEvery { resolver.fallback() } returns null
        val captured = slot<JSONArray>()
        coEvery { client.chatRaw(any(), any(), any(), capture(captured), any(), any()) } returns
            Result.success(JSONObject("""{"content":"ок"}"""))
        backend.chat(messages, null)
        return captured.captured
    }

    @Test fun built_in_connection_gets_plain_string_content() = runTest {
        val wire = wireFor(LlmConnectionIds.ID_OPENROUTER)
        assertEquals("СТАТИКА", wire.getJSONObject(0).getString("content"))
        assertEquals("динамика", wire.getJSONObject(1).getString("content"))
    }

    @Test fun other_endpoints_get_plain_string_content() = runTest {
        val wire = wireFor(LlmConnectionIds.ID_CUSTOM)
        assertEquals("СТАТИКА", wire.getJSONObject(0).getString("content"))
    }

    @Test fun built_in_connection_sends_no_extras() {
        assertNull(LlmAgentBackend.providerExtras(conn(LlmConnectionIds.ID_OPENROUTER), streaming = false))
    }

    @Test fun custom_extras_cannot_reroute_the_request() {
        val extras = LlmAgentBackend.providerExtras(
            conn(LlmConnectionIds.ID_CUSTOM, """{"model":"other","tools":[],"temperature":1}"""),
            streaming = false,
        )!!
        assertFalse(extras.has("model"))
        assertFalse(extras.has("tools"))
        assertTrue(extras.has("temperature"))
    }
}
