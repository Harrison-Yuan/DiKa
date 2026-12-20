package com.dika.app.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dika.app.data.autoservice.AdbVerdict
import com.dika.app.data.autoservice.AdbVerdictMonitor
import com.dika.app.data.vehicle.HelperBootstrap
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.data.vehicle.NativeAssistant
import com.dika.voice.session.VoiceController
import com.dika.voice.session.VoiceJournal
import com.dika.voice.session.VoiceJournalEntry
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.VoiceState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The ADB channel as the console sees it: the verdict, plus the two reasons it can legitimately be
 * absent. A null verdict alone does not say whether the daemon failed or was never asked yet, and
 * only the first of those is the driver's problem.
 */
data class AdbProbe(
    val verdict: AdbVerdict? = null,
    val checking: Boolean = false,
    val gating: Boolean = false,
)

/** What the framework was asked about. None of it is observable, so all four are re-read together. */
data class LoopProbes(
    val keyInterceptorLive: Boolean = false,
    val overlayGranted: Boolean = false,
    val microphoneGranted: Boolean = false,
    /**
     * Whether the stock assistant really sits disabled on the unit, read from PackageManager rather
     * than from the stored choice: the toggle writes its preference before the daemon applies it, so
     * the preference alone would turn the row green on a car where nothing happened.
     */
    val nativeAssistantOff: Boolean = false,
)

/** Splits the framework queries out of the view model so the console is unit-testable. */
fun interface VoiceLoopProbe {
    fun read(): LoopProbes
}

@Singleton
class AndroidVoiceLoopProbe @Inject constructor(
    @ApplicationContext private val context: Context,
) : VoiceLoopProbe {
    override fun read(): LoopProbes = LoopProbes(
        keyInterceptorLive = keyInterceptorLive(context),
        overlayGranted = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false),
        microphoneGranted = runCatching {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false),
        nativeAssistantOff = runCatching {
            NativeAssistant.matchesSystemState(context.packageManager, disabled = true)
        }.getOrDefault(false),
    )
}

/**
 * The runtime half of the assistant console: the signals that say whether the voice loop is alive
 * right now, as opposed to [SettingsUiState], which is what the driver configured.
 *
 * It duplicates nothing. ADB comes from the same [AdbVerdictMonitor] singleton the settings screens
 * and the status monitor already read, the last round from the [VoiceJournal] singleton, the live
 * state straight off [VoiceController]. The console is a second reader of one source each, which is
 * also why it is a separate view model: SettingsViewModel is the persistence side of the screen and
 * does not own any of these.
 *
 * Three of the inputs are framework queries rather than flows — a key-interceptor binding, an
 * overlay grant and a runtime permission can each flip while the app sits closed (a firmware
 * force-stop, a revoked grant, an ADB restore), so [refresh] re-reads them when the screen resumes.
 */
@HiltViewModel
class AssistantConsoleViewModel @Inject constructor(
    private val adbVerdictMonitor: AdbVerdictMonitor,
    voiceController: VoiceController,
    journal: VoiceJournal,
    private val probe: VoiceLoopProbe,
    private val helperBootstrap: HelperBootstrap,
    private val helperClient: HelperClient,
) : ViewModel() {

    val adbVerdict: StateFlow<AdbVerdict?> = adbVerdictMonitor.verdict
    val adbChecking: StateFlow<Boolean> = adbVerdictMonitor.checking
    val adbGating: StateFlow<Boolean> = adbVerdictMonitor.gating

    /**
     * Each utterance's terminal verdict. [VoiceController] notes that this state flashes the
     * outcome and resets independently of its `listening` flow, which is why the floating widget —
     * the only previous reader of anything here — subscribed to `listening` alone: a widget only
     * cares whether a session is open. The console is the screen that does want the flash, so a
     * driver sees "refused" or "blocked" instead of inferring it from a beep.
     */
    val voiceState: StateFlow<VoiceState> = voiceController.state

    /** The last completed round, which outlives the flashing [voiceState]. */
    val lastRound: StateFlow<VoiceJournalEntry?> = journal.entries
        .map { it.firstOrNull() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    private val _probes = MutableStateFlow(LoopProbes())
    val probes: StateFlow<LoopProbes> = _probes.asStateFlow()

    init {
        refresh()
    }

    /** Re-reads the framework queries: on resume, and after any fix the panel applies. */
    fun refresh() {
        viewModelScope.launch {
            _probes.value = withContext(Dispatchers.IO) { probe.read() }
        }
    }

    fun recheckAdb() = adbVerdictMonitor.recheck("assistant-console")

    /**
     * Re-asserts the accessibility binding through the helper daemon, which is what lets the
     * steering-wheel key reach DiKa at all. The same two calls StatusMonitor makes; it lives here
     * too rather than being reached through that screen's view model because the two screens have
     * separate lifecycles and the console must work without Status having been opened.
     *
     * The framework binds a service asynchronously, so the verdict is re-read twice instead of once.
     */
    fun repairKeyInterceptor() {
        viewModelScope.launch(Dispatchers.IO) {
            if (helperBootstrap.ensureRunning()) helperClient.enableAccessibilityService()
            launch(Dispatchers.Main) {
                delay(REPAIR_POLL_MS)
                refresh()
                delay(REPAIR_POLL_MS)
                refresh()
            }
        }
    }

    /**
     * Folds the runtime signals together with what the driver configured into the ordered verdict.
     * What is missing on disk is asked of [languageNeeds], the same pure function the language page
     * uses, so the two can never disagree about whether the model is there.
     *
     * Every runtime input arrives as a parameter rather than being read off the flows held here: the
     * screen collects them, so a change to any one of them recomposes the panel. Reading
     * [StateFlow.value] inside would compute a stale verdict the moment the service came up.
     */
    fun readinessOf(
        state: SettingsUiState,
        serviceRunning: Boolean,
        adb: AdbProbe,
        keyInterceptorLive: Boolean,
        probes: LoopProbes,
    ): VoiceReadiness {
        val language = VoiceLanguage.fromCode(state.voiceLanguage)
        val needs = languageNeeds(
            language = language,
            openRouterKeySet = state.openRouterApiKey.isNotBlank(),
            asrReady = state.asrReady,
            vadReady = state.vadReady,
            ttsSource = state.ttsSource,
            ttsVoice = state.ttsVoice,
            ttsReady = state.ttsReadyVoices,
        )
        return voiceReadiness(
            ReadinessInput(
                serviceRunning = serviceRunning,
                adbVerdict = adb.verdict,
                adbChecking = adb.checking,
                adbGating = adb.gating,
                keyInterceptorLive = keyInterceptorLive,
                microphoneGranted = probes.microphoneGranted,
                overlayGranted = probes.overlayGranted,
                nativeAssistantOff = probes.nativeAssistantOff,
                recognitionModelMissing = LanguageNeed.RECOGNITION_MODEL in needs,
                speechDetectorMissing = LanguageNeed.SPEECH_DETECTOR in needs,
                ttsVoiceMissing = LanguageNeed.VOICE in needs,
                agentConnConfigured = state.agentConnConfigured,
            ),
        )
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L

        /** How long to wait before re-reading the verdict after a repair: the framework binds the
         *  accessibility service asynchronously, so an immediate read still shows the old state. */
        const val REPAIR_POLL_MS = 700L
    }
}
