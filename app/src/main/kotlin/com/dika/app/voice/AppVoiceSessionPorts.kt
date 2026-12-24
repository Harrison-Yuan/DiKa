package com.dika.app.voice

import android.content.Context
import com.dika.app.R
import com.dika.app.agent.AgentTools
import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.data.automation.VoiceFireResult
import com.dika.app.data.local.entity.ActionDef
import com.dika.app.data.remote.DiParsData
import com.dika.app.diagnostics.BootScribe
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.ui.overlay.ListeningOverlay
import com.dika.app.util.AppStrings
import com.dika.app.util.appLocalizedContext
import com.dika.voice.agent.AgentIdentity
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.VoiceSettingsRepository
import com.dika.voice.nlu.VehicleReadings
import com.dika.voice.session.SessionAction
import com.dika.voice.session.SessionAssets
import com.dika.voice.session.SessionAutomation
import com.dika.voice.session.SessionAutomationMatch
import com.dika.voice.session.SessionCommandResult
import com.dika.voice.session.SessionCommands
import com.dika.voice.session.SessionFireResult
import com.dika.voice.session.SessionGate
import com.dika.voice.session.SessionNavigation
import com.dika.voice.session.SessionOverlay
import com.dika.voice.session.SessionRouteResult
import com.dika.voice.session.SessionStrings
import com.dika.voice.session.SessionText
import com.dika.voice.session.SessionTtsPolicy
import com.dika.voice.session.VoiceSessionTelemetry
import com.dika.voice.session.VoiceTraceArea
import com.dika.voice.tts.online.TtsRouter
import com.dika.voice.tts.online.effectiveTtsSource
import dagger.Lazy
import kotlin.coroutines.CoroutineContext

/** Bridges the app's [VoiceGate] and localized block reasons into the session port. */
class AppSessionGate(
    private val gate: VoiceGate,
    private val context: Context,
) : SessionGate {
    override fun voiceEnabled(): Boolean = gate.isEnabled()
    override fun ttsEnabled(): Boolean = gate.ttsEnabled()
    override fun closeAfterCommand(): Boolean = gate.closeAfterCommand()
    override fun snapshotAgeMs(): Long? = gate.snapshotAgeMs()
    override fun rangeKm(): Double? = gate.rangeKm()
    override fun readings(): VehicleReadings? = gate.vehicleSnapshot()?.toVehicleReadings()
    override fun hasVehicleSnapshot(): Boolean = gate.vehicleSnapshot() != null
    override fun speedUnknownReason(): String = ActionDispatcher.BlockReason.SpeedUnknown.toText(context)
    override fun parkRequiredReason(): String =
        context.appLocalizedContext().getString(R.string.voice_block_park_required)
    override fun wakeSuppressed(): Boolean = BootScribe.voiceSkipped(context)
}

private fun DiParsData.toVehicleReadings(): VehicleReadings =
    VehicleReadings(exteriorTemp, insideTemp, soc, acTemp)

/** TTS source policy over the current voice settings. */
class AppSessionTtsPolicy(private val voiceSettings: VoiceSettingsRepository) : SessionTtsPolicy {
    override fun offlineTts(identity: AgentIdentity): Boolean = runCatching {
        val config = voiceSettings.read()
        effectiveTtsSource(config.onlineVoiceSource, identity.gender, identity.language) == TtsRouter.OFFLINE
    }.getOrDefault(true)
}

/** Maps session text keys to the app-language resources. */
class AppSessionStrings(private val strings: AppStrings) : SessionStrings {
    override fun get(text: SessionText): String = when (text) {
        SessionText.MODEL_MISSING -> strings.get(R.string.voice_error_model_missing)
        SessionText.THINKING -> strings.get(R.string.voice_thinking)
        SessionText.LISTENING -> strings.get(R.string.voice_listening)
        SessionText.JOURNAL_NO_SEGMENT -> strings.get(R.string.voice_journal_reason_no_segment)
        SessionText.JOURNAL_ECHO -> strings.get(R.string.voice_journal_reason_echo)
    }
}

/** Orb/pill callbacks over [ListeningOverlay]. */
class AppSessionOverlay(private val context: Context) : SessionOverlay {
    override suspend fun show(text: String) = ListeningOverlay.show(context, text)
    override fun update(text: String) = ListeningOverlay.update(text)
    override fun hide() = ListeningOverlay.hide()
    override fun showHeard(text: String) = ListeningOverlay.showHeard(text)
    override fun showAnswer(text: String) = ListeningOverlay.showAnswer(text)
    override fun clearDialog() = ListeningOverlay.clearDialog()
}

