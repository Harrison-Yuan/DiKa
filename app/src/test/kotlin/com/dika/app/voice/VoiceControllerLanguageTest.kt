package com.dika.app.voice

import com.dika.voice.session.SessionNavigation
import com.dika.voice.session.VoiceJournalEntry
import com.dika.voice.session.VoiceJournal
import com.dika.voice.session.VoiceController

import com.dika.voice.core.AgentErrorCode

import com.dika.voice.input.MediaDuck

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.core.AgentOutcome
import com.dika.app.agent.AgentTools
import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.data.automation.DispatchResult
import com.dika.app.data.local.entity.ActionDef
import com.dika.app.data.remote.DiParsData
import com.dika.app.data.remote.diParsData
import com.dika.app.util.appStringsOver
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference
import com.dika.voice.input.AudioCapture
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.asr.ContinuousAsrEvent
import com.dika.voice.nlu.VoiceRefusal
import com.dika.voice.tts.TtsEngine
import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.agent.AgentIdentity
import com.dika.voice.agent.AgentPersona
import com.dika.voice.core.VoiceOverlayText

/**
 * Language routing in [VoiceController]: English parses offline commands and answers read
 * questions in English; online-only languages bypass offline parsing and fall back to the agent.
 */
class VoiceControllerLanguageTest {

    private class FakeContinuousAsr : ContinuousAsr {
        val events = MutableSharedFlow<ContinuousAsrEvent>(extraBufferCapacity = 16)
        override fun isReady(): Boolean = true
        override fun transcribe(pcm: Flow<ShortArray>): Flow<ContinuousAsrEvent> = events
    }

    @Suppress("LongParameterList") // test rig: one field per collaborator the cases inspect
    private class Rig(
        val controller: VoiceController,
        val asr: FakeContinuousAsr,
        val agent: AgentOrchestrator,
        val dispatcher: ActionDispatcher,
        val tts: TtsEngine,
        val journal: VoiceJournal,
        val context: Context,
    ) {
        val shown = AtomicReference<String?>(null)
    }

    private fun awaitTrue(timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        fail("condition not met within ${timeoutMs}ms")
    }

    private fun rig(
        snapshot: DiParsData?,
        language: VoiceLanguage = VoiceLanguage.RU,
        rangeKm: Double? = null,
        agentResult: AgentOutcome = AgentOutcome.Disabled,
        agentTools: AgentTools? = null,
    ): Rig {
        val gate = mockk<VoiceGate> {
            every { isEnabled() } returns true
            every { vehicleSnapshot() } returns snapshot
            every { snapshotAgeMs() } returns 1_000L
            every { rangeKm() } returns rangeKm
            every { ttsEnabled() } returns true
        }
        val audioCapture = mockk<AudioCapture>(relaxed = true)
        every { audioCapture.captureSession(any(), any<(ShortArray) -> Any?>()) } returns flow { }
        val resolver = mockk<VoiceAutomationResolver>()
        coEvery { resolver.match(any()) } returns null
        val agent = mockk<AgentOrchestrator>(relaxed = true)
        coEvery { agent.ask(any(), any(), any()) } returns agentResult
        coEvery { agent.expectsFollowUp() } returns false
        val ctx = mockk<Context>(relaxed = true)
        val tts = mockk<TtsEngine>(relaxed = true) {
            every { speaking } returns MutableStateFlow(false)
            every { speak(any()) } returns true
        }
        val dispatcher = mockk<ActionDispatcher>(relaxed = true)
        coEvery { dispatcher.dispatch(any<ActionDef>(), any()) } returns DispatchResult(true)
        val asr = FakeContinuousAsr()
        val journal = VoiceJournal()
        val controller = testVoiceController(
            audioCapture, mockk<MediaDuck>(relaxed = true), dispatcher, mockk(relaxed = true), gate,
            mockk<AutomationEngine>(relaxed = true), resolver, agent, ctx, tts, journal, asr,
            agentIdentity = { AgentIdentity("", AgentPersona.NAVIGATOR, language = language) },
            appStrings = appStringsOver(ctx),
            navigation = agentTools?.let { AppSessionNavigation({ it }, ctx) } ?: SessionNavigation.NONE,
        )
        return Rig(controller, asr, agent, dispatcher, tts, journal, ctx).also { r ->
            controller.showAnswerHook = { r.shown.set(it) }
        }
    }

