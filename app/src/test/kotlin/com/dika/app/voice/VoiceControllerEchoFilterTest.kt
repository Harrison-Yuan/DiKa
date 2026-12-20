package com.dika.app.voice
import com.dika.voice.core.VoiceState
import com.dika.voice.session.VoiceJournalEntry
import com.dika.voice.session.VoiceJournal
import com.dika.voice.session.VoiceController

import com.dika.voice.input.MediaDuck

import android.content.Context
import com.dika.app.R
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.core.AgentOutcome
import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.data.automation.DispatchResult
import com.dika.app.util.AppStrings
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import com.dika.voice.input.AudioCapture
import com.dika.voice.input.SelfEchoFilter
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.asr.ContinuousAsrEvent
import com.dika.voice.nlu.VoiceRefusal
import com.dika.voice.tts.TtsEngine
import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.agent.AgentIdentity
import com.dika.voice.agent.AgentPersona

/**
 * Coverage for SelfEchoFilter wired into VoiceController's continuous-session
 * routeUtterance path (Task 2): a transcript matching recently spoken TTS phrases
 * is filtered and journaled as an echo, never reaching NLU/agent routing.
 */
class VoiceControllerEchoFilterTest {

    private class FakeContinuousAsr : ContinuousAsr {
        val events = MutableSharedFlow<ContinuousAsrEvent>(extraBufferCapacity = 16)
        override fun isReady(): Boolean = true
        override fun transcribe(pcm: Flow<ShortArray>): Flow<ContinuousAsrEvent> =
            flow { emitAll(events) }
    }

    private fun awaitTrue(timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        if (!condition()) fail("condition not met within ${timeoutMs}ms")
    }

    private fun awaitSubscribed(events: MutableSharedFlow<*>) = awaitTrue { events.subscriptionCount.value >= 1 }

    private fun quietTtsEngine(): TtsEngine = mockk<TtsEngine>(relaxed = true) {
        every { speaking } returns MutableStateFlow(false)
        every { audible() } returns false
    }

    @Suppress("LongParameterList") // the controller's collaborators, all defaulted
    private fun makeController(
        continuousAsr: ContinuousAsr,
        dispatcher: ActionDispatcher,
        echoFilter: SelfEchoFilter = SelfEchoFilter(),
        journal: VoiceJournal = VoiceJournal(),
        ttsEngine: TtsEngine = quietTtsEngine(),
        earcon: VoiceEarcon = mockk(relaxed = true),
        ttsEnabled: Boolean = false,
        agentIdentity: () -> AgentIdentity = { AgentIdentity("Джез", AgentPersona.NAVIGATOR) },
        appStrings: AppStrings = mockk(relaxed = true),
    ): VoiceController {
        val gate = mockk<VoiceGate>()
        every { gate.isEnabled() } returns true
        every { gate.vehicleSnapshot() } returns null
        every { gate.ttsEnabled() } returns ttsEnabled

        val audioCapture = mockk<AudioCapture>(relaxed = true)
        every { audioCapture.captureSession(any(), any<(ShortArray) -> Any?>()) } returns flow { }

        val automationEngine = mockk<AutomationEngine>(relaxed = true)
        val automationResolver = mockk<VoiceAutomationResolver>(relaxed = true)
        coEvery { automationResolver.match(any()) } returns null

        val agentOrchestrator = mockk<AgentOrchestrator>(relaxed = true)
        coEvery { agentOrchestrator.expectsFollowUp() } returns false

        return testVoiceController(
            audioCapture, mockk<MediaDuck>(relaxed = true), dispatcher, earcon, gate,
            automationEngine, automationResolver, agentOrchestrator,
            mockk<Context>(relaxed = true), ttsEngine, journal,
            continuousAsr,
            agentIdentity = agentIdentity,
            appStrings = appStrings,
            echoFilter = echoFilter
        )
    }

    @Test fun `echo transcript is filtered, journaled under the echo reason resource, not routed to NLU`() {
        val echoFilter = SelfEchoFilter()
        val journal = VoiceJournal()
        val fakeContinuousAsr = FakeContinuousAsr()
        val dispatcher = mockk<ActionDispatcher>(relaxed = true)
        val earcon = mockk<VoiceEarcon>(relaxed = true)
        val ttsEngine = mockk<TtsEngine>(relaxed = true) {
            every { speaking } returns MutableStateFlow(false)
            every { audible() } returns false
        }

        val controller = makeController(
            continuousAsr = fakeContinuousAsr,
            dispatcher = dispatcher,
            echoFilter = echoFilter,
            journal = journal,
            ttsEngine = ttsEngine,
            earcon = earcon,
            ttsEnabled = true,
            // The journal line is localized, so the test pins the resource id, not a literal.
            appStrings = mockk {
                every { get(any(), *anyVararg()) } answers {
                    if (firstArg<Int>() == R.string.voice_journal_reason_echo) "echo-reason" else "?"
                }
            },
        )

        // Simulate TTS speaking: note a phrase that will later be echoed.
        echoFilter.noteSpoken("открой окно")
        echoFilter.onPlaybackEnd()

        // Start continuous session (this fires earcon.ok() -- clear it before asserting silence below).
        controller.onPttPressed()
        awaitSubscribed(fakeContinuousAsr.events)
        earcon.let { clearMocks(it, answers = false, recordedCalls = true, childMocks = false) }
        fakeContinuousAsr.events.tryEmit(ContinuousAsrEvent.Utterance("открой окно"))

        // Wait for the echo check to complete.
        awaitTrue { journal.entries.value.isNotEmpty() }

        // The transcript should be journaled as an echo with route=REFUSED, outcome=NOT_UNDERSTOOD.
        val entries = journal.entries.value
        assertEquals("Journal should have exactly 1 entry", 1, entries.size)
        val entry = entries[0]
        assertEquals("Route should be REFUSED", VoiceJournalEntry.Route.REFUSED, entry.route)
        assertEquals(VoiceRefusal.ECHO, entry.refusal)
        assertEquals("Outcome should be NOT_UNDERSTOOD", VoiceJournalEntry.Outcome.NOT_UNDERSTOOD, entry.outcome)
        assertEquals("Reason should be the echo resource", "echo-reason", entry.reason)
        assertEquals("Transcript should be preserved", "открой окно", entry.transcript)

        // Silent drop: no earcon, no spoken "Не понял", no state flip to NotUnderstood.
        verify(exactly = 0) { earcon.fail() }
        verify(exactly = 0) { ttsEngine.speak(any()) }
        assertEquals("State must not switch to NotUnderstood", VoiceState.Listening, controller.state.value)
    }

