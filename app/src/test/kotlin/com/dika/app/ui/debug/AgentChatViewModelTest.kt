package com.dika.app.ui.debug

import com.dika.voice.core.VoiceOverlayText

import com.dika.voice.core.VoiceLanguage

import com.dika.voice.core.AgentErrorCode

import com.dika.app.R
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.core.AgentOutcome
import com.dika.app.util.AppStrings
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The debug chat mirrors the PTT path, so its own translatable output is just the two failure
 * lines. They must resolve through resources, not Russian literals baked into the ViewModel, and
 * the test pins the resource id: switching to another key (or back to a literal) fails here.
 */
class AgentChatViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val orchestrator = mockk<AgentOrchestrator>()

    private val appStrings: AppStrings = mockk {
        every { languageTag } returns "ru"
        every { get(any(), *anyVararg()) } answers {
            val id = firstArg<Int>()
            val rest = args.drop(1).flatMap { if (it is Array<*>) it.toList() else listOf(it) }
            when (id) {
                R.string.agent_test_model_disabled -> DISABLED_HINT
                R.string.settings_error_with_message -> "$ERROR_PREFIX${rest.first()}"
                else -> error("unexpected string resource id=$id")
            }
        }
    }

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm() = AgentChatViewModel(orchestrator, appStrings)

    @Test fun `answer produces user and agent lines, busy false at the end`() = runTest(dispatcher) {
        coEvery { orchestrator.ask("电池电量多少") } returns AgentOutcome.Answer("80%")
        val viewModel = vm()

        viewModel.send("电池电量多少")
        advanceUntilIdle()

        val lines = viewModel.uiState.value.lines
        assertEquals(2, lines.size)
        assertEquals(AgentChatViewModel.ChatLine(true, "电池电量多少"), lines[0])
        assertEquals(AgentChatViewModel.ChatLine(false, "80%"), lines[1])
        assertFalse(viewModel.uiState.value.busy)
    }

    @Test fun `busy is true immediately after send, false after advanceUntilIdle`() = runTest(dispatcher) {
        coEvery { orchestrator.ask(any()) } returns AgentOutcome.Answer("80%")
        val viewModel = vm()

        viewModel.send("电池电量多少")
        assertTrue(viewModel.uiState.value.busy)

        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.busy)
    }

    @Test fun `Disabled maps to the missing-key hint line`() = runTest(dispatcher) {
        coEvery { orchestrator.ask(any()) } returns AgentOutcome.Disabled
        val viewModel = vm()

        viewModel.send("你好")
        advanceUntilIdle()

        assertEquals(DISABLED_HINT, viewModel.uiState.value.lines.last().text)
    }

    @Test fun `Error maps to the error message resource`() = runTest(dispatcher) {
        coEvery { orchestrator.ask(any()) } returns AgentOutcome.Error(AgentErrorCode.NO_CONNECTION)
        val viewModel = vm()

        viewModel.send("你好")
        advanceUntilIdle()

        assertEquals(
            "${ERROR_PREFIX}${VoiceOverlayText.agentError(AgentErrorCode.NO_CONNECTION, VoiceLanguage.RU)}",
            viewModel.uiState.value.lines.last().text,
        )
    }

    @Test fun `blank input is ignored, orchestrator never called`() = runTest(dispatcher) {
        val viewModel = vm()

        viewModel.send("  ")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.lines.isEmpty())
        coVerify(exactly = 0) { orchestrator.ask(any()) }
    }

    @Test fun `send while busy is ignored until the first completes`() = runTest(dispatcher) {
        coEvery { orchestrator.ask("第一个") } returns AgentOutcome.Answer("回答1")
        val viewModel = vm()

        viewModel.send("第一个")
        viewModel.send("第二个") // ignored while busy == true

        advanceUntilIdle()

        coVerify(exactly = 1) { orchestrator.ask(any()) }
        coVerify(exactly = 0) { orchestrator.ask("第二个") }
        assertEquals(2, viewModel.uiState.value.lines.size)
    }

    private companion object {
        const val DISABLED_HINT = "disabled-hint"
        const val ERROR_PREFIX = "error: "
    }
}
