package com.dika.app.voice

import android.content.Context
import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.util.AppStrings
import com.dika.voice.agent.AgentIdentity
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.input.AudioCapture
import com.dika.voice.input.AutoVoiceDuck
import com.dika.voice.input.MediaDuck
import com.dika.voice.input.SelfEchoFilter
import com.dika.voice.session.SessionAssets
import com.dika.voice.session.SessionNavigation
import com.dika.voice.session.SessionOverlay
import com.dika.voice.session.VoiceSessionTelemetry
import com.dika.voice.session.VoiceController
import com.dika.voice.session.VoiceJournal
import com.dika.voice.tts.TtsEngine

/**
 * Test factory mirroring the pre-module VoiceController signature: wraps the app-layer mocks the
 * existing controller tests already build into the same session ports production DI uses.
 */
@Suppress("LongParameterList")
fun testVoiceController(
    audioCapture: AudioCapture,
    mediaDuck: MediaDuck,
    dispatcher: ActionDispatcher,
    earcon: VoiceEarcon,
    gate: VoiceGate,
    automationEngine: AutomationEngine,
    automationResolver: VoiceAutomationResolver,
    agentOrchestrator: AgentOrchestrator,
    context: Context,
    ttsEngine: TtsEngine,
    journal: VoiceJournal,
    continuousAsr: ContinuousAsr,
    agentIdentity: () -> AgentIdentity,
    appStrings: AppStrings,
    echoFilter: SelfEchoFilter = SelfEchoFilter(),
    autoVoiceDuck: AutoVoiceDuck = AutoVoiceDuck.OFF,
    navigation: SessionNavigation = SessionNavigation.NONE,
    assets: SessionAssets = SessionAssets.NONE,
    telemetry: VoiceSessionTelemetry = AppSessionTelemetry,
): VoiceController = VoiceController(
    audioCapture = audioCapture,
    mediaDuck = mediaDuck,
    commands = AppSessionCommands(dispatcher, gate),
    earcon = earcon,
    gate = AppSessionGate(gate, context),
    automation = AppSessionAutomation(automationResolver, automationEngine, gate),
    agentOrchestrator = agentOrchestrator,
    ttsEngine = ttsEngine,
    journal = journal,
    continuousAsr = continuousAsr,
    agentIdentity = agentIdentity,
    overlay = SessionOverlay.NONE,
    strings = AppSessionStrings(appStrings),
    navigation = navigation,
    assets = assets,
    telemetry = telemetry,
    echoFilter = echoFilter,
    autoVoiceDuck = autoVoiceDuck,
)