    @Test fun `non-echo transcript passes through to NLU resolution`() {
        val journal = VoiceJournal()
        val fakeContinuousAsr = FakeContinuousAsr()
        val dispatcher = mockk<ActionDispatcher>()
        coEvery { dispatcher.dispatch(any(), any()) } returns DispatchResult(success = true, reason = null)

        val controller = makeController(
            continuousAsr = fakeContinuousAsr,
            dispatcher = dispatcher,
            journal = journal
        )

        controller.onPttPressed()
        awaitSubscribed(fakeContinuousAsr.events)
        fakeContinuousAsr.events.tryEmit(ContinuousAsrEvent.Utterance("закрой окно"))

        // Wait for NLU routing to complete.
        awaitTrue { journal.entries.value.isNotEmpty() }

        // The transcript should be journaled as a successful NLU route, not an echo.
        val entries = journal.entries.value
        assertEquals("Journal should have exactly 1 entry", 1, entries.size)
        val entry = entries[0]
        assertEquals("Route should be NLU", VoiceJournalEntry.Route.NLU, entry.route)
        assertEquals("Outcome should be OK", VoiceJournalEntry.Outcome.OK, entry.outcome)
    }

    @Test fun `noteSpoken is called when TTS speaks a successful command announce`() {
        val echoFilter = mockk<SelfEchoFilter>(relaxed = true)
        val journal = VoiceJournal()
        val fakeContinuousAsr = FakeContinuousAsr()
        val dispatcher = mockk<ActionDispatcher>()
        coEvery { dispatcher.dispatch(any(), any()) } returns DispatchResult(success = true, reason = null)
        val ttsEngine = mockk<TtsEngine>(relaxed = true) {
            every { speaking } returns MutableStateFlow(false)
            every { audible() } returns false
            every { speak(any()) } returns true
        }

        val controller = makeController(
            continuousAsr = fakeContinuousAsr,
            dispatcher = dispatcher,
            echoFilter = echoFilter,
            journal = journal,
            ttsEngine = ttsEngine,
            ttsEnabled = true,
        )

        controller.onPttPressed()
        awaitSubscribed(fakeContinuousAsr.events)
        fakeContinuousAsr.events.tryEmit(ContinuousAsrEvent.Utterance("закрой окно"))

        awaitTrue { journal.entries.value.isNotEmpty() }

        // announce() runs after record(), so a journal entry alone does not prove the announcement
        // happened. Wait for the side effect instead of moving it earlier in the controller: the
        // journal is written first on purpose, so a crash while speaking still leaves the record.
        verify(exactly = 1, timeout = 5_000) { ttsEngine.speak(any()) }
        verify(exactly = 1, timeout = 5_000) { echoFilter.noteSpoken(any()) }
    }

    @Test fun `echo with leading agent name skips the echo filter`() {
        val echoFilter = SelfEchoFilter()
        val journal = VoiceJournal()
        val fakeContinuousAsr = FakeContinuousAsr()
        val dispatcher = mockk<ActionDispatcher>()
        // Dispatch may succeed or fail, but the key point is it should be called (not filtered as echo).
        coEvery { dispatcher.dispatch(any(), any()) } returns DispatchResult(success = false, reason = "test block")

        val controller = makeController(
            continuousAsr = fakeContinuousAsr,
            dispatcher = dispatcher,
            echoFilter = echoFilter,
            journal = journal,
            agentIdentity = { AgentIdentity("Джез", AgentPersona.NAVIGATOR) }
        )

        // Simulate TTS speaking: note the command phrase (without the name).
        echoFilter.noteSpoken("открой окно")
        echoFilter.onPlaybackEnd()

        controller.onPttPressed()
        awaitSubscribed(fakeContinuousAsr.events)
        // Emit the transcript WITH the agent name prefix.
        fakeContinuousAsr.events.tryEmit(ContinuousAsrEvent.Utterance("Джез, открой окно"))

        // Wait for routing to complete.
        awaitTrue { journal.entries.value.isNotEmpty() }

        // The transcript "Джез, открой окно" should be routed (not filtered as echo)
        // because it has the agent name prefix. Even if dispatch fails, the route should be NLU, not NONE.
        val entries = journal.entries.value
        assertEquals("Journal should have 1 entry", 1, entries.size)
        val entry = entries[0]
        assertEquals("Route should be NLU (not REFUSED)", VoiceJournalEntry.Route.NLU, entry.route)
    }
}
