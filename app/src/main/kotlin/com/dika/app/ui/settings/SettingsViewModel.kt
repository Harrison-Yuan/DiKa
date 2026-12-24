package com.dika.app.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.Intent
import android.util.Log
import android.os.SystemClock
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.core.AgentOutcome
import com.dika.voice.core.VoiceOverlayText
import com.dika.app.agent.CheckStatus
import com.dika.app.agent.LlmConnectionCheck
import com.dika.app.agent.LlmConnectionResolver
import com.dika.app.cluster.ClusterEntryPoint
import com.dika.app.data.backup.AutoBackupPeriod
import com.dika.app.data.backup.AutoBackupRunner
import com.dika.app.data.backup.AutoBackupScheduler
import com.dika.app.data.backup.BackupPart
import com.dika.app.data.charging.ChargeConnector
import com.dika.app.data.backup.BackupManager
import com.dika.app.data.setup.AndroidSetupPresetRuntime
import com.dika.app.data.setup.SetupPresetApplier
import com.dika.app.data.setup.SetupPresetCodec
import com.dika.app.data.setup.SetupPresetFiles
import com.dika.app.data.setup.SetupPresetParseResult
import com.dika.app.data.setup.SetupPreview
import com.dika.app.data.local.HistoryImporter
import com.dika.app.data.local.LocalePreferences
import com.dika.app.diagnostics.LogRecorder
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.diagnostics.LogUploadResult
import com.dika.app.diagnostics.LogUploader
import com.dika.app.diagnostics.UsbStorageExporter
import com.dika.app.BuildConfig
import com.dika.app.Region
import com.dika.app.data.push.fidRecorderEnabled
import com.dika.app.helper.push.FID_REC_NO_ERROR
import com.dika.app.data.remote.InsightsManager
import com.dika.voice.agent.LlmHttpException
import com.dika.app.data.remote.OpenRouterClient
import com.dika.app.data.remote.OpenRouterModel
import com.dika.app.data.local.dao.TariffPeriodDao
import com.dika.app.data.local.entity.PlaceEntity
import com.dika.app.data.local.entity.RuleEntity
import com.dika.app.data.local.entity.TariffPeriodEntity
import com.dika.app.domain.cost.CostCalculator
import com.dika.app.domain.cost.MeasuredLosses
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.service.UpdateChecker
import com.dika.app.util.applyAppLanguage
import com.dika.app.util.AppStrings
import com.dika.app.util.appLocalizedContext
import com.dika.app.R
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.dika.app.data.vehicle.DumpFidsResult
import com.dika.app.data.vehicle.NativeAssistant
import com.dika.app.data.vehicle.SeatChannel
import com.dika.app.data.vehicle.SeatChannelStore
import com.dika.app.service.BootReceiver
import com.dika.voice.input.DEFAULT_VOICE_KEYCODE
import com.dika.voice.input.voiceCompanionsToCsv
import com.dika.voice.agent.AgentPersona
import com.dika.voice.asr.AsrModelSpec

import com.dika.voice.tts.TtsEngine
import com.dika.voice.tts.TtsModelManager
import com.dika.voice.tts.TtsVoice
import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.tts.effectiveLanguage
import com.dika.voice.core.VoiceGender
import com.dika.voice.core.VoiceSettingsKeys
import com.dika.voice.core.VoiceConfig
import com.dika.voice.core.VoiceSettingsRepository
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.core.VoiceLanguage
import com.dika.app.voice.VoiceModelDownloads
import com.dika.app.voice.VoiceSamples
import com.dika.voice.input.KwsAssets
import com.dika.voice.input.WakeCompile
import com.dika.voice.input.WakeLexicon
import com.dika.voice.input.WakePhraseCompiler
import com.dika.voice.input.WakePhraseError
import com.dika.voice.input.WakeWords
import com.dika.voice.tts.online.AndroidSystemTts
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import com.dika.voice.agent.DriverMemory
import com.dika.voice.agent.DayMemory

/**
 * UI state for the Settings screen.
 * Contains current setting values and export operation status.
 */
/** Numbers behind a refused model download, in MB, ready for the error string. */
/** A finished manual save (#238): the file in Download. */
data class SavedBackup(val file: File)

/** A backup picked for restore and the parts its manifest lists (#238). */
data class RestoreChoice(val file: File, val parts: Set<BackupPart>)

data class SpaceShortfall(val requiredMb: Long, val availableMb: Long) {
    companion object {
        private const val BYTES_PER_MB = 1024L * 1024L

        /** Maps the manager's storage failure onto UI numbers; any other failure (network,
         *  corrupt archive) is not a shortfall and yields null, so the generic error shows. */
        fun from(error: Throwable?): SpaceShortfall? =
            (error as? AsrModelManager.InsufficientStorageException)?.let {
                SpaceShortfall(it.requiredBytes / BYTES_PER_MB, it.availableBytes / BYTES_PER_MB)
            }
    }
}

data class SettingsUiState(
    val batteryCapacity: String = SettingsRepository.DEFAULT_BATTERY_CAPACITY,
    val units: String = SettingsRepository.DEFAULT_UNITS,
    val pressureUnit: String = SettingsRepository.DEFAULT_PRESSURE_UNIT,
    val currency: String = SettingsRepository.DEFAULT_CURRENCY,
    // Taken from the list rather than written again, so the symbol shown before the first load cannot
    // drift from the currency the loader resolves DEFAULT_CURRENCY to.
    val currencySymbol: String = SettingsRepository.CURRENCIES.first().symbol,
    val chargeConnector: ChargeConnector = ChargeConnector.GBT,
    val appVersion: String = "0.0.0",
    val updateDialogState: UpdateState = UpdateState.Idle,
    val showUpdateDialog: Boolean = false,
    val logSaveStatus: String? = null,
    val isRecordingLogs: Boolean = false,
    /** File of the last finished log recording; null = none since the app started. */
    val lastLogPath: String? = null,
    /** A USB export is in progress; disables the button so two copies never overlap. */
    val usbExportBusy: Boolean = false,
    /** Outcome of the last "export to USB" press, shown as a hint under the row; null before it ran. */
    val usbExportStatus: String? = null,
    /** A log upload to debug.cosvast.com is in flight. */
    val logUploading: Boolean = false,
    /** Status line of the last upload (working, uploaded URL, failure); null before it ran. */
    val logUploadStatus: String? = null,
    // There is deliberately no auto-upload toggle in the UI any more: diagnostics are anomaly-only, so
    // a working car sends nothing and there is nothing for the owner to switch on. The stored
    // `log_upload_auto` key stays the authority (default on) for a unit that opted out in an earlier
    // version, which must not be silently re-enabled -- see DiagnosticsConsent.
    /** Engineering rows (fid recorder/dump, window method, journal, debug) show on -test/debug only. */
    val engineeringToolsVisible: Boolean = fidRecorderEnabled(BuildConfig.VERSION_NAME, BuildConfig.DEBUG),
    val fidRecorderRunning: Boolean = false,
    /** Path of the file the current or last run wrote, with its size; null before the first run. */
    val fidRecorderFile: String? = null,
    /** Why the last start registered nothing (no file, daemon unreachable); null when it ran. */
    val fidRecorderError: String? = null,
    val consumptionGood: String = SettingsRepository.DEFAULT_CONSUMPTION_GOOD,
    val consumptionBad: String = SettingsRepository.DEFAULT_CONSUMPTION_BAD,
    val rangeCalcMethod: String = SettingsRepository.DEFAULT_RANGE_CALC_METHOD,
    val manualRangeTable: List<SettingsRepository.ManualRangePoint> = SettingsRepository.defaultManualRangeTable(),
    val showManualRangeTableDialog: Boolean = false,
    val lastBootInfo: String? = null,
    val openRouterApiKey: String = "",
    val openRouterModel: String = "",
    val openRouterModelName: String = "",
    val showModelPicker: Boolean = false,
    val availableModels: List<OpenRouterModel> = emptyList(),
    val modelsLoading: Boolean = false,
    /** Newest period first — the order the «Тарифы и периоды» dialog lists them in. */
    val tariffPeriods: List<TariffPeriodEntity> = emptyList(),
    val tariffRecalcStatus: String? = null,
    /** Why the last period could not be saved; shown in the dialog, cleared on the next try. */
    val tariffPeriodError: String? = null,
    /** Losses derived from the meter readings the driver typed in; null until one exists. */
    val measuredLosses: MeasuredLosses? = null,
    val autoCheckUpdates: Boolean = true,
    val webhookEnabled: Boolean = false,
    val webhookUrl: String = "",
    val webhookSecret: String = "",
    val webhookSendLocation: Boolean = false,
    val webhookSaveStatus: String? = null,
    /** Status of the last config backup/restore operation. Red if starts with error prefix. */
    val configStatus: String? = null,
    /** Backups offered by the restore picker, newest first. Null = picker closed. */
    val restoreCandidates: List<File>? = null,
    /** Non-null = the «Что восстановить» dialog is open. */
    val restoreChoice: RestoreChoice? = null,
    /** A restore runs: save and restore stay disabled until it ends (the app restarts on success). */
    val restoreInProgress: Boolean = false,
    /** Result of the last manual save; non-null = the «Поделиться» dialog is open. */
    val savedBackup: SavedBackup? = null,
    /** Parts the manual save offers checked: the last choice (#238). */
    val manualBackupParts: Set<BackupPart> = BackupPart.DEFAULT,
    // Setup presets (dika_setup_*.json)
    val presetStatus: String? = null,
    val presetInProgress: Boolean = false,
    val savedPresetFile: File? = null,
    val presetCandidates: List<File>? = null,
    val presetPickError: String? = null,
    val presetPreview: SetupPreview? = null,
    val presetApplyEpoch: Int = 0,
    // Automatic backup (#237)
    val autoBackupPeriod: AutoBackupPeriod = AutoBackupPeriod.OFF,
    val autoBackupParts: Set<BackupPart> = BackupPart.DEFAULT,
    /** 0 = never ran. */
    val autoBackupLastTs: Long = 0L,
    val autoBackupLastResult: String = "",
    /** Status of the last fid-catalog dump. Null = idle. Red if starts with error prefix. */
    val fidDumpStatus: String? = null,
    // Voice settings
    val voiceEnabled: Boolean = false,
    val voiceKeycode: Int = 0,
    val closeAfterCommand: Boolean = false,
    // TTS settings (offline synthesis of agent replies)
    val ttsEnabled: Boolean = false,
    val ttsVoice: String = TtsModelManager.DEFAULT_VOICE_ID,
    /** Voice ids whose model is on disk. Voices sharing a modelDirId (the two aishell3 speakers) are
     *  always both present or both absent, since they share the download. */
    val ttsReadyVoices: Set<String> = emptySet(),
    /** voiceId -> 0..100 while downloading; absent = idle. Independent per voice. */
    val ttsDownloadProgress: Map<String, Int> = emptyMap(),
    val ttsDownloadFailed: Set<String> = emptySet(),
    /** 导入的 MultiTTS 厂商引擎音色（vcstts 等）。 */
    val vendorVoices: List<com.dika.voice.tts.pack.VendorVoicePack> = emptyList(),
    val vendorImporting: Boolean = false,
    val vendorImportError: String? = null,
    val vendorPreviewingId: String? = null,
    val vendorPreviewError: String? = null,
    val ttsRate: Float = 1.0f,
    val ttsLiveliness: Int = VoiceSettingsKeys.DEFAULT_LIVELINESS,
    // Online TTS source: "offline", "minimax", "edge" or "system"
    val ttsSource: String = VoiceSettingsKeys.DEFAULT_TTS_SOURCE,
    /** True when the head unit has an Android TTS engine the "system voice" source can bind. */
    val systemTtsAvailable: Boolean = true,
    /** Never expose the raw MiniMax key in state -- only whether one is saved. */
    val minimaxKeySet: Boolean = false,
    // GigaAM ASR and shared silero VAD download state
    val vadReady: Boolean = false,
    val vadDownloadProgress: Int = -1,
    val vadDownloadFailed: Boolean = false,
    val asrReady: Set<String> = emptySet(),
    val asrDownloadProgress: Map<String, Int> = emptyMap(),
    val asrDownloadPhase: Map<String, AsrModelManager.Phase> = emptyMap(),
    val asrDownloadFailed: Set<String> = emptySet(),
    val asrSpaceShortfall: Map<String, SpaceShortfall> = emptyMap(),
    /** When true, the native BYD voice assistant is disabled (pm disable-user). */
    val disableNativeAssistant: Boolean = false,
    /** The warning shown before [disableNativeAssistant] is switched on. */
    val showDisableNativeAssistantDialog: Boolean = false,
    /** Set when the helper daemon did not apply the choice in [disableNativeAssistant]; null when it did. */
    val nativeAssistantError: String? = null,
    /** The wake word listens while DiKa runs; on until the owner turns it off. */
    val wakeWordEnabled: Boolean = VoiceSettingsKeys.DEFAULT_WAKE_WORD_ENABLED,
    /** [com.dika.voice.input.WakeWords] id, "" meaning the default phrase. */
    val wakeWordId: String = "",
    /** Wakes reported on this car, so "is it misfiring?" has an answer. */
    val wakeWordHits: Int = 0,
    /** True when the KWS model is in the build; without it the switch has nothing to run. */
    val wakeWordModelReady: Boolean = false,
    /** 唤醒词跟随助手名字：改名即改唤醒词。 */
    val wakeWordFollowsName: Boolean = VoiceSettingsKeys.DEFAULT_WAKE_WORD_FOLLOW_NAME,
    /** 当前真正生效的唤醒词（名字拼不出来时是回退的预设词）。 */
    val wakePhrase: String = "",
    /** 名字没能变成唤醒词的原因；null 表示正在用名字，或跟随已关掉。 */
    val wakePhraseIssue: WakePhraseError? = null,
    /** [wakePhraseIssue] 为 UNSPELLABLE 时，名字里拼不出来的那几处。 */
    val wakePhraseUnknown: List<String> = emptyList(),
    // Voice agent (Phase 1, hidden)
    val modelTestResult: String? = null,
    val modelTestRunning: Boolean = false,
    // Agent identity: display/wake name + persona (spoken-reply style) + gender ("m"/"f") + voice language
    val agentName: String = "",
    val agentPersona: String = AgentPersona.NAVIGATOR.id,
    val seasonalPersonasUnlocked: Boolean = false,
    val agentGender: String = "m",
    val voiceLanguage: String = VoiceLanguage.DEFAULT.code,
    /** Long-term facts the agent remembered about the driver (DriverMemory). */
    val agentMemoryFacts: List<String> = emptyList(),
    val agentMemorySlots: Map<com.dika.voice.agent.DriverMemory.Slot, String> = emptyMap(),
    val agentMemoryEntries: List<com.dika.voice.agent.DriverMemory.FactEntry> = emptyList(),
    // LLM connections (OpenRouter / custom)
    val customName: String = "",
    val customBaseUrl: String = "",
    val customApiKey: String = "",
    val customModel: String = "",
    /** Raw JSON merged into every request to the custom connection (#167); blank = nothing extra. */
    val customExtraJson: String = "",
    val primaryConn: String = "openrouter",
    val fallbackConn: String = "",
    val connTestRunning: String? = null,
    val connTestResults: Map<String, String> = emptyMap(),
    val connChecks: Map<String, CheckStatus> = emptyMap(),
    // Wave O T11: custom connection model list
    val customModelList: List<String> = emptyList(),
    val customModelsError: String? = null,
    val showCustomModelPicker: Boolean = false,
    val customModelsLoading: Boolean = false,
) {
    val openRouterConfigured: Boolean get() = openRouterApiKey.isNotBlank() && openRouterModel.isNotBlank()
    val customConfigured: Boolean get() =
        customBaseUrl.isNotBlank() && customApiKey.isNotBlank() && customModel.isNotBlank()
    val agentConnConfigured: Boolean get() = when (primaryConn.ifBlank { LlmConnectionResolver.ID_OPENROUTER }) {
        LlmConnectionResolver.ID_CUSTOM -> customConfigured
        else -> openRouterConfigured
    }
    /** A finished log recording can be shared through the system share sheet (#380). */
    val canShareLog: Boolean get() = lastLogPath != null && !isRecordingLogs
}