    private fun Rig.say(text: String): VoiceJournalEntry {
        controller.onPttPressed()
        awaitTrue { controller.listening.value }
        awaitTrue { asr.events.subscriptionCount.value >= 1 }
        asr.events.tryEmit(ContinuousAsrEvent.Utterance(text))
        awaitTrue { journal.entries.value.isNotEmpty() }
        return journal.entries.value.first()
    }

    @Test fun `english identity dispatches offline command without agent`() {
        val r = rig(diParsData(soc = 72), language = VoiceLanguage.EN)
        val entry = r.say("close the sunroof")

        assertEquals(VoiceJournalEntry.Route.NLU, entry.route)
        assertEquals(VoiceJournalEntry.Outcome.OK, entry.outcome)
        coVerify(exactly = 1) { r.dispatcher.dispatch(match { it.command == "天窗打开0" }, any()) }
        coVerify(exactly = 0) { r.agent.ask(any(), any(), any()) }
    }

    @Test fun `english identity answers read question in english without agent`() {
        val r = rig(diParsData(soc = 72), language = VoiceLanguage.EN)
        val entry = r.say("what is the battery charge")

        assertEquals(VoiceJournalEntry.Route.NLU, entry.route)
        assertEquals(VoiceJournalEntry.Outcome.OK, entry.outcome)
        assertEquals("ask:soc", entry.command)
        assertEquals("The battery is at 72 percent.", entry.answer)
        awaitTrue { r.shown.get() == "The battery is at 72 percent." }
        verify { r.tts.speak("The battery is at 72 percent.") }
        coVerify(exactly = 0) { r.agent.ask(any(), any(), any()) }
        coVerify(exactly = 0) { r.dispatcher.dispatch(any<ActionDef>(), any()) }
    }

    @Test fun `online only language sends russian phrase to agent without dispatching`() {
        val r = rig(diParsData(soc = 72), language = VoiceLanguage.DE, agentResult = AgentOutcome.Answer("Verstanden."))
        val entry = r.say("закрой люк")

        assertEquals(VoiceJournalEntry.Route.AGENT, entry.route)
        assertEquals(VoiceRefusal.UNRECOGNIZED, entry.refusal)
        coVerify(exactly = 0) { r.dispatcher.dispatch(any<ActionDef>(), any()) }
        coVerify(exactly = 1) { r.agent.ask("закрой люк", any(), any()) }
    }

    private fun navRig(language: VoiceLanguage, navigatorInstalled: Boolean): Pair<Rig, AgentTools> {
        val agentTools = mockk<AgentTools>(relaxed = true)
        every { agentTools.chosenNavigatorPackages() } returns listOf("ru.yandex.yandexnavi")
        val r = rig(diParsData(soc = 72), language = language, agentTools = agentTools)
        val pm = mockk<PackageManager>(relaxed = true)
        every { r.context.packageManager } returns pm
        every { pm.getLaunchIntentForPackage("ru.yandex.yandexnavi") } returns
            if (navigatorInstalled) mockk<Intent>() else null
        return r to agentTools
    }

    @Test fun `english open the navigator with no navigator installed speaks EN failed`() {
        val (r, _) = navRig(VoiceLanguage.EN, navigatorInstalled = false)
        r.say("open the navigator")
        awaitTrue { r.shown.get() != null }
        verify(exactly = 1) { r.tts.speak(VoiceLanguage.EN.failed) }
    }

    @Test fun `russian open the navigator with no navigator installed speaks Russian message`() {
        val (r, _) = navRig(VoiceLanguage.RU, navigatorInstalled = false)
        r.say("открой навигатор")
        awaitTrue { r.shown.get() != null }
        verify(exactly = 1) { r.tts.speak("Навигатор не установлен") }
    }

    @Test fun `english route home with address missing speaks EN failed`() {
        val (r, agentTools) = navRig(VoiceLanguage.EN, navigatorInstalled = true)
        coEvery { agentTools.routeHomeWork("home", false) } returns AgentTools.HomeWorkRoute(
            error = "адрес не найден",
            viaPlace = false,
            placeName = "Дом",
            json = """{"error":"адрес не найден"}""",
            addressMissing = true,
        )
        r.say("route home")
        awaitTrue { r.shown.get() != null }
        verify(exactly = 1) { r.tts.speak(VoiceLanguage.EN.failed) }
    }

