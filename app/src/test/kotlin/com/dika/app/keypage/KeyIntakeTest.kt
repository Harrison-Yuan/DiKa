package com.dika.app.keypage

import com.dika.app.agent.CheckStatus
import com.dika.app.agent.LlmConnectionCheck
import com.dika.app.agent.LlmConnectionResolver
import com.dika.app.data.local.LocalePreferences
import com.dika.app.data.local.dao.FakeSettingsDao
import com.dika.voice.agent.LlmHttpException
import com.dika.app.data.remote.OpenRouterClient
import com.dika.app.data.repository.SettingsRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class KeyIntakeTest {

    private val dao = FakeSettingsDao()
    private val settings = SettingsRepository(dao, mockk<LocalePreferences>(relaxed = true))
    private val resolver = LlmConnectionResolver(settings)
    private val client = mockk<OpenRouterClient>()
    private var now = 5000L
    private val check = LlmConnectionCheck(resolver, client, settings) { now }
    private val intake = KeyIntake(settings, check)

    @Test
    fun `openrouter without saved model probes default model, stores key and model, marks Ok`() = runTest {
        coEvery {
            client.chatRaw(
                LlmConnectionResolver.OPENROUTER_BASE_URL,
                "sk-or-new",
                LlmConnectionResolver.DEFAULT_OPENROUTER_MODEL,
                any(),
                any(),
                any(),
            )
        } returns Result.success(JSONObject("""{"content":"ok"}"""))

        val outcome = intake.submit(KeySlot.OPENROUTER, KeySubmission(key = "sk-or-new"))

        assertEquals(KeyOutcome.Working, outcome)
        assertEquals("sk-or-new", dao.map[SettingsRepository.KEY_OPENROUTER_API_KEY])
        assertEquals(
            LlmConnectionResolver.DEFAULT_OPENROUTER_MODEL,
            dao.map[SettingsRepository.KEY_OPENROUTER_MODEL],
        )
        assertEquals("google/gemini-3.5-flash-lite", LlmConnectionResolver.DEFAULT_OPENROUTER_MODEL)
        assertEquals(CheckStatus.Ok(5000L), check.status(LlmConnectionResolver.ID_OPENROUTER))
    }

    @Test
    fun `openrouter with saved model probes saved model and keeps it`() = runTest {
        dao.map[SettingsRepository.KEY_OPENROUTER_MODEL] = "x/y"
        coEvery {
            client.chatRaw(
                LlmConnectionResolver.OPENROUTER_BASE_URL,
                "sk-or-new",
                "x/y",
                any(),
                any(),
                any(),
            )
        } returns Result.success(JSONObject("""{"content":"ok"}"""))

        val outcome = intake.submit(KeySlot.OPENROUTER, KeySubmission(key = "sk-or-new"))

        assertEquals(KeyOutcome.Working, outcome)
        assertEquals("x/y", dao.map[SettingsRepository.KEY_OPENROUTER_MODEL])
        coVerify(exactly = 1) {
            client.chatRaw(LlmConnectionResolver.OPENROUTER_BASE_URL, "sk-or-new", "x/y", any(), any(), any())
        }
    }

    @Test
    fun `openrouter rejected on 401 keeps previously saved key`() = runTest {
        dao.map[SettingsRepository.KEY_OPENROUTER_API_KEY] = "old"
        coEvery { client.chatRaw(any(), any(), any(), any(), any(), any()) } returns
            Result.failure(LlmHttpException(401))

        val outcome = intake.submit(KeySlot.OPENROUTER, KeySubmission(key = "bad-key"))

        assertTrue("Expected Rejected, got $outcome", outcome is KeyOutcome.Rejected)
        assertEquals("old", dao.map[SettingsRepository.KEY_OPENROUTER_API_KEY])
    }

    @Test
    fun `openrouter transient failures store key and leave status Unchecked`() = runTest {
        val transientFailures: List<Throwable> = listOf(
            UnknownHostException("offline"),
            LlmHttpException(429),
            LlmHttpException(503),
            LlmHttpException(408),
            SocketTimeoutException("timeout"),
        )
        for ((idx, cause) in transientFailures.withIndex()) {
            val localDao = FakeSettingsDao()
            val localSettings = SettingsRepository(localDao, mockk<LocalePreferences>(relaxed = true))
            val localResolver = LlmConnectionResolver(localSettings)
            val localCheck = LlmConnectionCheck(localResolver, client, localSettings) { now }
            val localIntake = KeyIntake(localSettings, localCheck)
            val key = "sk-transient-$idx"
            coEvery { client.chatRaw(any(), any(), any(), any(), any(), any()) } returns Result.failure(cause)

            val outcome = localIntake.submit(KeySlot.OPENROUTER, KeySubmission(key = key))

            assertTrue(
                "Expected SavedUnchecked for ${cause::class.simpleName}, got $outcome",
                outcome is KeyOutcome.SavedUnchecked,
            )
            assertEquals(key, localDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY])
            assertEquals(CheckStatus.Unchecked, localCheck.status(LlmConnectionResolver.ID_OPENROUTER))
        }
    }

    @Test
    fun `custom probes candidate values before storing anything, then saves and marks Working`() = runTest {
        var urlWhenProbed: String? = "unset"
        var keyWhenProbed: String? = "unset"
        var modelWhenProbed: String? = "unset"
        coEvery {
            client.chatRaw("https://x/v1", "k", "m", any(), any(), any())
        } answers {
            urlWhenProbed = dao.map[SettingsRepository.KEY_CUSTOM_BASE_URL]
            keyWhenProbed = dao.map[SettingsRepository.KEY_CUSTOM_API_KEY]
            modelWhenProbed = dao.map[SettingsRepository.KEY_CUSTOM_MODEL]
            Result.success(JSONObject("""{"content":"ok"}"""))
        }

        val outcome = intake.submit(
            KeySlot.CUSTOM,
            KeySubmission(key = "k", baseUrl = "https://x/v1", model = "m"),
        )

        assertTrue("Custom URL must still be blank during probe", urlWhenProbed.isNullOrBlank())
        assertTrue("Custom key must still be blank during probe", keyWhenProbed.isNullOrBlank())
        assertTrue("Custom model must still be blank during probe", modelWhenProbed.isNullOrBlank())
        assertEquals(KeyOutcome.Working, outcome)
        assertEquals("https://x/v1", dao.map[SettingsRepository.KEY_CUSTOM_BASE_URL])
        assertEquals("k", dao.map[SettingsRepository.KEY_CUSTOM_API_KEY])
        assertEquals("m", dao.map[SettingsRepository.KEY_CUSTOM_MODEL])
        assertEquals(CheckStatus.Ok(5000L), check.status(LlmConnectionResolver.ID_CUSTOM))
    }

    @Test
    fun `custom rejected on 404 leaves previously stored custom fields unchanged`() = runTest {
        dao.map[SettingsRepository.KEY_CUSTOM_BASE_URL] = "https://old/v1"
        dao.map[SettingsRepository.KEY_CUSTOM_API_KEY] = "old-k"
        dao.map[SettingsRepository.KEY_CUSTOM_MODEL] = "old-m"
        coEvery { client.chatRaw(any(), any(), any(), any(), any(), any()) } returns
            Result.failure(LlmHttpException(404))

        val outcome = intake.submit(
            KeySlot.CUSTOM,
            KeySubmission(key = "new-k", baseUrl = "https://new/v1", model = "new-m"),
        )

        assertTrue("Expected Rejected, got $outcome", outcome is KeyOutcome.Rejected)
        assertEquals("https://old/v1", dao.map[SettingsRepository.KEY_CUSTOM_BASE_URL])
        assertEquals("old-k", dao.map[SettingsRepository.KEY_CUSTOM_API_KEY])
        assertEquals("old-m", dao.map[SettingsRepository.KEY_CUSTOM_MODEL])
    }

    @Test
    fun `minimax and webhook save key directly without calling chatRaw`() = runTest {
        val minimaxOutcome = intake.submit(KeySlot.MINIMAX, KeySubmission(key = "mm-key"))
        assertEquals(KeyOutcome.Saved, minimaxOutcome)
        assertEquals("mm-key", dao.map[SettingsRepository.KEY_MINIMAX_TTS_KEY])

        val webhookOutcome = intake.submit(KeySlot.WEBHOOK_URL, KeySubmission(key = "https://x/hook"))
        assertEquals(KeyOutcome.Saved, webhookOutcome)
        assertEquals("https://x/hook", dao.map[SettingsRepository.KEY_WEBHOOK_URL])

        coVerify(exactly = 0) { client.chatRaw(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `openrouter HTTP codes map to expected outcome, reason, httpCode, and storage`() = runTest {
        data class Case(
            val code: Int,
            val rejected: Boolean,
            val reason: KeyFailReason,
            val expectStored: Boolean,
        )
        val cases = listOf(
            Case(401, rejected = true, reason = KeyFailReason.KEY_INVALID, expectStored = false),
            Case(403, rejected = true, reason = KeyFailReason.KEY_INVALID, expectStored = false),
            Case(402, rejected = false, reason = KeyFailReason.NO_CREDIT, expectStored = true),
            Case(404, rejected = false, reason = KeyFailReason.MODEL_OR_ADDRESS, expectStored = true),
            Case(400, rejected = false, reason = KeyFailReason.MODEL_OR_ADDRESS, expectStored = true),
            Case(418, rejected = false, reason = KeyFailReason.HTTP_OTHER, expectStored = true),
        )
        for (c in cases) {
            val localDao = FakeSettingsDao()
            val localSettings = SettingsRepository(localDao, mockk<LocalePreferences>(relaxed = true))
            val localCheck = LlmConnectionCheck(LlmConnectionResolver(localSettings), client, localSettings) { now }
            val localIntake = KeyIntake(localSettings, localCheck)
            coEvery { client.chatRaw(any(), any(), any(), any(), any(), any()) } returns
                Result.failure(LlmHttpException(c.code))

            val outcome = localIntake.submit(KeySlot.OPENROUTER, KeySubmission(key = "sk-${c.code}"))
            if (c.rejected) {
                val r = outcome as? KeyOutcome.Rejected
                    ?: error("OpenRouter HTTP ${c.code}: expected Rejected, got $outcome")
                assertEquals(c.reason, r.reason)
                if (c.reason == KeyFailReason.HTTP_OTHER) assertEquals(c.code, r.httpCode)
            } else {
                val s = outcome as? KeyOutcome.SavedUnchecked
                    ?: error("OpenRouter HTTP ${c.code}: expected SavedUnchecked, got $outcome")
                assertEquals(c.reason, s.reason)
                if (c.reason == KeyFailReason.HTTP_OTHER) assertEquals(c.code, s.httpCode)
            }
            if (c.expectStored) {
                assertEquals("sk-${c.code}", localDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY])
            } else {
                assertNull(localDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY])
            }
        }
    }

    @Test
    fun `custom HTTP codes reject with expected reason and store nothing`() = runTest {
        val cases = listOf(
            401 to KeyFailReason.KEY_INVALID,
            403 to KeyFailReason.KEY_INVALID,
            400 to KeyFailReason.HTTP_OTHER,
            404 to KeyFailReason.MODEL_OR_ADDRESS,
        )
        for ((code, reason) in cases) {
            dao.map.clear()
            coEvery { client.chatRaw(any(), any(), any(), any(), any(), any()) } returns
                Result.failure(LlmHttpException(code))

            val outcome = intake.submit(
                KeySlot.CUSTOM,
                KeySubmission(key = "k-$code", baseUrl = "https://x/v1", model = "m"),
            )
            val r = outcome as? KeyOutcome.Rejected
                ?: error("Custom HTTP $code: expected Rejected, got $outcome")
            assertEquals(reason, r.reason)
            if (code == 400) assertEquals(400, r.httpCode)
            assertNull(dao.map[SettingsRepository.KEY_CUSTOM_API_KEY])
            assertNull(dao.map[SettingsRepository.KEY_CUSTOM_BASE_URL])
            assertNull(dao.map[SettingsRepository.KEY_CUSTOM_MODEL])
        }
    }

    @Test
    fun `all LLM slots store values and report SavedUnchecked reason on IOException, 408, 429, 503`() = runTest {
        val causes = listOf(
            Triple(IOException("offline"), KeyFailReason.NO_CONNECTION, null),
            Triple(LlmHttpException(408), KeyFailReason.NO_CONNECTION, 408),
            Triple(LlmHttpException(429), KeyFailReason.SERVER_BUSY, 429),
            Triple(LlmHttpException(503), KeyFailReason.SERVER_ERROR, 503),
        )
        for (slot in listOf(KeySlot.OPENROUTER, KeySlot.CUSTOM)) {
            for ((cause, expectedReason, expectedHttpCode) in causes) {
                val localDao = FakeSettingsDao()
                val localSettings = SettingsRepository(localDao, mockk<LocalePreferences>(relaxed = true))
                val localCheck = LlmConnectionCheck(LlmConnectionResolver(localSettings), client, localSettings) { now }
                val localIntake = KeyIntake(localSettings, localCheck)
                coEvery { client.chatRaw(any(), any(), any(), any(), any(), any()) } returns
                    Result.failure(cause)

                val submission = if (slot == KeySlot.CUSTOM) {
                    KeySubmission(key = "k-1", baseUrl = "https://x/v1", model = "m-1")
                } else {
                    KeySubmission(key = "k-1")
                }
                val outcome = localIntake.submit(slot, submission)
                val saved = outcome as? KeyOutcome.SavedUnchecked
                    ?: error("$slot / ${cause::class.simpleName}: expected SavedUnchecked, got $outcome")
                assertEquals(expectedReason, saved.reason)
                if (expectedHttpCode == 503) assertEquals(503, saved.httpCode)

                when (slot) {
                    KeySlot.OPENROUTER -> assertEquals("k-1", localDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY])
                    KeySlot.CUSTOM -> {
                        assertEquals("k-1", localDao.map[SettingsRepository.KEY_CUSTOM_API_KEY])
                        assertEquals("https://x/v1", localDao.map[SettingsRepository.KEY_CUSTOM_BASE_URL])
                        assertEquals("m-1", localDao.map[SettingsRepository.KEY_CUSTOM_MODEL])
                    }
                    else -> Unit
                }
            }
        }
    }
}