/** Trace sink over the app trace journal. */
object AppSessionTelemetry : VoiceSessionTelemetry {
    @Suppress("SpreadOperator") // bridge list-typed payload into the trace journal's vararg API
    override fun event(
        area: VoiceTraceArea,
        what: String,
        fields: List<Pair<String, Any?>>,
        by: Long?,
    ): Long = Trace.event(
        if (area == VoiceTraceArea.USER) TraceArea.USER else TraceArea.VOICE,
        what,
        *fields.toTypedArray(),
        by = by,
    )

    override fun causedBy(id: Long): CoroutineContext = Trace.causedBy(id)
}

/** Dispatches session actions through the vehicle [ActionDispatcher]. */
class AppSessionCommands(
    private val dispatcher: ActionDispatcher,
    private val gate: VoiceGate,
) : SessionCommands {
    override suspend fun dispatch(action: SessionAction): SessionCommandResult {
        val result = dispatcher.dispatch(
            ActionDef(
                command = action.command,
                displayName = action.displayName,
                kind = action.kind,
                payload = action.payload,
            ),
            data = gate.vehicleSnapshot(),
        )
        return SessionCommandResult(result.success, result.reason)
    }

    override fun isWindowOpenCommand(command: String): Boolean = ActionDispatcher.isWindowOpenCommand(command)
    override fun isSunroofOpenCommand(command: String): Boolean = ActionDispatcher.isSunroofOpenCommand(command)
    override fun label(commands: List<String>): String = VoiceCommandLabels.of(commands)
}

/** Matches and fires user voice automations. */
class AppSessionAutomation(
    private val resolver: VoiceAutomationResolver,
    private val engine: AutomationEngine,
    private val gate: VoiceGate,
) : SessionAutomation {
    override suspend fun match(transcript: String): SessionAutomationMatch? =
        resolver.match(transcript)?.let { SessionAutomationMatch(it.ruleId, it.ruleName) }

    override suspend fun fire(ruleId: Long): SessionFireResult =
        when (engine.fireVoiceRule(ruleId, gate.vehicleSnapshot())) {
            VoiceFireResult.Fired -> SessionFireResult.FIRED
            VoiceFireResult.Confirming -> SessionFireResult.CONFIRMING
            VoiceFireResult.ParkRequired -> SessionFireResult.PARK_REQUIRED
            VoiceFireResult.SpeedUnknown -> SessionFireResult.SPEED_UNKNOWN
            VoiceFireResult.NotFound -> SessionFireResult.NOT_FOUND
        }
}

/** Home/Work routing and navigator discovery over the agent's navigation tools. */
class AppSessionNavigation(
    private val tools: Lazy<AgentTools>,
    private val context: Context,
) : SessionNavigation {
    override suspend fun routeHomeWork(shortcut: String, go: Boolean): SessionRouteResult {
        val route = tools.get().routeHomeWork(shortcut, go)
        return SessionRouteResult(
            placeName = route.placeName,
            viaPlace = route.viaPlace,
            addressMissing = route.addressMissing,
            error = route.error,
        )
    }

    override fun navigatorPackages(): List<String> = tools.get().chosenNavigatorPackages()

    override fun hasLaunchEntry(packageName: String): Boolean =
        context.packageManager.getLaunchIntentForPackage(packageName) != null
}

/** Model-archive and voice-sample side effects on session start / degraded start. */
class AppSessionAssets(
    private val downloads: Lazy<VoiceModelDownloads>,
    private val samples: Lazy<VoiceSamples>,
    /** Whether the car is on Wi-Fi, asked at the moment a download would start. A driver who presses
     *  the key with no model on board is exactly who gets provisioned — and on a car whose only link
     *  is cellular, that transfer comes out of his own data plan. */
    private val onWifi: () -> Boolean,
) : SessionAssets {
    /**
     * Same gate as the recognition model: an outdated archive is re-fetched without the owner asking,
     * and a voice archive is tens of megabytes. Skipping it costs nothing — the old archive keeps
     * speaking, and the next session on Wi-Fi does the update.
     */
    override fun updateOutdatedTts() {
        if (onWifi()) downloads.get().updateOutdatedTts()
    }

    override fun stopSamples() = samples.get().stop()
    override fun autoProvision(language: VoiceLanguage) =
        downloads.get().autoProvision(language, wifiAvailable = onWifi())
}