/**
 * What a typed agent name means for the wake word, computed without any strings so the page can render
 * it in the driver's language. [phrase] is what actually wakes DiKa right now; [issue] explains why that
 * is not the name when it is not.
 */
internal data class WakePhrasePreview(
    val follows: Boolean,
    val phrase: String,
    val issue: WakePhraseError?,
    val unknown: List<String>,
)

internal fun SettingsUiState.withWakePreview(preview: WakePhrasePreview): SettingsUiState = copy(
    wakePhrase = preview.phrase,
    wakePhraseIssue = preview.issue,
    wakePhraseUnknown = preview.unknown,
)

@HiltViewModel
class SettingsViewModel @Inject @Suppress("LongParameterList") constructor( // Hilt-injected dependencies
    @ApplicationContext private val appContext: Context,
    private val settingsRepository: SettingsRepository,
    private val updateChecker: UpdateChecker,
    private val historyImporter: HistoryImporter,
    private val insightsManager: InsightsManager,
    private val localePreferences: LocalePreferences,
    private val backupManager: BackupManager,
    private val voiceModelDownloads: VoiceModelDownloads,
    private val continuousAsr: ContinuousAsr,
    private val ttsEngine: TtsEngine,
    private val voiceSamples: VoiceSamples,
    private val seatChannelStore: SeatChannelStore,
    private val helperClient: com.dika.app.data.vehicle.HelperClient,
    private val helperBootstrap: com.dika.app.data.vehicle.HelperBootstrap,
    private val agentOrchestrator: AgentOrchestrator,
    private val llmConnectionResolver: LlmConnectionResolver,
    private val openRouterClient: OpenRouterClient,
    private val energyDataDeadDetector: com.dika.app.data.local.EnergyDataDeadDetector,
    private val logRecorder: LogRecorder,
    private val logUploader: LogUploader,
    private val dumpWriter: DiagnosticDumpWriter,
    private val splitPreferences: com.dika.app.split.SplitPreferences,
    private val driverMemory: com.dika.voice.agent.DriverMemory,
    private val dayMemory: com.dika.voice.agent.DayMemory,
    private val ruleDao: com.dika.app.data.local.dao.RuleDao,
    private val tariffPeriodDao: TariffPeriodDao,
    private val costCalculator: CostCalculator,
    private val adbVerdictMonitor: com.dika.app.data.autoservice.AdbVerdictMonitor,
    private val autoBackupScheduler: AutoBackupScheduler,
    private val appStrings: AppStrings,
    private val vehicleKindMonitor: com.dika.app.data.nativestack.VehicleKindMonitor,
    private val llmConnectionCheck: LlmConnectionCheck,
    // 549: the method-level window channel switch (null in tests that build the model by hand).
    private val windowChannelStore: com.dika.app.data.vehicle.WindowChannelStore? = null,
    private val windowMethod: com.dika.app.data.vehicle.WindowMethodChannel? = null,
    private val carProfile: com.dika.app.car.AppCarProfileSource,
    private val voiceSettings: VoiceSettingsRepository,
    /** The generated name → token tables, so this page can show what a typed name wakes on. */
    private val wakeLexicon: WakeLexicon,
    /** MultiTTS 厂商引擎语音包（导入/试听）；测试构造时可省略。 */
    private val vendorVoiceManager: com.dika.app.tts.vendor.VendorVoiceManager? = null,
) : ViewModel() {

    /** Per-vehicle opt-in for the method-level side window channel; the hint line reports the probe. */
    private val _windowMethodOn = MutableStateFlow(
        windowMethod?.enabled() ?: (windowChannelStore?.methodChannelEnabled() == true),
    )
    val windowMethodOn: StateFlow<Boolean> = _windowMethodOn.asStateFlow()

    /** True when a car profile block selects the method channel; the switch then reflects config. */
    private val _windowMethodFromProfile = MutableStateFlow(windowMethod?.enabledByProfile() == true)
    val windowMethodFromProfile: StateFlow<Boolean> = _windowMethodFromProfile.asStateFlow()

    fun setWindowMethod(on: Boolean) {
        if (windowMethod?.enabledByProfile() == true) {
            Log.i(TAG, "window method channel: selected by car profile; switch ignored on=$on")
            _windowMethodOn.value = true
            return
        }
        windowChannelStore?.setMethodChannelEnabled(on)
        _windowMethodOn.value = on
        Log.i(TAG, "window method channel: switched on=$on; ${windowMethod?.statusLine() ?: "channel absent"}")
    }

    /** Localized state line under the switch; raw probe telemetry stays in the diagnostic dump. */
    fun windowMethodStatus(): String {
        val channel = windowMethod
        return when {
            channel == null -> appStrings.get(R.string.settings_window_method_status_absent)
            !channel.enabled() -> appStrings.get(R.string.settings_window_method_status_off)
            channel.status == "unprobed" -> appStrings.get(R.string.settings_window_method_status_unprobed)
            channel.status == "probe: daemon absent" ->
                appStrings.get(R.string.settings_window_method_status_no_daemon)
            else -> appStrings.get(R.string.settings_window_method_status_ready)
        }
    }

    /** ADB control-channel verdict for the line under the ADB-restore toggle. */
    val adbVerdict: StateFlow<com.dika.app.data.autoservice.AdbVerdict?> = adbVerdictMonitor.verdict
    val adbChecking: StateFlow<Boolean> = adbVerdictMonitor.checking

    /** Car type: the price-per-litre field shows only on a confirmed hybrid. */
    val vehicleKind: StateFlow<com.dika.app.data.nativestack.VehicleKind> = vehicleKindMonitor.kind

    fun recheckAdb() = adbVerdictMonitor.recheck("settings")

    fun enableAdbRestore() = adbVerdictMonitor.enableRestoreAndRecheck()

    fun isTimezoneLockOn(): Boolean = com.dika.app.data.settings.TimezoneLockPrefs(appContext).enabled

    /** Time zone lock (#379) switched in Settings; true when the helper confirmed the write. */
    suspend fun setTimezoneLock(on: Boolean): Boolean = withContext(Dispatchers.IO) {
        val helperUp = helperBootstrap.ensureRunning()
        Log.i(TAG, "timezone lock: switch on=$on helper=$helperUp")
        if (!helperUp) return@withContext false
        val lock = com.dika.app.data.settings.TimezoneLock.create(appContext, helperClient)
        if (on) lock.enable() else lock.disable()
    }

    private val _appLanguage = MutableStateFlow(localePreferences.uiLanguage())
    val appLanguage: StateFlow<String> = _appLanguage.asStateFlow()

    private val _fontScale = MutableStateFlow(localePreferences.getFontScale())
    val fontScale: StateFlow<Float> = _fontScale.asStateFlow()

    /** MainActivity listens to the same prefs file and re-provides the density on change. */
    fun setFontScale(scale: Float) {
        localePreferences.setFontScale(scale)
        _fontScale.value = scale
    }

    fun setAppLanguage(lang: String) {
        applyAppLanguage(appContext, localePreferences, lang)
        _appLanguage.value = lang
        // Auto-select CNY when switching to Chinese
        if (lang == "zh") {
            saveCurrency("CNY")
        }
    }

    /** Forget the remembered seat write-channel; next seat command re-probes primary→fallback. */
    fun resetSeatChannel() = seatChannelStore.setWinner(SeatChannel.UNKNOWN)

    /** Forget the dead-energydata verdict; the next drives re-detect the trip source (#63).
     *  The import watermark goes too, so the next sync re-reads energydata from the start (#348). */
    fun resetTripSourceDetection() {
        energyDataDeadDetector.reset()
        viewModelScope.launch { historyImporter.resetImportWatermark() }
    }

    private val _uiState = MutableStateFlow(SettingsUiState(
        appVersion = getVersion(),
        autoCheckUpdates = UpdateChecker.isAutoCheckEnabled(appContext)
    ))
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    // Tracks the in-flight update download so "Close" can cancel it (issue #23).
    private var downloadJob: Job? = null

    private fun getVersion(): String = try {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "?"
    } catch (_: Exception) { "?" }

    init {
        loadSettings()
        observeVoiceModelDownloads()
        observeAutoBackup()
        loadTariffPeriods()
        observeLogRecorder()
        observeLogUploader()
        refreshFidRecorder()
        observeWindowMethodProfile()
        observeVendorVoices()
    }

    private fun observeVendorVoices() {
        val manager = vendorVoiceManager ?: return
        viewModelScope.launch {
            manager.state.collect { vendor ->
                _uiState.update {
                    it.copy(
                        vendorVoices = vendor.voices,
                        vendorImporting = vendor.importing,
                        vendorImportError = vendor.importError,
                    )
                }
            }
        }
        viewModelScope.launch {
            manager.preview.collect { preview ->
                _uiState.update {
                    it.copy(
                        vendorPreviewingId = preview.previewingId,
                        vendorPreviewError = preview.previewError,
                    )
                }
            }
        }
    }

    /**
     * Keeps the window method switch in step with the car profile: a block that selects
     * METHOD_AREA turns the channel on when the identity resolves (autoType/powertrain arrive
     * after this ViewModel may already exist) and the settings row shows it as config-driven.
     */
    private fun observeWindowMethodProfile() {
        viewModelScope.launch {
            carProfile.updates.collect {
                val byProfile = windowMethod?.enabledByProfile() == true
                _windowMethodFromProfile.value = byProfile
                _windowMethodOn.value = byProfile || windowChannelStore?.methodChannelEnabled() == true
            }
        }
    }

    /** Mirrors the app-wide model download state so progress survives closing Settings. */
    private fun observeVoiceModelDownloads() {
        viewModelScope.launch {
            voiceModelDownloads.state.collect { downloads ->
                _uiState.update {
                    it.copy(
                        ttsReadyVoices = downloads.ttsReady,
                        ttsDownloadProgress = downloads.ttsProgress,
                        ttsDownloadFailed = downloads.ttsFailed,
                        vadReady = downloads.vadReady,
                        vadDownloadProgress = downloads.vadProgress,
                        vadDownloadFailed = downloads.vadFailure != null,
                        asrReady = downloads.asrReady,
                        asrDownloadProgress = downloads.asrProgress,
                        asrDownloadPhase = downloads.asrPhase,
                        asrDownloadFailed = downloads.asrFailure.keys,
                        asrSpaceShortfall = downloads.asrFailure.mapNotNull { (id, err) ->
                            SpaceShortfall.from(err)?.let { s -> id to s }
                        }.toMap(),
                    )
                }
            }
        }
    }

    /**
     * Mirrors the daemon's recorder state into the switch. The recording lives in the daemon, not
     * in this ViewModel, so a screen reopened mid-run finds the switch on.
     */
    fun refreshFidRecorder() {
        if (!_uiState.value.engineeringToolsVisible) return
        viewModelScope.launch {
            val status = helperClient.recStatus()
            _uiState.update {
                it.copy(
                    fidRecorderRunning = status?.running == true,
                    fidRecorderFile = status?.filePath?.takeIf { path -> path.isNotEmpty() }?.let { path ->
                        "$path (${status.fileBytes / 1024} КБ, ${status.totalEvents})"
                    },
                )
            }
            if (status?.running != true) uploadPendingFidrec()
        }
    }

    /**
     * A recorder file left on the unit un-uploaded (the run was still going at power-off, so the
     * toggle-off upload never fired — field record 2026-12-20, unit 2YNVNG: 475 KB of window-test
     * events stranded in Download): the recorder does not survive a daemon restart, so sweep the
     * newest finished file whenever the switch page opens with the recorder idle. One upload per
     * file, remembered across boots.
     */
    private suspend fun uploadPendingFidrec() {
        if (!settingsRepository.isLogUploadAutoEnabled()) return
        val dir = android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS,
        ) ?: java.io.File("/storage/emulated/0/Download")
        val newest = runCatching {
            dir.listFiles { f -> f.name.startsWith("dika_fidrec_") && f.name.endsWith(".txt") }
                ?.filter { it.length() > 0L }?.maxByOrNull { it.name }
        }.getOrNull() ?: return
        val prefs = appContext.getSharedPreferences("fidrec_upload", android.content.Context.MODE_PRIVATE)
        if (prefs.getString("last", null) == newest.name) return
        prefs.edit().putString("last", newest.name).apply()
        logUploader.upload(newest)
    }

    /** Switch handler: on = record every device, off = stop. The state is re-read from the daemon. */
    fun setFidRecorder(on: Boolean) {
        viewModelScope.launch {
            // Optimistic flip so the switch does not sit still while ~45 devices are registered.
            _uiState.update { it.copy(fidRecorderRunning = on, fidRecorderError = null) }
            if (on) {
                val started = helperClient.recStart(IntArray(0))
                val error = when {
                    started == null -> "демон не ответил"
                    started.error != FID_REC_NO_ERROR -> started.error
                    started.registered == 0 -> "ни один датчик не подписался"
                    else -> null
                }
                _uiState.update { it.copy(fidRecorderError = error) }
            } else {
                helperClient.recStop()
                // The recorder's whole point is analysis away from the car: a finished fidrec
                // file rides the same upload channel the moment the switch goes off, so a
                // competitor-window drive needs no USB stick (owner request 2026-12-20).
                val path = helperClient.recStatus()?.filePath.orEmpty()
                if (path.isNotEmpty() && settingsRepository.isLogUploadAutoEnabled()) {
                    logUploader.upload(File(path))
                }
            }
            refreshFidRecorder()
        }
    }

    private var loadSettingsJob: Job? = null

    /** Load all settings from the repository on init. */
    private fun loadSettings() {
        loadSettingsJob = viewModelScope.launch {
            try {
                val capacity = settingsRepository.getString(
                SettingsRepository.KEY_BATTERY_CAPACITY,
                SettingsRepository.DEFAULT_BATTERY_CAPACITY
            )
            val units = settingsRepository.getString(
                SettingsRepository.KEY_UNITS,
                SettingsRepository.DEFAULT_UNITS
            )
            val pressureUnit = settingsRepository.getString(
                SettingsRepository.KEY_PRESSURE_UNIT,
                SettingsRepository.DEFAULT_PRESSURE_UNIT
            )
            val currency = settingsRepository.getCurrency()
            val chargeConnector = settingsRepository.getChargeConnector()
            val consumptionGood = settingsRepository.getString(
                SettingsRepository.KEY_CONSUMPTION_GOOD,
                SettingsRepository.DEFAULT_CONSUMPTION_GOOD
            )
            val consumptionBad = settingsRepository.getString(
                SettingsRepository.KEY_CONSUMPTION_BAD,
                SettingsRepository.DEFAULT_CONSUMPTION_BAD
            )
            val rangeCalcMethod = settingsRepository.getRangeCalcMethod()
            val manualRangeTable = settingsRepository.getManualRangeTable()

            // Read boot log from SharedPreferences
            val bootInfo = readBootInfo()

            val webhookEnabled = settingsRepository.getString(SettingsRepository.KEY_WEBHOOK_ENABLED, "false") == "true"
            val webhookUrl = settingsRepository.getString(SettingsRepository.KEY_WEBHOOK_URL, "")
            val webhookSecret = settingsRepository.getString(SettingsRepository.KEY_WEBHOOK_SECRET, "")
            val webhookSendLocation = settingsRepository.getString(SettingsRepository.KEY_WEBHOOK_SEND_LOCATION, "false") == "true"
            // No logAutoUpload read: the row is gone from Settings, and DiagnosticsConsent refreshes
            // the stored key's mirror once per process at app start.
            // Never chosen here (a reinstall after an uninstall with the toggle on): show what the
            // system has, so switching the toggle off brings the assistant back. The service's
            // reconcile still leaves the packages alone until the driver chooses.
            val disableNativeAssistantPref =
                settingsRepository.getString(SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT, "")
            val disableNativeAssistant =
                if (disableNativeAssistantPref.isEmpty()) NativeAssistant.disabledInSystem(appContext.packageManager)
                else disableNativeAssistantPref == "true"

            // Voice settings: VoiceSettingsRepository (SharedPreferences "voice") is the single source.
            val config = voiceSettings.read()
            val voiceEnabled = config.voiceEnabled
            val voiceKeycode = config.voiceKeycode.let {
                if (it == 0) DEFAULT_VOICE_KEYCODE else it
            }
            val closeAfterCommand = config.closeAfterCommand

            val ttsEnabled = config.ttsEnabled
            val wakeWordEnabled = config.wakeWordEnabled
            val wakeWordId = config.wakeWordId ?: ""
            val wakeWordHits = settingsRepository.getWakeWordHits()
            val wakeWordModelReady = runCatching { KwsAssets.isPresent(appContext.assets) }.getOrDefault(false)
            val wakePreview = wakePreview(config)
            val voiceLanguage = VoiceLanguage.fromCode(config.language.value)
            // Resolve through the catalog so a legacy id (a retired foreign voice) shows its migrated
            // voice selected in the UI, same as playback already resolves it. An install that never
            // picked a voice gets one that speaks its assistant language.
            val ttsVoice = (config.offlineVoiceId
                ?.let { TtsVoiceCatalog.byId(it) }
                ?: TtsVoiceCatalog.defaultFor(voiceLanguage)).id
            // Re-read on-disk readiness: a model can be removed outside the holder (e.g. ModelGuardRecovery).
            voiceModelDownloads.refresh()
            val ttsRate = config.speechRate
            val ttsLiveliness = config.liveliness
            val ttsSource = config.onlineVoiceSource
            val systemTtsAvailable = AndroidSystemTts.isEngineAvailable(appContext)
            val agentName = config.agentName
            val agentPersona = config.personaId ?: AgentPersona.NAVIGATOR.id
            val seasonalPersonasUnlocked = com.dika.app.voice.SeasonalPersonaUnlock.isUnlocked(appContext)
            val agentGender = if (config.gender == VoiceGender.FEMALE) "f" else "m"

            val connections = readConnectionSettings()

            _uiState.update {
                it.copy(
                    batteryCapacity = capacity,
                    units = units,
                    pressureUnit = pressureUnit,
                    currency = currency.code,
                    currencySymbol = currency.symbol,
                    chargeConnector = chargeConnector,
                    consumptionGood = consumptionGood,
                    consumptionBad = consumptionBad,
                    rangeCalcMethod = rangeCalcMethod,
                    manualRangeTable = manualRangeTable,
                    lastBootInfo = bootInfo,
                    webhookEnabled = webhookEnabled,
                    webhookUrl = webhookUrl,
                    webhookSecret = webhookSecret,
                    webhookSendLocation = webhookSendLocation,
                    disableNativeAssistant = disableNativeAssistant,
                    wakeWordEnabled = wakeWordEnabled,
                    wakeWordId = wakeWordId,
                    wakeWordHits = wakeWordHits,
                    wakeWordModelReady = wakeWordModelReady,
                    wakeWordFollowsName = wakePreview.follows,
                    wakePhrase = wakePreview.phrase,
                    wakePhraseIssue = wakePreview.issue,
                    wakePhraseUnknown = wakePreview.unknown,
                    voiceEnabled = voiceEnabled,
                    voiceKeycode = voiceKeycode,
                    closeAfterCommand = closeAfterCommand,
                    ttsEnabled = ttsEnabled,
                    ttsVoice = ttsVoice,
                    ttsRate = ttsRate,
                    ttsLiveliness = ttsLiveliness,
                    ttsSource = ttsSource,
                    systemTtsAvailable = systemTtsAvailable,
                    agentName = agentName,
                    agentPersona = agentPersona,
                    seasonalPersonasUnlocked = seasonalPersonasUnlocked,
                    agentGender = agentGender,
                    voiceLanguage = voiceLanguage.code,
                    agentMemoryFacts = driverMemory.facts(),
                    agentMemorySlots = driverMemory.slots(),
                    agentMemoryEntries = driverMemory.entries(),
                ).withConnections(connections)
            }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("SettingsViewModel", "loadSettings failed: ${e.message}")
            }
        }
    }

    private data class ConnectionSettingsSnapshot(
        val openRouterApiKey: String,
        val openRouterModel: String,
        val openRouterModelName: String,
        val minimaxKeySet: Boolean,
        val customName: String,
        val customBaseUrl: String,
        val customApiKey: String,
        val customModel: String,
        val customExtraJson: String,
        val primaryConn: String,
        val fallbackConn: String,
        val connChecks: Map<String, CheckStatus>,
    )

    private suspend fun readConnectionChecks(): Map<String, CheckStatus> = mapOf(
        LlmConnectionResolver.ID_OPENROUTER to llmConnectionCheck.status(LlmConnectionResolver.ID_OPENROUTER),
        LlmConnectionResolver.ID_CUSTOM to llmConnectionCheck.status(LlmConnectionResolver.ID_CUSTOM),
    )

    private suspend fun readConnectionSettings(): ConnectionSettingsSnapshot {
        val openRouterApiKey = settingsRepository.getString(SettingsRepository.KEY_OPENROUTER_API_KEY, "")
        val openRouterModel = settingsRepository.getString(SettingsRepository.KEY_OPENROUTER_MODEL, "")
        val minimaxKeySet = settingsRepository.getString(SettingsRepository.KEY_MINIMAX_TTS_KEY, "").isNotBlank()
        val customName = settingsRepository.getString(SettingsRepository.KEY_CUSTOM_NAME, "")
        val customBaseUrl = settingsRepository.getString(SettingsRepository.KEY_CUSTOM_BASE_URL, "")
        val customApiKey = settingsRepository.getString(SettingsRepository.KEY_CUSTOM_API_KEY, "")
        val customModel = settingsRepository.getString(SettingsRepository.KEY_CUSTOM_MODEL, "")
        val customExtraJson = settingsRepository.getString(SettingsRepository.KEY_CUSTOM_EXTRA_JSON, "")
        val primaryConn = settingsRepository.getString(SettingsRepository.KEY_AGENT_PRIMARY_CONN, "openrouter")
        val fallbackConn = settingsRepository.getString(SettingsRepository.KEY_AGENT_FALLBACK_CONN, "")
        val connChecks = readConnectionChecks()
        return ConnectionSettingsSnapshot(
            openRouterApiKey = openRouterApiKey,
            openRouterModel = openRouterModel,
            openRouterModelName = openRouterModel.substringAfterLast("/").substringBefore(":"),
            minimaxKeySet = minimaxKeySet,
            customName = customName,
            customBaseUrl = customBaseUrl,
            customApiKey = customApiKey,
            customModel = customModel,
            customExtraJson = customExtraJson,
            primaryConn = primaryConn,
            fallbackConn = fallbackConn,
            connChecks = connChecks,
        )
    }

    private fun SettingsUiState.withConnections(c: ConnectionSettingsSnapshot): SettingsUiState = copy(
        openRouterApiKey = c.openRouterApiKey,
        openRouterModel = c.openRouterModel,
        openRouterModelName = c.openRouterModelName,
        minimaxKeySet = c.minimaxKeySet,
        customName = c.customName,
        customBaseUrl = c.customBaseUrl,
        customApiKey = c.customApiKey,
        customModel = c.customModel,
        customExtraJson = c.customExtraJson,
        primaryConn = c.primaryConn,
        fallbackConn = c.fallbackConn,
        connChecks = c.connChecks,
    )

    /** Re-reads connection keys and models written outside this ViewModel (e.g. by [com.dika.app.keypage.KeyIntake]). */
    fun reloadConnections() {
        viewModelScope.launch {
            val connections = readConnectionSettings()
            _uiState.update { it.withConnections(connections).copy(connTestResults = emptyMap()) }
        }
    }

    /** Re-reads Webhook values written outside this ViewModel (e.g. via QR [com.dika.app.keypage.KeyIntake]). */
    fun reloadIntegrationTokens() {
        viewModelScope.launch {
            val webhookUrl = settingsRepository.getString(SettingsRepository.KEY_WEBHOOK_URL, "")
            _uiState.update { it.copy(webhookUrl = webhookUrl) }
        }
    }

    /** Re-reads stored connections and promotes [id] to primary in one ordered operation. */
    fun reloadConnectionsAndSelectPrimary(id: String) {
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_AGENT_PRIMARY_CONN, id)
            val connections = readConnectionSettings()
            _uiState.update { it.withConnections(connections).copy(connTestResults = emptyMap()) }
        }
    }

    /**
     * Toggle the native BYD voice assistant. Persists the choice and applies it immediately
     * through the helper daemon: true -> pm disable-user, false -> pm enable. Reversible.
     *
     * The choice is stored even when the daemon does not answer, because [com.dika.app.service.TrackingService]
     * replays it from `reconcileNativeAssistant()` every time the helper channel comes back — a toggle
     * flipped while the daemon is down is a pending intent, not a lost one. What must not happen is the
     * screen claiming it applied: [NativeAssistant.setDisabled] reports the daemon's answer, and a false
     * there raises [SettingsUiState.nativeAssistantError] instead of silently turning the row green.
     */
    fun setDisableNativeAssistant(disabled: Boolean) {
        _uiState.update { it.copy(disableNativeAssistant = disabled, nativeAssistantError = null) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT, disabled.toString())
            // Mirrored for [com.dika.app.voice.WakeWordRuntime]: when its service is being torn down it has
            // to answer "did the driver ask for this, or did we?" synchronously — the wake word hands the
            // assistant back on exit, and it must not undo a choice made here on purpose.
            voiceSettings.setNativeAssistantDisabled(disabled)
            // HelperClient only resolves an existing binder, so without the bootstrap the call below
            // silently no-ops — the same trap setVoiceEnabled steps around.
            val applied = helperBootstrap.ensureRunning() &&
                NativeAssistant.setDisabled(helperClient, appContext.packageManager, disabled)
            if (!applied) {
                Log.w(TAG, "native assistant: the helper did not apply disabled=$disabled, will retry on the next tick")
                _uiState.update {
                    it.copy(nativeAssistantError = appStrings.get(R.string.settings_voice_disable_native_failed))
                }
            }
        }
    }

    /**
     * The settings toggle. Switching on first shows a warning: the disable outlives DiKa, so
     * the driver learns before it how to bring the assistant back. Switching off applies at once.
     */
    fun toggleDisableNativeAssistant(checked: Boolean) {
        if (checked) _uiState.update { it.copy(showDisableNativeAssistantDialog = true) }
        else setDisableNativeAssistant(false)
    }

    fun confirmDisableNativeAssistant() {
        _uiState.update { it.copy(showDisableNativeAssistantDialog = false) }
        setDisableNativeAssistant(true)
    }

    fun dismissDisableNativeAssistantDialog() {
        _uiState.update { it.copy(showDisableNativeAssistantDialog = false) }
    }

    /**
     * Writes the shared "voice" config store. The wake loop re-reads it for every audio frame, so a
     * switch flipped here ends the current stream within ~100 ms instead of whenever that stream
     * happens to end. The switch row's description already carries the "holds the stock assistant
     * down while listening" notice, so the toggle applies immediately with no confirm dialog.
     */
    fun setWakeWordEnabled(enabled: Boolean) {
        _uiState.update { it.copy(wakeWordEnabled = enabled) }
        voiceSettings.setWakeWordEnabled(enabled)
    }

    /** The phrase itself. An unknown id lands on the default, so the config can never hold a dead word. */
    fun setWakeWord(id: String) {
        val word = WakeWords.byId(id)
        voiceSettings.setWakeWordPreset(word.id)
        val preview = wakePreview(voiceSettings.read())
        _uiState.update {
            it.copy(wakeWordId = word.id, wakeWordFollowsName = preview.follows).withWakePreview(preview)
        }
    }

    /** «我的名字就是唤醒词» — the driver's own word for it, off means back to the presets. */
    fun setWakeWordFollowsName(follows: Boolean) {
        voiceSettings.setWakeWordFollowsName(follows)
        val preview = wakePreview(voiceSettings.read())
        _uiState.update { it.copy(wakeWordFollowsName = follows).withWakePreview(preview) }
    }

    /** Save battery capacity setting. */
    fun saveBatteryCapacity(value: String) {
        _uiState.update { it.copy(batteryCapacity = value) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_BATTERY_CAPACITY, value)
        }
    }

    /** Switch between the learned (auto) and user-edited (manual) range calculators. */
    fun saveRangeCalcMethod(value: String) {
        _uiState.update { it.copy(rangeCalcMethod = value) }
        viewModelScope.launch { settingsRepository.setRangeCalcMethod(value) }
    }

    fun showManualRangeTableDialog() {
        _uiState.update { it.copy(showManualRangeTableDialog = true) }
    }

    fun hideManualRangeTableDialog() {
        _uiState.update { it.copy(showManualRangeTableDialog = false) }
    }

    fun saveManualRangeTable(table: List<SettingsRepository.ManualRangePoint>) {
        _uiState.update { it.copy(manualRangeTable = table, showManualRangeTableDialog = false) }
        viewModelScope.launch { settingsRepository.setManualRangeTable(table) }
    }

    fun resetManualRangeTable() {
        val defaults = SettingsRepository.defaultManualRangeTable()
        _uiState.update { it.copy(manualRangeTable = defaults, showManualRangeTableDialog = false) }
        viewModelScope.launch { settingsRepository.resetManualRangeTable() }
    }

    /** Reloads the periods list and the measured-losses hint behind the «Тарифы» section. */
    private fun loadTariffPeriods() {
        viewModelScope.launch {
            val periods = costCalculator.schedule().periods
            _uiState.update {
                it.copy(
                    tariffPeriods = periods.sortedByDescending { p -> p.startTs },
                    measuredLosses = costCalculator.measuredLosses(),
                )
            }
        }
    }

    fun showTariffPeriods() {
        loadTariffPeriods()
    }

    fun hideTariffPeriods() {
        _uiState.update {
            it.copy(tariffRecalcStatus = null, tariffPeriodError = null)
        }
    }

    /**
     * Saves one period (new or edited) and re-prices everything from the earliest date it can
     * affect: a period added today with a September start makes September recount by itself.
     */
    fun saveTariffPeriod(period: TariffPeriodEntity) {
        viewModelScope.launch {
            // `start_ts` is unique: writing a date another period already holds would throw.
            val occupant = tariffPeriodDao.getByStartTs(period.startTs)
            if (occupant != null && occupant.id != period.id) {
                Log.w(CostCalculator.TAG, "period save rejected start=${period.startTs} taken by id=${occupant.id}")
                _uiState.update {
                    it.copy(tariffPeriodError = appStrings.get(R.string.settings_tariff_period_date_taken))
                }
                return@launch
            }
            val before = tariffPeriodDao.getAllAsc()
            val previousStart = before.find { it.id == period.id }?.startTs
            val wasEarliest = before.firstOrNull()?.id == period.id
            if (period.id == 0L) tariffPeriodDao.insert(period) else tariffPeriodDao.update(period)
            Log.i(CostCalculator.TAG, "period saved start=${period.startTs} home=${period.homeRate} " +
                "dc=${period.dcRate} loss=${period.acLossPct}/${period.dcLossPct} rule=${period.tripRule} " +
                "fuel=${period.fuelPricePerLiter}")
            // The earliest period also covers everything before its own date, so touching it
            // has to re-price the whole history, not just the span from its start_ts.
            val becameEarliest = tariffPeriodDao.getAllAsc().firstOrNull()?.startTs == period.startTs
            val from = if (wasEarliest || becameEarliest) 0L
            else minOf(period.startTs, previousStart ?: period.startTs)
            _uiState.update { it.copy(tariffPeriodError = null) }
            applyTariffChange(from)
        }
    }

    /** Deletes a period; the one before it takes over its span, so that span is re-priced. */
    fun deleteTariffPeriod(period: TariffPeriodEntity) {
        viewModelScope.launch {
            if (tariffPeriodDao.count() <= 1) return@launch
            val wasEarliest = tariffPeriodDao.getAllAsc().firstOrNull()?.id == period.id
            tariffPeriodDao.delete(period)
            Log.i(CostCalculator.TAG, "period deleted start=${period.startTs} wasEarliest=$wasEarliest")
            // Dropping the earliest period hands its span to the next one, which then covers
            // everything before itself as well.
            applyTariffChange(if (wasEarliest) 0L else period.startTs)
        }
    }

    /** Mirror the period in force into the flat settings keys, then recalculate from [fromTs]. */
    private suspend fun applyTariffChange(fromTs: Long) {
        val schedule = costCalculator.schedule()
        schedule.periodAt(System.currentTimeMillis())?.let { current ->
            settingsRepository.mirrorCurrentTariffPeriod(current.homeRate, current.dcRate, current.tripRule)
        }
        val result = costCalculator.recalculate(fromTs, Long.MAX_VALUE)
        _uiState.update {
            it.copy(
                tariffPeriods = schedule.periods.sortedByDescending { p -> p.startTs },
                measuredLosses = costCalculator.measuredLosses(),
                tariffRecalcStatus = appStrings.get(
                    R.string.settings_tariff_recalc_done, result.charges, result.trips
                ),
            )
        }
        delay(4000)
        _uiState.update { it.copy(tariffRecalcStatus = null) }
    }

    /** Save distance units preference (km or miles). */
    fun saveUnits(value: String) {
        _uiState.update { it.copy(units = value) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_UNITS, value)
        }
    }

    /** Save tyre pressure unit preference (bar or psi). */
    fun savePressureUnit(value: String) {
        _uiState.update { it.copy(pressureUnit = value) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_PRESSURE_UNIT, value)
        }
    }

    /** Save currency preference. */
    fun saveCurrency(code: String) {
        val currency = SettingsRepository.resolveCurrency(code)
        _uiState.update { it.copy(currency = currency.code, currencySymbol = currency.symbol) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_CURRENCY, code)
        }
    }

    /** Save a user-defined currency symbol (trimmed and capped by [SettingsRepository.setCustomCurrency]). */
    fun saveCustomCurrency(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            if (settingsRepository.setCustomCurrency(text)) {
                val currency = settingsRepository.getCurrency()
                _uiState.update { it.copy(currency = currency.code, currencySymbol = currency.symbol) }
            }
        }
    }

    /** Save the car's charging connector, the voice agent's station filter. */
    fun saveChargeConnector(connector: ChargeConnector) {
        _uiState.update { it.copy(chargeConnector = connector) }
        viewModelScope.launch {
            settingsRepository.setChargeConnector(connector)
        }
    }

    private fun readBootInfo(): String? {
        return try {
            val prefs = appContext.getSharedPreferences(BootReceiver.PREFS_NAME, Context.MODE_PRIVATE)
            val ts = prefs.getLong(BootReceiver.KEY_LAST_BOOT_TS, 0L)
            if (ts == 0L) return null
            val method = prefs.getString(BootReceiver.KEY_LAST_BOOT_METHOD, "?") ?: "?"
            val sdf = SimpleDateFormat("dd.MM.yy HH:mm:ss", Locale.US)
            "${sdf.format(Date(ts))} ($method)"
        } catch (_: Exception) { null }
    }

    fun saveOpenRouterApiKey(value: String) {
        _uiState.update { it.copy(openRouterApiKey = value) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_OPENROUTER_API_KEY, value.trim())
            // When a key is entered but no model has been chosen yet, fill in the default.
            // Decision is made against the CURRENT state inside the CAS loop so a concurrent
            // selectModel() call cannot be overwritten by a stale snapshot.
            if (value.isNotBlank()) {
                var filled = false
                _uiState.update {
                    if (it.openRouterModel.isBlank()) {
                        filled = true
                        it.copy(
                            openRouterModel = DEFAULT_OPENROUTER_MODEL,
                            openRouterModelName = DEFAULT_OPENROUTER_MODEL.substringAfterLast("/").substringBefore(":"),
                        )
                    } else {
                        filled = false // reset on CAS retry
                        it
                    }
                }
                if (filled) {
                    settingsRepository.setString(SettingsRepository.KEY_OPENROUTER_MODEL, DEFAULT_OPENROUTER_MODEL)
                }
            }
        }
    }

    // LLM connections (OpenRouter / custom)

    fun saveCustomName(value: String) = saveConnField(value, SettingsRepository.KEY_CUSTOM_NAME) { s, v -> s.copy(customName = v) }
    fun saveCustomBaseUrl(value: String) = saveConnField(value, SettingsRepository.KEY_CUSTOM_BASE_URL, LlmConnectionResolver.ID_CUSTOM) { s, v -> s.copy(customBaseUrl = v, customModelList = emptyList(), customModelsError = null) }
    fun saveCustomApiKey(value: String) = saveConnField(value, SettingsRepository.KEY_CUSTOM_API_KEY, LlmConnectionResolver.ID_CUSTOM) { s, v -> s.copy(customApiKey = v) }
    fun saveCustomModel(value: String) = saveConnField(value, SettingsRepository.KEY_CUSTOM_MODEL, LlmConnectionResolver.ID_CUSTOM) { s, v -> s.copy(customModel = v) }
    fun saveCustomExtraJson(value: String) = saveConnField(value, SettingsRepository.KEY_CUSTOM_EXTRA_JSON) { s, v -> s.copy(customExtraJson = v) }

    private fun saveConnField(
        value: String,
        key: String,
        invalidateConnId: String? = null,
        update: (SettingsUiState, String) -> SettingsUiState,
    ) {
        _uiState.update { state ->
            val next = update(state, value)
            if (invalidateConnId != null) next.copy(connTestResults = next.connTestResults - invalidateConnId)
            else next
        }
        viewModelScope.launch {
            settingsRepository.setString(key, value.trim())
            if (invalidateConnId != null) {
                val status = llmConnectionCheck.status(invalidateConnId)
                _uiState.update { it.copy(connChecks = it.connChecks + (invalidateConnId to status)) }
            }
        }
    }

    /** Clears the stored API key for OpenRouter while preserving its chosen model. */
    fun deleteConnKey(id: String) {
        if (id != LlmConnectionResolver.ID_OPENROUTER) return
        _uiState.update {
            it.copy(openRouterApiKey = "", connTestResults = it.connTestResults - id)
        }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_OPENROUTER_API_KEY, "")
            val status = llmConnectionCheck.status(id)
            _uiState.update { it.copy(connChecks = it.connChecks + (id to status)) }
        }
    }

    fun applyCustomPreset(name: String, baseUrl: String, model: String) {
        saveCustomName(name)
        saveCustomBaseUrl(baseUrl)
        saveCustomModel(model)
    }

    fun selectPrimaryConn(id: String) {
        _uiState.update { it.copy(primaryConn = id) }
        viewModelScope.launch { settingsRepository.setString(SettingsRepository.KEY_AGENT_PRIMARY_CONN, id) }
    }

    fun selectFallbackConn(id: String) {
        _uiState.update { it.copy(fallbackConn = id) }
        viewModelScope.launch { settingsRepository.setString(SettingsRepository.KEY_AGENT_FALLBACK_CONN, id) }
    }

    /**
     * Round-trips a canned prompt through the given connection to verify it actually works
     * (not just that the fields are filled in). One in-flight guard per screen: a tap while
     * another check is running is ignored.
     */
    fun testConnection(connId: String) {
        if (_uiState.value.connTestRunning != null) return
        _uiState.update { it.copy(connTestRunning = connId) }
        viewModelScope.launch {
            val start = SystemClock.elapsedRealtime()
            val result = llmConnectionCheck.check(connId)
            val status = llmConnectionCheck.status(connId)
            val elapsedSec = (SystemClock.elapsedRealtime() - start) / 1000.0
            val text = result.fold(
                onSuccess = { appStrings.get(R.string.settings_conn_check_ok, elapsedSec) },
                onFailure = { err ->
                    if (err is LlmConnectionCheck.NotConfiguredException) {
                        appStrings.get(R.string.settings_conn_not_configured)
                    } else {
                        networkErrorMessage(err)
                    }
                },
            )
            _uiState.update {
                it.copy(
                    connTestRunning = null,
                    connTestResults = it.connTestResults + (connId to text),
                    connChecks = it.connChecks + (connId to status),
                )
            }
        }
    }

    /** Maps network exceptions to Russian user-readable messages. Used by testConnection and loadCustomModels.
     * Walks the cause chain (up to 5 hops) so wrapped exceptions (e.g. IOException("…", UnknownHostException))
     * are matched correctly. */
    private fun networkErrorMessage(t: Throwable): String {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 5) {
            when (cur) {
                is java.net.UnknownHostException -> return appStrings.get(R.string.settings_error_dns)
                is java.net.SocketTimeoutException -> return appStrings.get(R.string.settings_error_timeout)
                is LlmHttpException -> return appStrings.get(R.string.settings_error_with_message, "HTTP ${cur.code}")
            }
            cur = cur.cause
            depth++
        }
        return appStrings.get(R.string.settings_error_with_message, t.message ?: "?")
    }

    /** Fetches model list from the custom connection's base URL and shows the picker dialog. */
    fun loadCustomModels() {
        val baseUrl = _uiState.value.customBaseUrl
        val apiKey = _uiState.value.customApiKey
        if (baseUrl.isBlank() || apiKey.isBlank()) return
        _uiState.update { it.copy(customModelsLoading = true, customModelsError = null, customModelList = emptyList(), showCustomModelPicker = true) }
        viewModelScope.launch {
            val result = openRouterClient.fetchModelsFromUrl(baseUrl, apiKey)
            result.fold(
                onSuccess = { models ->
                    _uiState.update { it.copy(customModelList = models, customModelsLoading = false) }
                },
                onFailure = { t ->
                    _uiState.update {
                        it.copy(customModelsError = networkErrorMessage(t), customModelsLoading = false)
                    }
                },
            )
        }
    }

    fun hideCustomModelPickerDialog() {
        _uiState.update { it.copy(showCustomModelPicker = false) }
    }

    fun selectModel(model: OpenRouterModel) {
        val connId = LlmConnectionResolver.ID_OPENROUTER
        _uiState.update {
            it.copy(
                openRouterModel = model.id,
                openRouterModelName = model.name,
                showModelPicker = false,
                connTestResults = it.connTestResults - connId,
            )
        }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_OPENROUTER_MODEL, model.id)
            val status = llmConnectionCheck.status(connId)
            _uiState.update { it.copy(connChecks = it.connChecks + (connId to status)) }
        }
    }

    fun showModelPicker() {
        val apiKey = _uiState.value.openRouterApiKey
        if (apiKey.isBlank()) return
        _uiState.update { it.copy(showModelPicker = true) }
        loadModels(apiKey)
    }

    fun hideModelPicker() {
        _uiState.update { it.copy(showModelPicker = false) }
    }

    /**
     * Fetches the OpenRouter model list into [SettingsUiState.availableModels], shared by both the
     * AI-insights model picker (IntegrationsSection) and the agent model picker (Voice-agent section) so the
     * list is fetched once regardless of which picker triggers it. Uses the same OpenRouter API key
     * from Integrations for both.
     */
    private fun loadModels(apiKey: String = _uiState.value.openRouterApiKey) {
        if (apiKey.isBlank()) return
        _uiState.update { it.copy(modelsLoading = true) }
        viewModelScope.launch {
            val models = insightsManager.getModels(apiKey)
            _uiState.update { it.copy(availableModels = models, modelsLoading = false) }
        }
    }

    fun toggleWebhook(enabled: Boolean) {
        // Without a URL there is nowhere to send, and an "on" toggle
        // with no target only confuses the user.
        val effective = enabled && _uiState.value.webhookUrl.isNotBlank()
        _uiState.update { it.copy(webhookEnabled = effective) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_WEBHOOK_ENABLED, effective.toString())
        }
    }

    fun toggleWebhookSendLocation(enabled: Boolean) {
        _uiState.update { it.copy(webhookSendLocation = enabled) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_WEBHOOK_SEND_LOCATION, enabled.toString())
        }
    }

    fun updateWebhookUrl(value: String) {
        _uiState.update { it.copy(webhookUrl = value) }
    }

    fun updateWebhookSecret(value: String) {
        _uiState.update { it.copy(webhookSecret = value) }
    }

    fun saveWebhookSettings() {
        val state = _uiState.value
        val url = state.webhookUrl.trim()
        viewModelScope.launch {
            // Reject garbage early: the send path silently drops an unparsable
            // URL, so without this the user would see a working toggle and no data.
            val valid = url.isEmpty() || url.toHttpUrlOrNull()
                ?.let { com.dika.app.data.remote.WebhookTelemetryClient.isAllowedWebhookUrl(it) } == true
            if (!valid) {
                _uiState.update {
                    it.copy(webhookSaveStatus = appStrings.get(R.string.settings_webhook_invalid_url))
                }
                delay(2000)
                _uiState.update { it.copy(webhookSaveStatus = null) }
                return@launch
            }
            settingsRepository.setString(SettingsRepository.KEY_WEBHOOK_URL, url)
            settingsRepository.setString(SettingsRepository.KEY_WEBHOOK_SECRET, state.webhookSecret.trim())
            val enabled = state.webhookEnabled && url.isNotEmpty()
            settingsRepository.setString(SettingsRepository.KEY_WEBHOOK_ENABLED, enabled.toString())
            _uiState.update {
                it.copy(
                    webhookUrl = url,
                    webhookEnabled = enabled,
                    webhookSaveStatus = appStrings.get(R.string.settings_webhook_saved),
                )
            }
            delay(2000)
            _uiState.update { it.copy(webhookSaveStatus = null) }
        }
    }

    fun saveConsumptionGood(value: String) {
        _uiState.update { it.copy(consumptionGood = value) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_CONSUMPTION_GOOD, value)
        }
    }

    fun saveConsumptionBad(value: String) {
        _uiState.update { it.copy(consumptionBad = value) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_CONSUMPTION_BAD, value)
        }
    }

    // -------------------------------------------------------------------------
    // Voice settings actions
    // -------------------------------------------------------------------------

    /** Writes [enabled] to the "voice" config repository, shared with the AccessibilityService. */
    fun setVoiceEnabled(enabled: Boolean) {
        _uiState.update { it.copy(voiceEnabled = enabled) }
        viewModelScope.launch {
            voiceSettings.setVoiceEnabled(enabled)
            // Best-effort re-bind of the a11y key service (PTT is dead without it), same
            // pattern as ClusterProjectionManager.enableStarControl: bootstrap the daemon
            // FIRST — HelperClient only resolves an existing binder, so without ensureRunning()
            // the call silently no-ops when the daemon is not up. Only needed on enable.
            if (enabled) {
                if (helperBootstrap.ensureRunning()) {
                    helperClient.enableAccessibilityService()
                } else {
                    Log.e(TAG, "helper daemon not running; cannot self-enable a11y for voice PTT")
                }
                // Pre-warm the recognizer so the first PTT after enabling voice doesn't pay the
                // cold model-load cost (Task 5). No-op if the model isn't downloaded yet.
                viewModelScope.launch(Dispatchers.IO) { runCatching { continuousAsr.warmUp() } }
            }
        }
    }

    /**
     * Persists the keycode learned from [LearnButtonDialog] into the "voice" config repository.
     * [companions] (other codes of the same press) always replace the stored ones.
     */
    fun saveVoiceKeycode(keycode: Int, companions: Set<Int>) {
        _uiState.update { it.copy(voiceKeycode = keycode) }
        val companionsCsv = voiceCompanionsToCsv(companions)
        viewModelScope.launch {
            voiceSettings.setVoiceKeycode(keycode)
            voiceSettings.setVoiceCompanionsCsv(companionsCsv)
        }
    }

    /** Close-after-command toggle, read by VoiceGate.closeAfterCommand() straight from the prefs. */
    fun setCloseAfterCommand(enabled: Boolean) {
        _uiState.update { it.copy(closeAfterCommand = enabled) }
        voiceSettings.setCloseAfterCommand(enabled)
    }

    // --- Split screen: steering key ---

    /** Rules for the split key's occupancy and conflict checks, read when its learn dialog opens. */
    suspend fun automationRulesSnapshot(): List<RuleEntity> = ruleDao.getAllList()

    /**
     * Saves the split key with [companions] (other codes of the same press, always replacing the
     * stored ones); [disableRuleIds] are the split rules on it the user chose to turn off.
     */
    fun saveSplitKey(keyCode: Int, companions: Set<Int>, disableRuleIds: List<Long>) {
        splitPreferences.setSteeringKeyCode(keyCode)
        splitPreferences.setSteeringKeyCompanions(companions)
        Log.i(TAG, "split key=$keyCode companions=${voiceCompanionsToCsv(companions).ifEmpty { "-" }} " +
            "rules_off=$disableRuleIds")
        if (disableRuleIds.isNotEmpty()) {
            viewModelScope.launch { disableRuleIds.forEach { ruleDao.setEnabled(it, false) } }
        }
    }

    fun clearSplitKey() {
        splitPreferences.setSteeringKeyCode(0)
        splitPreferences.setSteeringKeyCompanions(emptySet())
        Log.i(TAG, "split key cleared")
    }

    // --- TTS (offline synthesis of agent replies) ---

    /** Toggle TTS for agent replies in the "voice" config repository. */
    fun setTtsEnabled(enabled: Boolean) {
        _uiState.update { it.copy(ttsEnabled = enabled) }
        voiceSettings.setTtsEnabled(enabled)
    }

    /**
     * Switches the voice used for offline TTS. Persists into SharedPreferences("voice")
     * under "tts_voice", same access pattern as setTtsEnabled/KEY_TTS_ENABLED, so
     * SherpaTtsEngine's selectedVoice() can read it without querying Room. Download state
     * is tracked per voice (see downloadTtsVoice/deleteTtsVoice), so switching voices no
     * longer needs to cancel or reset anything here.
     */
    fun setTtsVoice(voiceId: String) {
        _uiState.update { it.copy(ttsVoice = voiceId) }
        voiceSettings.setOfflineVoiceId(voiceId)
        ttsEngine.reload()
    }

    /**
     * Settings voice picker action: selects [voiceId] and switches to offline TTS if already
     * downloaded; otherwise starts downloading it while keeping the current active voice.
     */
    fun chooseOfflineVoice(voiceId: String) {
        if (voiceId in _uiState.value.ttsReadyVoices) {
            setTtsVoice(voiceId)
            setTtsSource(TtsRouter.OFFLINE)
        } else {
            downloadTtsVoice(voiceId)
        }
    }

    /** Downloads the model for [voiceId]. Voices sharing a modelDirId (the aishell3 pair) become
     *  ready together, since they share the same on-disk download. */
    /** Re-scans the local offline voice (and ASR) model files; the voice page calls this when it
     *  opens so packs copied/restored onto the car appear without restarting the app. */
    fun refreshVoiceModels() = voiceModelDownloads.refresh()

    /** Re-scans imported MultiTTS vendor packs (filesDir/tts/multitts). */
    fun refreshVendorVoices() = vendorVoiceManager?.refresh()

    fun downloadTtsVoice(voiceId: String) = voiceModelDownloads.downloadTts(voiceId)

    /** Deletes the on-disk model for [voiceId]. Clears readiness for every voice sharing
     *  its modelDirId (the aishell3 pair), since the delete removes their shared download. */
    fun deleteTtsVoice(voiceId: String) = voiceModelDownloads.deleteTts(voiceId)

    fun importVendorPack(uri: android.net.Uri) = vendorVoiceManager?.importZip(uri)

    /**
     * Picks an imported pack voice as the reply voice: the id goes into the same "tts_voice"
     * preference the local voices use, and [TtsRouter] hears it because the vendor registry owns it.
     * The source must be offline too — an online provider would otherwise keep answering.
     */
    fun chooseVendorVoice(voiceId: String) {
        if (vendorVoiceManager == null) return
        if (voiceId !in _uiState.value.vendorVoices.map { it.id }) return
        setTtsVoice(voiceId)
        setTtsSource(TtsRouter.OFFLINE)
        Trace.event(TraceArea.USER, "settings_vendor_tts_select", "id" to voiceId)
    }

    /** 同一行再点一次即停止试听（外部包音色列在离线语音里，没有单独的停止按钮）。 */
    fun previewVendorVoice(voiceId: String) {
        if (_uiState.value.vendorPreviewingId == voiceId) {
            stopVendorPreview()
            return
        }
        vendorVoiceManager?.preview(voiceId, appStrings.get(R.string.settings_vendor_tts_sample))
    }

    /** 删除导入：连同该包的目录一起删掉；被删的正是当前回复语音时回落到默认离线音色。 */
    fun deleteVendorPack(voiceId: String) {
        val manager = vendorVoiceManager ?: return
        manager.deletePack(voiceId)
        if (_uiState.value.ttsVoice == voiceId) {
            setTtsVoice(TtsModelManager.DEFAULT_VOICE_ID)
            setTtsSource(TtsRouter.OFFLINE)
        }
        Trace.event(TraceArea.USER, "settings_vendor_tts_delete", "id" to voiceId)
    }

    fun stopVendorPreview() = vendorVoiceManager?.stopPreview()

    /** Speed slider (0.7-1.4). Reloads the engine so the new rate takes effect immediately. */
    fun setTtsRate(rate: Float) {
        _uiState.update { it.copy(ttsRate = rate) }
        voiceSettings.setSpeechRate(rate)
        ttsEngine.reload()
    }

    /** Intonation liveliness slider (0-100%). Baked into the engine config at creation,
     *  so it requires a reload to take effect. */
    fun setTtsLiveliness(value: Int) {
        _uiState.update { it.copy(ttsLiveliness = value) }
        voiceSettings.setLiveliness(value)
        ttsEngine.reload()
    }

    /** Reloads the engine against the current voice/rate/liveliness and speaks a sample
     *  line through the LOCAL offline engine, so the preview always demonstrates the local
     *  voice regardless of which online source is currently selected. */
    fun previewVoice() {
        val voice = TtsVoiceCatalog.byId(_uiState.value.ttsVoice)
        val language = voice.effectiveLanguage(VoiceLanguage.fromCode(_uiState.value.voiceLanguage))
        val text = if (language == VoiceLanguage.RU) PREVIEW_VOICE_TEXT else language.previewPhrase
        ttsEngine.reload()
        ttsEngine.speakOffline(text)
    }

    /**
     * Plays the recorded sample for the offline voice [voiceId]. When the voice is already
     * downloaded, selects it and switches TTS to offline; otherwise plays the sample only without
     * changing preferences or starting a download.
     */
    fun listenOfflineVoice(voiceId: String) {
        val ready = voiceId in _uiState.value.ttsReadyVoices
        if (ready) {
            setTtsVoice(voiceId)
            setTtsSource(TtsRouter.OFFLINE)
        }
        val voice = TtsVoiceCatalog.byId(voiceId)
        // 556: preview in the selected pack's own language when it does not speak the assistant
        // language, so a local pack chosen from the all-local list demonstrates its real voice.
        val language = voice.effectiveLanguage(VoiceLanguage.fromCode(_uiState.value.voiceLanguage))
        // The Chinese voices ship no packaged sample, so they synthesize their preview line
        // through the engine, which needs the model.
        if (!voiceSamples.play(TtsRouter.OFFLINE, voiceId, language) && ready) {
            ttsEngine.reload()
            ttsEngine.speak(language.previewPhrase)
        }
    }

    /**
     * Selects the MiniMax online TTS source and plays its preview. Rejected when its key is unset,
     * mirroring the disabled row in the UI.
     */
    fun listenOnlineVoice(source: String) {
        val state = _uiState.value
        val language = VoiceLanguage.fromCode(state.voiceLanguage)
        if (!OnlineVoiceCatalog.supports(source, language)) return
        if (OnlineVoiceCatalog.requiresKey(source) && !state.minimaxKeySet) return
        setTtsSource(source)
        if (_uiState.value.ttsSource != source) return
        ttsEngine.speak(language.previewPhrase)
    }

    // --- Online TTS source (MiniMax) ---

    /**
     * Switches which voice renders agent replies: "offline" (the local voice list) or "minimax".
     * Persists into SharedPreferences("voice") under "tts_source", the same access pattern as
     * setTtsVoice/setTtsRate -- TtsRouter (VoiceModule.provideTtsEngine) reads it directly with no
     * Room round-trip and no reload, since it re-checks the source on every speak() call.
     * Selecting "minimax" while its key is unset is rejected here too, mirroring the disabled row
     * in the UI.
     */
    fun setTtsSource(source: String) {
        if (source != TtsRouter.OFFLINE) {
            val language = VoiceLanguage.fromCode(_uiState.value.voiceLanguage)
            if (!OnlineVoiceCatalog.supports(source, language)) return
            if (OnlineVoiceCatalog.requiresKey(source) && !_uiState.value.minimaxKeySet) return
            if (source == OnlineVoiceCatalog.SYSTEM && !_uiState.value.systemTtsAvailable) return
        }
        _uiState.update { it.copy(ttsSource = source) }
        voiceSettings.setTtsSource(source)
    }

    /**
     * Persists the MiniMax API key. The raw value never enters [SettingsUiState] -- only
     * [SettingsUiState.minimaxKeySet] does, so the Settings screen can never echo it back.
     * Clearing the key while it's the active tts_source falls back to offline via
     * [setTtsSource], since a selected-but-disabled MiniMax row would otherwise be stuck.
     */
    fun setMinimaxKey(key: String) {
        val trimmed = key.trim()
        _uiState.update { it.copy(minimaxKeySet = trimmed.isNotBlank()) }
        if (trimmed.isBlank() && _uiState.value.ttsSource == OnlineVoiceCatalog.MINIMAX) {
            setTtsSource(TtsRouter.OFFLINE)
        }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_MINIMAX_TTS_KEY, trimmed)
        }
    }

    // --- GigaAM ASR (offline speech recognition) ---

    fun downloadAsrModel(spec: AsrModelSpec) = voiceModelDownloads.downloadAsr(spec)

    fun downloadLanguageAsrModel() {
        voiceModelDownloads.downloadAsr(AsrModelSpec.DEFAULT)
    }

    fun deleteLanguageAsrModel() {
        val state = _uiState.value
        val spec = AsrModelSpec.runnable { it.id in state.asrReady }
        voiceModelDownloads.deleteAsr(spec)
    }

    fun downloadVad() = voiceModelDownloads.downloadVad()

    /**
     * Close every downloadable gap for the selected language in one press — the recognition model
     * (which bundles the VAD), the standalone VAD only when no model download is pending, and the chosen
     * voice. The set of actions is driven by the SAME [languageNeeds] the granular rows use, so "download
     * all" never triggers anything those per-item buttons would not. The OpenRouter-key gap is a setting,
     * not a download, so it is intentionally skipped. Downloads are deduped inside [VoiceModelDownloads],
     * so an already-running one is left alone.
     */
    fun downloadAllVoiceModels() {
        val s = _uiState.value
        val language = VoiceLanguage.fromCode(s.voiceLanguage)
        val needs = languageNeeds(
            language = language,
            llmConfigured = s.agentConnConfigured,
            asrReady = s.asrReady,
            vadReady = s.vadReady,
            ttsSource = s.ttsSource,
            ttsVoice = s.ttsVoice,
            ttsReady = s.ttsReadyVoices,
        )
        val asrSpec = AsrModelSpec.DEFAULT
        if (LanguageNeed.RECOGNITION_MODEL in needs) {
            voiceModelDownloads.downloadAsr(asrSpec)
        } else if (LanguageNeed.SPEECH_DETECTOR in needs) {
            voiceModelDownloads.downloadVad()
        }
        if (LanguageNeed.VOICE in needs) {
            voiceModelDownloads.downloadTts(s.ttsVoice)
        }
        Log.i(TAG, "voice models: download-all triggered for $language needs=$needs")
    }

    // --- Voice agent (hidden) ---

    /**
     * Persists the agent's wake/display name into SharedPreferences("voice") under
     * "agent_name", same access pattern as setTtsEnabled/setTtsVoice, so
     * VoiceModule.provideAgentIdentity() can read it without querying Room.
     *
     * The name is also what the wake word is compiled from, so the row under the field re-renders on
     * every keystroke: the driver sees whether the word he is typing is one the model can be told to
     * listen for, before he closes the page and finds out by shouting at the dashboard.
     */
    fun setAgentName(name: String) {
        voiceSettings.setAgentName(name)
        val preview = wakePreview(voiceSettings.read())
        _uiState.update { it.copy(agentName = name, wakeWordFollowsName = preview.follows).withWakePreview(preview) }
    }

    /** 名字 → 唤醒词的预览。跟随关掉、名字为空或拼不出来时，[WakePhrasePreview.phrase] 是回退的预设词。 */
    private fun wakePreview(config: VoiceConfig): WakePhrasePreview {
        val preset = WakeWords.byId(config.wakeWordId).display
        if (!config.wakeWordFollowsName) {
            return WakePhrasePreview(false, preset, null, emptyList())
        }
        val name = config.agentName.trim()
        if (name.isEmpty()) return WakePhrasePreview(true, preset, WakePhraseError.BLANK, emptyList())
        return when (val compiled = WakePhraseCompiler.compile(name, wakeLexicon)) {
            is WakeCompile.Spelled -> WakePhrasePreview(true, compiled.phrase.display, null, emptyList())
            is WakeCompile.Unspelled -> WakePhrasePreview(true, preset, compiled.error, compiled.unknown)
        }
    }

    /**
     * Switches the agent's persona (spoken-reply style). Persists into
     * SharedPreferences("voice") under "agent_persona", same access pattern as
     * setAgentName, so VoiceModule.provideAgentIdentity() can read it without querying Room.
     */
    fun setAgentPersona(id: String) {
        _uiState.update { it.copy(agentPersona = id) }
        voiceSettings.setPersonaId(id)
    }

    /** Re-reads persona and seasonal unlock state when returning to Assistant settings after Year-in-Review. */
    fun refreshVoicePersonaState() {
        val persona = voiceSettings.read().personaId ?: AgentPersona.NAVIGATOR.id
        val unlocked = com.dika.app.voice.SeasonalPersonaUnlock.isUnlocked(appContext)
        _uiState.update { it.copy(agentPersona = persona, seasonalPersonasUnlocked = unlocked) }
    }

    /**
     * Switches the voice-assistant language, persists it to SharedPreferences("voice"), and
     * reconciles the offline voice and TTS source so the active voice can speak the new language.
     */
    fun setVoiceLanguage(code: String) = applyVoiceLanguageCore(code)

    private fun applyVoiceLanguageCore(code: String) {
        val target = VoiceLanguage.fromCode(code)
        val previous = VoiceLanguage.fromCode(_uiState.value.voiceLanguage)
        voiceSettings.setLanguage(target.code)
        if (target == previous) return
        _uiState.update { it.copy(voiceLanguage = target.code) }
        reconcileVoiceForLanguage(target)
        viewModelScope.launch(ioDispatcher) { runCatching { continuousAsr.warmUp() } }
    }

    private fun reconcileVoiceForLanguage(language: VoiceLanguage) {
        val state = _uiState.value
        val gender = if (state.agentGender == "f") VoiceGender.FEMALE else VoiceGender.MALE
        val currentVoice = TtsVoiceCatalog.byId(state.ttsVoice)
        val (nextVoice, nextSource) = AndroidSetupPresetRuntime.resolveVoiceForLanguage(
            target = language,
            gender = gender,
            currentVoice = currentVoice,
            currentSource = state.ttsSource,
            readyVoices = state.ttsReadyVoices,
        )
        if (nextVoice.id != currentVoice.id) {
            setTtsVoice(nextVoice.id)
        }
        if (nextSource != state.ttsSource) {
            setTtsSource(nextSource)
        }
    }

    /**
     * Switches the agent's gender ("m"/"f"). Persists into SharedPreferences("voice")
     * under "agent_gender", same access pattern as setAgentPersona. If the currently
     * selected TTS voice doesn't match the new gender, switches it to its counterpart
     * for the active voice language.
     */
    fun setAgentGender(gender: String) {
        _uiState.update { it.copy(agentGender = gender) }
        voiceSettings.setGender(if (gender == "f") VoiceGender.FEMALE else VoiceGender.MALE)
        val wantGender = if (gender == "f") VoiceGender.FEMALE else VoiceGender.MALE
        val currentVoice = TtsVoiceCatalog.byId(_uiState.value.ttsVoice)
        if (currentVoice.gender != wantGender) {
            val language = VoiceLanguage.fromCode(_uiState.value.voiceLanguage)
            setTtsVoice(TtsVoiceCatalog.counterpart(currentVoice, language).id)
        }
    }

    /**
     * Re-reads the driver facts the agent keeps in DriverMemory. The agent can remember or
     * forget things while Settings is closed, so the card asks for a fresh list on entry
     * instead of trusting what was loaded with the rest of the state.
     */
    fun refreshAgentMemory() {
        updateAgentMemoryState()
    }

    /** Drops everything the agent remembers: the long-term facts and today's exchanges alike.
     *  No confirmation: the driver can tell them to the agent again. */
    fun forgetAgentMemory() {
        driverMemory.forgetAll()
        dayMemory.forgetAll()
        _uiState.update {
            it.copy(
                agentMemoryFacts = emptyList(),
                agentMemorySlots = emptyMap(),
                agentMemoryEntries = emptyList(),
            )
        }
    }

    /** Drops one remembered fact: a single wrong fact should not cost the driver the whole list. */
    fun forgetAgentFact(fact: String) {
        driverMemory.forget(fact)
        updateAgentMemoryState()
    }

    fun addAgentFact(fact: String, slot: com.dika.voice.agent.DriverMemory.Slot? = null) {
        driverMemory.remember(fact, slot = slot)
        updateAgentMemoryState()
    }

    fun updateAgentFact(id: String, text: String) {
        driverMemory.remember(text, replaceId = id)
        updateAgentMemoryState()
    }

    fun forgetAgentFactById(id: String) {
        driverMemory.forgetById(id)
        updateAgentMemoryState()
    }

    fun clearAgentSlot(slot: com.dika.voice.agent.DriverMemory.Slot) {
        driverMemory.clearSlot(slot)
        updateAgentMemoryState()
    }

    private fun updateAgentMemoryState() {
        _uiState.update {
            it.copy(
                agentMemoryFacts = driverMemory.facts(),
                agentMemorySlots = driverMemory.slots(),
                agentMemoryEntries = driverMemory.entries(),
            )
        }
    }

    /**
     * Runs a canned prompt through the REAL agent pipeline (AgentOrchestrator, tools
     * included) so the timing matches actual voice usage, and reports wall time + answer.
     * One in-flight guard: a tap while already running is ignored.
     */
    fun testAgentModel() {
        if (_uiState.value.modelTestRunning) return
        _uiState.update { it.copy(modelTestRunning = true) }
        viewModelScope.launch {
            val modelLabel = llmConnectionResolver.primary()?.model?.ifBlank { "?" } ?: "?"
            val start = SystemClock.elapsedRealtime()
            val result = agentOrchestrator.ask(AGENT_TEST_PROMPT)
            val elapsedSec = (SystemClock.elapsedRealtime() - start) / 1000.0
            val text = when (result) {
                is AgentOutcome.Answer -> appStrings.get(
                    R.string.agent_test_model_result, modelLabel, elapsedSec, result.text.take(80)
                )
                AgentOutcome.Disabled -> appStrings.get(R.string.agent_test_model_disabled)
                is AgentOutcome.Error -> appStrings.get(
                    R.string.settings_error_with_message,
                    VoiceOverlayText.agentError(result.code, VoiceLanguage.fromCode(_uiState.value.voiceLanguage)),
                )
            }
            _uiState.update { it.copy(modelTestRunning = false, modelTestResult = text) }
        }
    }

    companion object {
        private const val TAG = "SettingsViewModel"
        /** Default for new users only: DeepSeek's fast general chat model, tuned for the voice path. */
        internal const val DEFAULT_OPENROUTER_MODEL = LlmConnectionResolver.DEFAULT_OPENROUTER_MODEL
        private const val PREVIEW_VOICE_TEXT =
            "Маршрут построен. Через двести метров поверните направо."
        private const val AGENT_TEST_PROMPT =
            "连接测试。调用工具 get_vehicle_state，用一个短句回答当前电池电量。"
    }

    fun startLogRecording() {
        viewModelScope.launch {
            // Status for a successful start (and for a stop, including the 2h auto-stop)
            // comes from the recorder state; only failures are reported here.
            when (val result = logRecorder.start { file -> dumpWriter.write(file, viewModelScope) }) {
                is LogRecorder.StartResult.Started, LogRecorder.StartResult.AlreadyRecording -> Unit
                LogRecorder.StartResult.NoStorage -> _uiState.update {
                    it.copy(logSaveStatus = appStrings.get(R.string.settings_log_error_no_fs_access))
                }
                is LogRecorder.StartResult.Failed -> _uiState.update {
                    it.copy(logSaveStatus = appStrings.get(R.string.settings_error_with_message, result.message))
                }
            }
        }
    }

    fun stopLogRecording() {
        viewModelScope.launch { logRecorder.stop() }
    }

    /**
     * Mirrors the recorder state into the UI: a ViewModel created after the app
     * window was closed picks up a recording that is still running, and a stop
     * (manual or the 2h auto-stop) reports the saved file from any instance.
     */
    private fun observeLogRecorder() {
        viewModelScope.launch {
            var first = true
            logRecorder.state.collect { state ->
                _uiState.update {
                    val status = when {
                        state.isRecording -> appStrings.get(
                            R.string.settings_log_recording_started, state.filePath ?: "?"
                        )
                        // A fresh ViewModel must not surface the result of a recording
                        // the user stopped long ago.
                        first -> it.logSaveStatus
                        else -> state.lastStopped?.let { stopped ->
                            appStrings.get(R.string.settings_log_saved, stopped.path, stopped.sizeKb)
                        } ?: it.logSaveStatus
                    }
                    val path = state.lastStopped?.path
                    it.copy(
                        isRecordingLogs = state.isRecording,
                        logSaveStatus = status,
                        lastLogPath = path,
                    )
                }
                first = false
            }
        }
    }

    /** Mirrors the uploader's state and status lines (manual button and automatic path alike). */
    private fun observeLogUploader() {
        viewModelScope.launch {
            logUploader.sending.collect { sending -> _uiState.update { it.copy(logUploading = sending) } }
        }
        viewModelScope.launch {
            logUploader.results.collect { result ->
                val status = when (result) {
                    is LogUploadResult.Uploaded ->
                        appStrings.get(R.string.settings_log_uploaded, result.url)
                    is LogUploadResult.Failed ->
                        appStrings.get(R.string.settings_log_upload_failed, result.reason)
                    LogUploadResult.TooLarge ->
                        appStrings.get(
                            R.string.settings_log_upload_too_big,
                            (LogUploader.MAX_UPLOAD_BYTES / (1024L * 1024L)).toInt(),
                        )
                    LogUploadResult.Missing -> appStrings.get(R.string.settings_log_upload_missing)
                }
                _uiState.update { it.copy(logUploadStatus = status) }
            }
        }
    }

    /** The saved-log button: the system share sheet (#380). */
    fun sendLog() {
        val path = _uiState.value.lastLogPath ?: return
        try {
            shareFile(File(path), "text/plain")
        } catch (e: Exception) {
            Log.w(TAG, "log share failed: ${e.javaClass.simpleName}")
            _uiState.update { it.copy(logSaveStatus = appStrings.get(R.string.settings_error_with_message, e.message ?: "?")) }
        }
    }

    /**
     * Uploads the newest recorded log to debug.cosvast.com once per tap. Uses the in-session last
     * stop when present, else the newest `dika_logs_*.txt` on disk (same fallback as USB export/QR).
     */
    fun uploadLog() {
        if (_uiState.value.logUploading) return
        _uiState.update {
            it.copy(
                logUploading = true,
                logUploadStatus = appStrings.get(R.string.settings_log_upload_working),
            )
        }
        viewModelScope.launch {
            try {
                val file = _uiState.value.lastLogPath?.let(::File)
                    ?: withContext(Dispatchers.IO) {
                        LogRecorder.findLatestLogFile(LogRecorder.candidateDirs(appContext))
                    }
                if (file == null || !file.isFile || file.length() <= 0L) {
                    _uiState.update {
                        it.copy(logUploadStatus = appStrings.get(R.string.settings_log_upload_missing))
                    }
                    return@launch
                }
                logUploader.upload(file)
            } finally {
                _uiState.update { it.copy(logUploading = logUploader.sending.value) }
            }
        }
    }

    // No setLogAutoUpload(): the row was dropped from Settings. The key is still written by a restored
    // backup or adb, and read by DiagnosticsConsent at every app start, which is what keeps a unit
    // that opted out in an earlier version opted out.

    /**
     * Copy the latest recorded diagnostic log onto a USB volume so the driver can carry it off the
     * head unit without a file manager or a share sheet. Best effort — a removable volume may be
     * read-only to us depending on the firmware mount, and the hint says which case happened. The
     * source is the in-session last stop when present, else the newest `dika_logs_*.txt` on disk
     * (a reopened screen has no in-session path, exactly like the QR download resolves it).
     */
    fun exportLogToUsb() {
        if (_uiState.value.usbExportBusy) return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update {
                it.copy(usbExportBusy = true, usbExportStatus = appStrings.get(R.string.settings_usb_export_working))
            }
            val result = runCatching {
                val source = _uiState.value.lastLogPath?.let(::File)
                    ?: LogRecorder.findLatestLogFile(LogRecorder.candidateDirs(appContext))
                UsbStorageExporter().export(source)
            }
            result.onSuccess { r ->
                Log.i(TAG, "usb export: status=${r.status} volumes=${r.volumeNames} paths=${r.paths}")
                val text = when (r.status) {
                    UsbStorageExporter.Status.Copied ->
                        appStrings.get(R.string.settings_usb_export_saved, r.paths.first())
                    UsbStorageExporter.Status.NoLog -> appStrings.get(R.string.settings_usb_export_no_log)
                    UsbStorageExporter.Status.NoVolume -> appStrings.get(R.string.settings_usb_export_no_volume)
                    UsbStorageExporter.Status.NotWritable -> appStrings.get(R.string.settings_usb_export_not_writable)
                    UsbStorageExporter.Status.CopyFailed -> appStrings.get(R.string.settings_usb_export_failed)
                }
                _uiState.update { it.copy(usbExportBusy = false, usbExportStatus = text) }
            }.onFailure { e ->
                Log.w(TAG, "usb export failed: ${e.javaClass.simpleName}: ${e.message}")
                _uiState.update {
                    it.copy(
                        usbExportBusy = false,
                        usbExportStatus = appStrings.get(R.string.settings_error_with_message, e.message ?: "?"),
                    )
                }
            }
        }
    }

    fun showUpdateDialog() {
        _uiState.update { it.copy(showUpdateDialog = true, updateDialogState = UpdateState.Idle) }
    }

    fun hideUpdateDialog() {
        // Cancel any in-flight download so the progress callback stops re-emitting
        // Downloading (which reopened the dialog) and the finished download no longer
        // fires the system install prompt after the user closed it (issue #23).
        downloadJob?.cancel()
        downloadJob = null
        _uiState.update { it.copy(showUpdateDialog = false, updateDialogState = UpdateState.Idle) }
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        UpdateChecker.setAutoCheckEnabled(appContext, enabled)
        _uiState.update { it.copy(autoCheckUpdates = enabled) }
    }

    /** Check for app updates on GitHub. */
    fun checkForUpdate() {
        viewModelScope.launch {
            _uiState.update { it.copy(updateDialogState = UpdateState.Checking) }
            try {
                val update = updateChecker.checkForUpdate(appContext, forceCheck = true)
                if (update != null) {
                    _uiState.update {
                        it.copy(
                            updateDialogState = UpdateState.Available(
                                version = update.version,
                                notes = update.releaseNotes ?: ""
                            )
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            updateDialogState = UpdateState.UpToDate
                        )
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        updateDialogState = UpdateState.Error(
                            e.message ?: appStrings.get(R.string.settings_update_unknown_error),
                        )
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Config backup / restore
    // -------------------------------------------------------------------------

    /**
     * «Сохранить конфигурацию» (#238): exports [parts] to Download. The choice is remembered for the
     * next save. Errors go to configStatus.
     */
    fun saveConfiguration(parts: Set<BackupPart>) {
        if (parts.isEmpty() || _uiState.value.restoreInProgress || _uiState.value.presetInProgress) return
        _uiState.update { it.copy(manualBackupParts = parts, restoreInProgress = true) }
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(configStatus = appStrings.get(R.string.settings_export_in_progress)) }
            try {
                settingsRepository.setManualBackupParts(parts)
                val file = AutoBackupRunner(backupManager, settingsRepository).saveManual(parts)
                // The «Поделиться» dialog shows the saved file instead of the status line.
                _uiState.update { it.copy(configStatus = null, savedBackup = SavedBackup(file)) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(configStatus = appStrings.get(R.string.settings_error_with_message, e.message ?: "?"))
                }
            } finally {
                _uiState.update { it.copy(restoreInProgress = false) }
            }
        }
    }

    /** Export zips found in the public Download folder, newest first. */
    /** Lists the backups off the main thread (a scan of the whole Download folder), then opens the picker. */
    // Scan behind the picker: repeated taps don't start a second one, and a closed picker
    // must not be reopened by a late result.
    private var restoreScanJob: Job? = null

    // Test seam: tests swap it for a test dispatcher so the restore scan runs on virtual time.
    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    fun openRestorePicker() {
        if (_uiState.value.restoreInProgress || _uiState.value.presetInProgress || restoreScanJob?.isActive == true) {
            return
        }
        restoreScanJob = viewModelScope.launch(ioDispatcher) {
            val files = backupManager.listBackups()
            ensureActive()
            _uiState.update { it.copy(restoreCandidates = files) }
        }
    }

    fun closeRestorePicker() {
        restoreScanJob?.cancel()
        _uiState.update { it.copy(restoreCandidates = null) }
    }

    /** A file tapped in the picker: reads the parts its manifest lists, then opens «Что восстановить». */
    fun pickRestoreFile(file: File) {
        closeRestorePicker()
        viewModelScope.launch(ioDispatcher) {
            try {
                val parts = backupManager.archiveParts(file)
                _uiState.update { it.copy(restoreChoice = RestoreChoice(file, parts)) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(configStatus = appStrings.get(R.string.settings_error_with_message, e.message ?: "?"))
                }
            }
        }
    }

    fun dismissRestoreChoice() {
        _uiState.update { it.copy(restoreChoice = null) }
    }

    /**
     * Restore [parts] of the app state from a user-picked backup zip.
     * On success the process is immediately restarted so Room re-opens the replaced DB.
     * On failure configStatus is set to the error message.
     */
    fun restoreConfig(file: File, parts: Set<BackupPart>) {
        // One restore at a time: a second one would run over the first one's temp files.
        if (_uiState.value.restoreInProgress || _uiState.value.presetInProgress) return
        restoreScanJob?.cancel()
        _uiState.update { it.copy(restoreChoice = null, restoreInProgress = true) }
        viewModelScope.launch(ioDispatcher) {
            _uiState.update { it.copy(configStatus = appStrings.get(R.string.settings_restore_in_progress)) }
            try {
                backupManager.restore(file, parts)
                restartApp()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(configStatus = appStrings.get(R.string.settings_error_with_message, e.message ?: "?"))
                }
            } finally {
                _uiState.update { it.copy(restoreInProgress = false) }
            }
        }
    }

    /** «Поделиться» in the dialog after a manual export (#237). */
    fun shareExportedBackup() {
        val file = _uiState.value.savedBackup?.file ?: return
        _uiState.update { it.copy(savedBackup = null) }
        try {
            shareFile(file, "application/zip")
        } catch (e: Exception) {
            _uiState.update {
                it.copy(configStatus = appStrings.get(R.string.settings_error_with_message, e.message ?: "?"))
            }
        }
    }

    fun dismissExportedBackup() {
        _uiState.update { it.copy(savedBackup = null) }
    }

    // -------------------------------------------------------------------------
    // Setup presets (dika_setup_*.json)
    // -------------------------------------------------------------------------

    private var presetScanJob: Job? = null
    private var presetPickJob: Job? = null

    // Test seams: tests swap applier/directory so export, scan, preview, and apply stay hermetic.
    internal var presetApplierFactory: (() -> SetupPresetApplier)? = null
    internal var presetDownloadDir: File =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    private fun createPresetApplier(): SetupPresetApplier {
        presetApplierFactory?.let { return it() }
        val entryPoint = EntryPointAccessors.fromApplication(appContext, ClusterEntryPoint::class.java)
        return SetupPresetApplier(
            AndroidSetupPresetRuntime(
                context = appContext,
                settingsRepository = settingsRepository,
                localePreferences = localePreferences,
                hudController = entryPoint.hudController(),
                splitPreferences = splitPreferences,
                adbRestoreManager = entryPoint.adbRestoreManager(),
                helperClient = helperClient,
                helperBootstrap = helperBootstrap,
                ttsEngine = ttsEngine,
                voiceSettings = voiceSettings,
                readyTtsVoicesProvider = { _uiState.value.ttsReadyVoices },
                onAppLanguageChanged = { lang -> _appLanguage.value = lang },
                onFontScaleChanged = { scale -> _fontScale.value = scale },
                onVoiceLanguageChanged = { code -> applyVoiceLanguageCore(code) },
                onAgentGenderChanged = { gender -> setAgentGender(gender) },
            ),
        )
    }

    fun saveSetupPreset(name: String) {
        if (_uiState.value.presetInProgress || _uiState.value.restoreInProgress) return
        _uiState.update { it.copy(presetInProgress = true, presetStatus = null) }
        viewModelScope.launch(ioDispatcher) {
            try {
                val preset = createPresetApplier().exportCurrent(name.trim())
                val file = SetupPresetFiles.writeTo(presetDownloadDir, preset, getVersion())
                _uiState.update { it.copy(savedPresetFile = file, presetInProgress = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        presetStatus = appStrings.get(R.string.settings_error_with_message, e.message ?: "?"),
                        presetInProgress = false,
                    )
                }
            }
        }
    }

    fun shareExportedPreset() {
        val file = _uiState.value.savedPresetFile ?: return
        _uiState.update { it.copy(savedPresetFile = null) }
        try {
            shareFile(file, "application/json")
        } catch (e: Exception) {
            _uiState.update {
                it.copy(presetStatus = appStrings.get(R.string.settings_error_with_message, e.message ?: "?"))
            }
        }
    }

    fun dismissExportedPreset() {
        _uiState.update { it.copy(savedPresetFile = null) }
    }

    fun openPresetPicker() {
        if (_uiState.value.presetInProgress || _uiState.value.restoreInProgress || presetScanJob?.isActive == true) {
            return
        }
        presetScanJob = viewModelScope.launch(ioDispatcher) {
            val files = SetupPresetFiles.listPresetFiles(presetDownloadDir)
            ensureActive()
            _uiState.update { it.copy(presetCandidates = files, presetPickError = null) }
        }
    }

    fun closePresetPicker() {
        presetScanJob?.cancel()
        presetPickJob?.cancel()
        _uiState.update { it.copy(presetCandidates = null, presetPickError = null) }
    }

    fun pickPresetFile(file: File) {
        if (_uiState.value.presetInProgress || _uiState.value.restoreInProgress) return
        presetPickJob?.cancel()
        presetPickJob = viewModelScope.launch(ioDispatcher) {
            val text = try {
                SetupPresetFiles.readLimited(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                _uiState.update {
                    it.copy(presetPickError = appStrings.get(R.string.settings_error_with_message, e.message ?: "?"))
                }
                return@launch
            }
            ensureActive()
            if (text == null) {
                _uiState.update {
                    it.copy(presetPickError = appStrings.get(R.string.settings_preset_error_too_large))
                }
                return@launch
            }
            handlePresetText(text)
        }
    }

    private suspend fun handlePresetText(text: String) {
        when (val parsed = SetupPresetCodec.parse(text)) {
            SetupPresetParseResult.Invalid -> {
                currentCoroutineContext().ensureActive()
                _uiState.update {
                    it.copy(presetPickError = appStrings.get(R.string.settings_preset_error_invalid))
                }
            }
            SetupPresetParseResult.NewerVersion -> {
                currentCoroutineContext().ensureActive()
                _uiState.update {
                    it.copy(presetPickError = appStrings.get(R.string.settings_preset_error_newer_version))
                }
            }
            is SetupPresetParseResult.Ok -> {
                val preview = try {
                    createPresetApplier().preview(parsed.preset)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    _uiState.update {
                        it.copy(
                            presetPickError = appStrings.get(
                                R.string.settings_error_with_message,
                                e.message ?: "?",
                            ),
                        )
                    }
                    return
                }
                currentCoroutineContext().ensureActive()
                _uiState.update {
                    it.copy(presetCandidates = null, presetPickError = null, presetPreview = preview)
                }
            }
        }
    }

    fun dismissPresetPreview() {
        _uiState.update { it.copy(presetPreview = null) }
    }

    fun applySetupPreset() {
        if (_uiState.value.presetInProgress || _uiState.value.restoreInProgress) return
        val preview = _uiState.value.presetPreview ?: return
        _uiState.update { it.copy(presetPreview = null, presetInProgress = true, presetStatus = null) }
        viewModelScope.launch(ioDispatcher) {
            try {
                val applied = createPresetApplier().apply(preview)
                loadSettings()
                loadSettingsJob?.join()
                _uiState.update {
                    it.copy(
                        autoCheckUpdates = UpdateChecker.isAutoCheckEnabled(appContext),
                        presetInProgress = false,
                        presetApplyEpoch = it.presetApplyEpoch + 1,
                        presetStatus = appStrings.get(R.string.settings_preset_applied, applied),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loadSettings()
                loadSettingsJob?.join()
                _uiState.update {
                    it.copy(
                        autoCheckUpdates = UpdateChecker.isAutoCheckEnabled(appContext),
                        presetInProgress = false,
                        presetApplyEpoch = it.presetApplyEpoch + 1,
                        presetStatus = appStrings.get(R.string.settings_error_with_message, e.message ?: "?"),
                    )
                }
            }
        }
    }

    /** Standard ACTION_SEND share sheet for a file in Download (or the app's external files). */
    private fun shareFile(file: File, mime: String) {
        val uri = FileProvider.getUriForFile(
            appContext, "${appContext.packageName}.fileprovider", file,
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, null).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(chooser)
    }

    // -------------------------------------------------------------------------
    // Automatic backup (#237)
    // -------------------------------------------------------------------------

    /** Mirrors period and last run live so the status follows the worker. */
    private fun observeAutoBackup() {
        viewModelScope.launch {
            val manualParts = settingsRepository.getManualBackupParts()
            _uiState.update { it.copy(manualBackupParts = manualParts) }
            combine(
                settingsRepository.observeAutoBackupPeriod(),
                settingsRepository.observeAutoBackupLastTs(),
                settingsRepository.observeAutoBackupLastResult(),
                settingsRepository.observeAutoBackupParts(),
            ) { period, lastTs, lastResult, parts ->
                { s: SettingsUiState ->
                    s.copy(
                        autoBackupPeriod = period,
                        autoBackupLastTs = lastTs,
                        autoBackupLastResult = lastResult,
                        autoBackupParts = parts,
                    )
                }
            }.collect { apply -> _uiState.update(apply) }
        }
    }

    fun setAutoBackupPeriod(period: AutoBackupPeriod) {
        _uiState.update { it.copy(autoBackupPeriod = period) }
        if (period == AutoBackupPeriod.OFF) autoBackupScheduler.cancelScheduled(appContext)
        viewModelScope.launch { settingsRepository.setAutoBackupPeriod(period) }
    }

    /** A part chip under the period chips; the last checked part cannot be unchecked. */
    fun toggleAutoBackupPart(part: BackupPart) {
        val parts = _uiState.value.autoBackupParts.let { if (part in it) it - part else it + part }
        if (parts.isEmpty()) return
        _uiState.update { it.copy(autoBackupParts = parts) }
        viewModelScope.launch { settingsRepository.setAutoBackupParts(parts) }
    }

    /**
     * Reflects all static int/long constants out of the BYD SDK fid classes via the helper
     * daemon, writes the result to the public Download/fid-dump-<timestamp>.txt, prepends a
     * 3-line header, then fires the standard ACTION_SEND share sheet.
     *
     * The folder is public (W6-F4) because the previous private filesDir target was reachable
     * neither by a file manager nor by `adb pull`, so users could not hand the dump over.
     *
     * Privacy: NO automatic upload, NO background collection. The dump contains only SDK
     * constant names/values; no VIN, no location, no personal data. The file leaves the
     * device only through the user-driven share sheet.
     */
    fun dumpFids() {
        // Compute the locale-aware context on the calling thread (Main) before switching to IO.
        // This avoids thread-specific Robolectric issues and is cheap (createConfigurationContext).
        val lc = appContext.appLocalizedContext()
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(fidDumpStatus = lc.getString(R.string.settings_fid_dump_in_progress)) }
            // C-3: ensure fresh daemon so old-format TX_DUMP_FIDS replies are never encountered.
            helperBootstrap.ensureRunning()
            val dumpResult = helperClient.dumpFids()
            val dump: String = when (dumpResult) {
                is DumpFidsResult.BinderAbsent -> {
                    _uiState.update {
                        it.copy(fidDumpStatus = lc.getString(
                            R.string.settings_error_with_message,
                            lc.getString(R.string.settings_fid_dump_error_unavailable),
                        ))
                    }
                    return@launch
                }
                is DumpFidsResult.ReadError -> {
                    _uiState.update {
                        it.copy(fidDumpStatus = lc.getString(
                            R.string.settings_error_with_message,
                            lc.getString(R.string.settings_fid_dump_error_read, dumpResult.detail),
                        ))
                    }
                    return@launch
                }
                is DumpFidsResult.Success -> dumpResult.dump
            }
            if (dump.isBlank()) {
                _uiState.update { it.copy(fidDumpStatus = lc.getString(R.string.settings_fid_dump_empty)) }
                return@launch
            }
            try {
                val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val fileName = "fid-dump-$timestamp.txt"
                // Same candidate chain and same target folder as startLogRecording(): straight
                // into the public Download, no subfolder — CSV export, config backup and the APK
                // update all land there too.
                val dir = listOfNotNull(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    File("/storage/emulated/0/Download"),
                    appContext.getExternalFilesDir(null),
                ).firstOrNull { (it.isDirectory || it.mkdirs()) && it.canWrite() }
                if (dir == null) {
                    _uiState.update { it.copy(fidDumpStatus = lc.getString(R.string.settings_log_error_no_fs_access)) }
                    return@launch
                }
                // Keep only the most recent dump so a share still reading the previous URI
                // can finish; the new file makes it the second, giving a two-file rolling window.
                dir.listFiles { _, name -> name.startsWith("fid-dump-") && name.endsWith(".txt") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(1)
                    ?.forEach { it.delete() }
                val file = File(dir, fileName)
                file.bufferedWriter().use { out ->
                    val pi = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
                    val vName = pi.versionName ?: "?"
                    val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                        pi.longVersionCode.toString()
                    else
                        @Suppress("DEPRECATION") pi.versionCode.toString()
                    val model = Build.MODEL
                    val buildId = Build.DISPLAY
                    val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
                    out.appendLine("DiKa $vName ($vCode), $date")
                    out.appendLine("model: $model  build: $buildId")
                    out.appendLine("---")
                    out.append(dump)
                }
                shareFile(file, "text/plain")
                // Show the path the user actually sees in a file manager (storage root stripped),
                // e.g. "Download/fid-dump-20260729-120000.txt".
                val storageRoot = Environment.getExternalStorageDirectory()?.absolutePath
                val visiblePath = file.absolutePath.let { path ->
                    if (storageRoot != null && path.startsWith(storageRoot))
                        path.removePrefix(storageRoot).trimStart('/')
                    else
                        path
                }
                _uiState.update { it.copy(fidDumpStatus = lc.getString(R.string.settings_fid_dump_saved, visiblePath)) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(fidDumpStatus = lc.getString(R.string.settings_error_with_message, e.message ?: "?"))
                }
            }
        }
    }

    /**
     * Relaunch the app from scratch so Room re-opens the freshly restored DB file.
     * FLAG_ACTIVITY_CLEAR_TASK terminates all existing activities before the new launch.
     */
    private fun restartApp() {
        val intent = appContext.packageManager
            .getLaunchIntentForPackage(appContext.packageName)
            ?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
        if (intent != null) {
            appContext.startActivity(intent)
        }
        Runtime.getRuntime().exit(0)
    }

    fun downloadUpdate() {
        downloadJob = viewModelScope.launch {
            try {
                val update = updateChecker.checkForUpdate(appContext, forceCheck = true)
                if (update != null) {
                    _uiState.update {
                        it.copy(updateDialogState = UpdateState.Downloading(update.version, appStrings.get(R.string.update_downloading_start)))
                    }
                    updateChecker.downloadAndInstall(appContext, update) { progress ->
                        // Ignore late progress after the job was cancelled (Close pressed)
                        // so a closed dialog is never resurrected.
                        if (isActive) {
                            _uiState.update {
                                it.copy(updateDialogState = UpdateState.Downloading(update.version, progress))
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e // cooperative cancellation from hideUpdateDialog(); not an error
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        updateDialogState = UpdateState.Error(
                            e.message ?: appStrings.get(R.string.settings_update_download_failed),
                        ),
                    )
                }
            }
        }
    }
}

/** Localized text for the stored auto backup result key (see [AutoBackupRunner] RESULT_*). */
internal fun autoBackupResultText(context: Context, key: String): String = when (key) {
    AutoBackupRunner.RESULT_LOCAL_ONLY -> context.getString(R.string.settings_auto_backup_result_local_only)
    AutoBackupRunner.RESULT_EXPORT_ERROR -> context.getString(R.string.settings_auto_backup_result_export_error)
    else -> key
}
