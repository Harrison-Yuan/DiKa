package com.dika.app.agent

import com.dika.app.data.repository.SettingsRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.dika.voice.agent.LlmConnection

class LlmConnectionResolverTest {

    // History key names of the retired Google-direct slot; its SettingsRepository constants are gone.
    private companion object {
        const val LEGACY_GOOGLE_API_KEY = "google_api_key"
        const val LEGACY_GOOGLE_MODEL = "google_model"
    }

    private val settings = mockk<SettingsRepository>()
    private val resolver = LlmConnectionResolver(settings)

    private fun stub(vararg pairs: Pair<String, String>) {
        coEvery { settings.getString(any(), any()) } answers {
            pairs.toMap()[firstArg()] ?: secondArg()
        }
    }

    @Test
    fun `openrouter configured when key and model set`() = runTest {
        stub(
            SettingsRepository.KEY_OPENROUTER_API_KEY to "sk-or-1",
            SettingsRepository.KEY_OPENROUTER_MODEL to "z-ai/glm-4.6",
        )
        val c = resolver.get(LlmConnectionResolver.ID_OPENROUTER)!!
        assertEquals("OpenRouter", c.label)
        assertEquals("https://openrouter.ai/api/v1", c.baseUrl)
        assertEquals("z-ai/glm-4.6", c.model)
    }

    @Test
    fun `openrouter without model is not configured`() = runTest {
        stub(SettingsRepository.KEY_OPENROUTER_API_KEY to "sk-or-1")
        assertNull(resolver.get(LlmConnectionResolver.ID_OPENROUTER))
    }

    @Test
    fun `retired google slot never resolves, even with a leftover key and model`() = runTest {
        stub(
            SettingsRepository.KEY_AGENT_PRIMARY_CONN to "google",
            SettingsRepository.KEY_AGENT_FALLBACK_CONN to "google",
            LEGACY_GOOGLE_API_KEY to "g",
            LEGACY_GOOGLE_MODEL to "gemini-4-hydrogen",
        )
        assertNull(resolver.get("google"))
        assertEquals(emptyList<LlmConnection>(), resolver.configured())
    }

    @Test
    fun `custom needs url key and model, trailing slash trimmed, blank name defaults`() = runTest {
        stub(
            SettingsRepository.KEY_CUSTOM_BASE_URL to "https://api.deepseek.com/v1/",
            SettingsRepository.KEY_CUSTOM_API_KEY to "dk",
            SettingsRepository.KEY_CUSTOM_MODEL to "deepseek-chat",
        )
        val c = resolver.get(LlmConnectionResolver.ID_CUSTOM)!!
        assertEquals("https://api.deepseek.com/v1", c.baseUrl)
        // An unnamed connection is labelled in the language this build ships, because the label is
        // what the voice path says back to the driver.
        assertEquals("自定义", c.label)
    }

    @Test
    fun `custom without model is not configured`() = runTest {
        stub(
            SettingsRepository.KEY_CUSTOM_BASE_URL to "https://x/v1",
            SettingsRepository.KEY_CUSTOM_API_KEY to "k",
        )
        assertNull(resolver.get(LlmConnectionResolver.ID_CUSTOM))
    }

    @Test
    fun `primary defaults to openrouter when key unset`() = runTest {
        stub(
            SettingsRepository.KEY_OPENROUTER_API_KEY to "sk",
            SettingsRepository.KEY_OPENROUTER_MODEL to "m",
        )
        assertEquals(LlmConnectionResolver.ID_OPENROUTER, resolver.primary()!!.id)
    }

    @Test
    fun `primary falls back to the only configured slot when the chosen one is unset (#172)`() = runTest {
        stub(
            SettingsRepository.KEY_CUSTOM_BASE_URL to "https://routerai.ru/v1",
            SettingsRepository.KEY_CUSTOM_API_KEY to "k",
            SettingsRepository.KEY_CUSTOM_MODEL to "m",
        )
        assertEquals(LlmConnectionResolver.ID_CUSTOM, resolver.primary()!!.id)
    }

    @Test
    fun `primary falls back when the chosen slot is not configured`() = runTest {
        stub(
            SettingsRepository.KEY_AGENT_PRIMARY_CONN to LlmConnectionResolver.ID_OPENROUTER,
            SettingsRepository.KEY_CUSTOM_BASE_URL to "https://x/v1",
            SettingsRepository.KEY_CUSTOM_API_KEY to "ck",
            SettingsRepository.KEY_CUSTOM_MODEL to "cm",
        )
        assertEquals(LlmConnectionResolver.ID_CUSTOM, resolver.primary()!!.id)
    }

    @Test
    fun `primary resolves custom when selected and configured`() = runTest {
        stub(
            SettingsRepository.KEY_AGENT_PRIMARY_CONN to LlmConnectionResolver.ID_CUSTOM,
            SettingsRepository.KEY_CUSTOM_BASE_URL to "https://x/v1",
            SettingsRepository.KEY_CUSTOM_API_KEY to "ck",
            SettingsRepository.KEY_CUSTOM_MODEL to "cm",
        )
        assertEquals(LlmConnectionResolver.ID_CUSTOM, resolver.primary()!!.id)
    }

    @Test
    fun `fallback null when same as primary or unconfigured`() = runTest {
        stub(
            SettingsRepository.KEY_AGENT_PRIMARY_CONN to LlmConnectionResolver.ID_OPENROUTER,
            SettingsRepository.KEY_AGENT_FALLBACK_CONN to LlmConnectionResolver.ID_OPENROUTER,
            SettingsRepository.KEY_OPENROUTER_API_KEY to "sk",
            SettingsRepository.KEY_OPENROUTER_MODEL to "m",
        )
        assertNull(resolver.fallback())
    }

    @Test
    fun `fallback resolves distinct configured connection`() = runTest {
        stub(
            SettingsRepository.KEY_AGENT_PRIMARY_CONN to LlmConnectionResolver.ID_CUSTOM,
            SettingsRepository.KEY_AGENT_FALLBACK_CONN to LlmConnectionResolver.ID_OPENROUTER,
            SettingsRepository.KEY_CUSTOM_BASE_URL to "https://x/v1",
            SettingsRepository.KEY_CUSTOM_API_KEY to "ck",
            SettingsRepository.KEY_CUSTOM_MODEL to "cm",
            SettingsRepository.KEY_OPENROUTER_API_KEY to "sk",
            SettingsRepository.KEY_OPENROUTER_MODEL to "m",
        )
        assertEquals(LlmConnectionResolver.ID_OPENROUTER, resolver.fallback()!!.id)
    }

    @Test
    fun `configured lists all configured connections in fixed slot order`() = runTest {
        stub(
            SettingsRepository.KEY_OPENROUTER_API_KEY to "sk",
            SettingsRepository.KEY_OPENROUTER_MODEL to "or-m",
            SettingsRepository.KEY_CUSTOM_BASE_URL to "https://x/v1",
            SettingsRepository.KEY_CUSTOM_API_KEY to "ck",
            SettingsRepository.KEY_CUSTOM_MODEL to "cm",
        )
        assertEquals(
            listOf(
                LlmConnectionResolver.ID_OPENROUTER,
                LlmConnectionResolver.ID_CUSTOM,
            ),
            resolver.configured().map { it.id },
        )
    }

    @Test
    fun `unmigrated zai key alone leaves configured empty and get zai null`() = runTest {
        stub(SettingsRepository.KEY_ZAI_API_KEY to "zk")
        assertEquals(emptyList<LlmConnection>(), resolver.configured())
        assertNull(resolver.get("zai"))
    }
}