    @Test fun `russian route home with address missing speaks Russian message`() {
        val (r, agentTools) = navRig(VoiceLanguage.RU, navigatorInstalled = true)
        coEvery { agentTools.routeHomeWork("home", false) } returns AgentTools.HomeWorkRoute(
            error = "адрес не найден",
            viaPlace = false,
            placeName = "Дом",
            json = """{"error":"адрес не найден"}""",
            addressMissing = true,
        )
        r.say("маршрут домой")
        awaitTrue { r.shown.get() != null }
        verify(exactly = 1) {
            r.tts.speak("Адрес «Дом» не найден. Добавь Место «Дом» в DiKa или сохрани точку «Дом» в навигаторе")
        }
    }

    @Test fun `english offline command done shows English overlay without Russian prefix`() {
        val r = rig(diParsData(soc = 72), language = VoiceLanguage.EN)
        r.say("close the sunroof")
        awaitTrue { r.shown.get() == VoiceOverlayText.done(VoiceLanguage.EN, "close the sunroof") }
    }

    @Test fun `spanish offline command done and question answer show Spanish overlay`() {
        val r = rig(diParsData(soc = 72), language = VoiceLanguage.ES)
        r.say("cierra el techo")
        awaitTrue { r.shown.get() == VoiceOverlayText.done(VoiceLanguage.ES, "cierra el techo") }

        val q = rig(diParsData(soc = 72), language = VoiceLanguage.ES)
        q.say("cuál es la carga")
        awaitTrue { q.shown.get() == "La batería está al 72 por ciento." }
    }

    @Test fun `english open navigator missing shows localized overlay without Cyrillic`() {
        val (r, _) = navRig(VoiceLanguage.EN, navigatorInstalled = false)
        r.say("open the navigator")
        awaitTrue {
            r.shown.get() == VoiceOverlayText.refused(
                VoiceLanguage.EN,
                "open the navigator",
                VoiceOverlayText.noNavigator(VoiceLanguage.EN),
            )
        }
    }

    @Test fun `german agent not configured error shows German overlay without Russian text`() {
        val r = rig(
            diParsData(soc = 72),
            language = VoiceLanguage.DE,
            agentResult = AgentOutcome.Error(AgentErrorCode.NOT_CONFIGURED),
        )
        r.say("hallo")
        awaitTrue {
            r.shown.get() == VoiceOverlayText.refused(
                VoiceLanguage.DE,
                "hallo",
                VoiceOverlayText.agentNotConfigured(VoiceLanguage.DE),
            )
        }
    }

    @Test fun `spanish route home address missing uses localized Casa name without Cyrillic`() {
        val (r, agentTools) = navRig(VoiceLanguage.ES, navigatorInstalled = true)
        coEvery { agentTools.routeHomeWork("home", false) } returns AgentTools.HomeWorkRoute(
            error = "адрес не найден",
            viaPlace = false,
            placeName = "Дом",
            json = """{"error":"адрес не найден"}""",
            addressMissing = true,
        )
        val phrase = "ruta a casa"
        r.say(phrase)
        awaitTrue {
            r.shown.get() == VoiceOverlayText.refused(
                VoiceLanguage.ES,
                phrase,
                VoiceOverlayText.addressNotFound(VoiceLanguage.ES, "Casa"),
            )
        }
        assertFalse(Regex("[\\u0400-\\u04FF]").containsMatchIn(r.shown.get().orEmpty()))
    }

    @Test fun `english relative temp with unknown acTemp records the English journal reason and shows English overlay`() {
        val r = rig(diParsData(acTemp = null), language = VoiceLanguage.EN)
        val entry = r.say("warmer")

        assertEquals(VoiceOverlayText.tempUnknown(VoiceLanguage.EN), entry.reason)
        awaitTrue {
            r.shown.get() == VoiceOverlayText.refused(
                VoiceLanguage.EN,
                "warmer",
                VoiceOverlayText.tempUnknown(VoiceLanguage.EN),
            )
        }
    }
}
