package com.dika.app.ui.settings

import com.dika.app.car.AppCarProfileSource
import com.dika.voice.session.VoiceJournal
import com.dika.voice.session.VoiceJournalEntry

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.core.AgentOutcome
import com.dika.app.agent.CheckStatus
import com.dika.voice.agent.LlmConnection
import com.dika.app.agent.LlmConnectionCheck
import com.dika.app.agent.LlmConnectionResolver
import com.dika.app.data.backup.BackupManager
import com.dika.app.data.local.EnergyDataReader
import com.dika.app.data.local.HistoryImporter
import com.dika.app.data.local.LocalePreferences
import com.dika.app.data.local.dao.ChargeDao
import com.dika.app.data.local.dao.ChargeSummary
import com.dika.app.data.local.dao.IdleDrainDao
import com.dika.app.data.local.dao.SettingsDao
import com.dika.app.data.local.dao.TripDao
import com.dika.app.data.local.dao.TripPointDao
import com.dika.app.data.local.dao.TripCounterStats
import com.dika.app.data.local.dao.TripSummary
import com.dika.app.data.local.dao.TripTombstoneDao
import com.dika.app.data.local.database.AppDatabase
import com.dika.app.data.local.entity.ChargeEntity
import com.dika.app.data.local.entity.IdleDrainEntity
import com.dika.app.data.local.entity.SettingEntity
import com.dika.app.data.local.entity.TripEntity
import com.dika.app.data.local.entity.TripPointEntity
import com.dika.app.data.remote.InsightsManager
import com.dika.app.data.remote.OpenRouterClient
import com.dika.app.data.remote.OpenRouterModel
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.data.repository.TripRepository
import com.dika.app.data.vehicle.HelperBootstrap
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.data.vehicle.SeatChannelStore
import com.dika.app.service.UpdateChecker
import com.dika.voice.tts.TtsModelManager
import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.tts.TtsEngine
import com.dika.voice.agent.DriverMemory
import com.dika.voice.agent.DayMemory
import com.dika.voice.agent.LlmHttpException

/**
 * Wave J: connection state, selectors and the "Проверить" (test connection) action on
 * [SettingsViewModel]. Setup mirrors [SettingsViewModelTest]'s Robolectric/mockk factory.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SettingsViewModelConnectionsTest {

    private val testDispatcher = StandardTestDispatcher()
    private val seatChannelStore: SeatChannelStore = mockk(relaxed = true)
    private val windowChannelStore: com.dika.app.data.vehicle.WindowChannelStore = mockk(relaxed = true)
    private val helperClient: HelperClient = mockk(relaxed = true)
    private val helperBootstrap: HelperBootstrap = mockk(relaxed = true)
    private val agentOrchestrator: AgentOrchestrator = mockk(relaxed = true)
    private val llmConnectionResolver: LlmConnectionResolver = mockk(relaxed = true)
    private val openRouterClient: OpenRouterClient = mockk(relaxed = true)

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        // The bare test Application does not run the app's locale bootstrap: pin the language the assertions read.
        LocalePreferences(ApplicationProvider.getApplicationContext<Context>()).setLanguage("en")
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // --- Fake DAOs (mirrors SettingsViewModelTest) ---

    private class FakeSettingsDao : SettingsDao {
        val map = mutableMapOf<String, String>()
        override suspend fun get(key: String): String? = map[key]
        override suspend fun getMany(keys: List<String>): List<SettingEntity> =
            keys.mapNotNull { k -> map[k]?.let { SettingEntity(k, it) } }
        override fun observe(key: String): Flow<String?> = flowOf(map[key])
        override suspend fun set(entity: SettingEntity) { map[entity.key] = entity.value ?: "" }
        override suspend fun setAll(settings: List<SettingEntity>) { settings.forEach { set(it) } }
    }

    private class StubTripDao : TripDao {
        override suspend fun insert(trip: TripEntity): Long = 0L
        override suspend fun update(trip: TripEntity) {}
        override fun getAll(): Flow<List<TripEntity>> = flowOf(emptyList())
        override suspend fun getById(id: Long): TripEntity? = null
        override fun getByDateRange(from: Long, to: Long): Flow<List<TripEntity>> = flowOf(emptyList())
        override fun getRecent(limit: Int): Flow<List<TripEntity>> = flowOf(emptyList())
        override suspend fun getCount(): Int = 0
        override suspend fun getByBydId(bydId: Long): TripEntity? = null
        override suspend fun getTripsWithoutCost(): List<TripEntity> = emptyList()
        override suspend fun getEnergyDataTripsWithoutCounters(sinceTs: Long): List<TripEntity> = emptyList()
        override suspend fun getHybridTripsWithoutCost(): List<TripEntity> = emptyList()
        override suspend fun getPeriodSummary(from: Long, to: Long): TripSummary = TripSummary(0.0, 0.0)
        override suspend fun getLiveTrips(): List<TripEntity> = emptyList()
        override suspend fun getSameTripByTime(startTs: Long, windowMs: Long): TripEntity? = null
        override suspend fun getAllSnapshot(): List<TripEntity> = emptyList()
        override suspend fun unlinkBydId(id: Long, bydId: Long): Int = 0
        override suspend fun getWithEnergyInRange(from: Long, to: Long): List<TripEntity> = emptyList()
        override suspend fun deleteById(id: Long) {}
        override suspend fun deleteZeroKmTrips(): Int = 0
        override suspend fun fillOdometerIfEmpty(id: Long, startKm: Double?, endKm: Double?): Int = 0
        override suspend fun getRecentForEma(limit: Int): List<TripEntity> = emptyList()
        override suspend fun getRecentForEmaFiltered(minKm: Double, limit: Int): List<TripEntity> = emptyList()
        override fun observeCounterStats(from: Long, sessionStart: Long): Flow<TripCounterStats> = flowOf(TripCounterStats(0.0, 0.0, 0.0, 0.0, 0.0, 0, 0L, 0.0, 0.0, 0L, 0, 0.0, 0.0, 0L))
        override fun observeHasDrivingTripInRange(from: Long, to: Long, minKm: Double, maxKm: Double): Flow<Boolean> = flowOf(false)
    }

    private class StubTripPointDao : TripPointDao {
        override suspend fun insertAll(points: List<TripPointEntity>) {}
        override suspend fun getByTripId(tripId: Long): List<TripPointEntity> = emptyList()
        override suspend fun getCount(): Int = 0
        override suspend fun thinOldPoints(cutoff: Long, intervalMs: Long): Int = 0
        override suspend fun attachToTrip(tripId: Long, from: Long, to: Long): Int = 0
        override suspend fun deleteByTripId(tripId: Long): Int = 0
    }

    private class StubChargeDao : ChargeDao {
        override suspend fun insert(charge: ChargeEntity): Long = 0L
        override suspend fun update(charge: ChargeEntity) {}
        override fun getAll(): Flow<List<ChargeEntity>> = flowOf(emptyList())
        override suspend fun getById(id: Long): ChargeEntity? = null
        override fun getByDateRange(from: Long, to: Long): Flow<List<ChargeEntity>> = flowOf(emptyList())
        override suspend fun getPeriodSummary(from: Long, to: Long): ChargeSummary = ChargeSummary(0, 0.0, 0.0)
        override suspend fun getAllAutoserviceCharges(): List<ChargeEntity> = emptyList()
        override suspend fun hasLegacyCharges(): Boolean = false
        override suspend fun deleteEmpty(): Int = 0
        override suspend fun getCompletedSince(since: Long): List<ChargeEntity> = emptyList()
        override suspend fun getInRangeAsc(from: Long, to: Long): List<ChargeEntity> = emptyList()
        override suspend fun getCompletedForPricing(until: Long): List<ChargeEntity> = emptyList()
        override suspend fun getWithMeterReading(): List<ChargeEntity> = emptyList()
        override suspend fun deletePhantomAutoserviceRows(): Int = 0
        override suspend fun delete(charge: ChargeEntity) {}
    }

    private class StubIdleDrainDao : IdleDrainDao {
        override suspend fun insert(drain: IdleDrainEntity): Long = 0L
        override suspend fun update(drain: IdleDrainEntity) {}
        override suspend fun getCount(): Int = 0
        override suspend fun getAll(): List<IdleDrainEntity> = emptyList()
        override suspend fun deleteAll() {}
        override suspend fun getKwhSince(since: Long): Double = 0.0
        override suspend fun getHoursSince(since: Long): Double = 0.0
        override suspend fun getKwhBetween(from: Long, to: Long): Double = 0.0
        override suspend fun getSince(since: Long): List<IdleDrainEntity> = emptyList()
    }

    // --- Factory ---

    private lateinit var settingsDao: FakeSettingsDao
    private lateinit var settingsRepo: SettingsRepository

    private fun buildViewModel(
        useRealResolver: Boolean = false,
        ttsModelManager: TtsModelManager = mockk(relaxed = true),
    ): SettingsViewModel {
        val ctx: Context = ApplicationProvider.getApplicationContext()

        settingsDao = FakeSettingsDao()
        settingsRepo = SettingsRepository(settingsDao, mockk<LocalePreferences>(relaxed = true))
        val activeResolver = if (useRealResolver) LlmConnectionResolver(settingsRepo) else llmConnectionResolver

        val tripDao = StubTripDao()
        val tripPointDao = StubTripPointDao()
        val tripRepo = TripRepository(tripDao, tripPointDao, mockk<TripTombstoneDao>(relaxed = true), mockk<AppDatabase>(relaxed = true))

        val chargeDao = StubChargeDao()
        val idleDrainDao = StubIdleDrainDao()

        val httpClient = OkHttpClient()
        val energyReader = EnergyDataReader(ctx)
        val historyImporter = HistoryImporter(
            ctx, energyReader, tripRepo, tripDao, tripPointDao, idleDrainDao,
            settingsRepo, com.dika.app.data.repository.LastSessionRepository(ctx),
            mockk<TripTombstoneDao>(relaxed = true), mockk(relaxed = true),
            com.dika.app.data.repository.OdometerMarks(ctx),
            com.dika.app.data.nativestack.kindMonitor(), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true),
        )

        val insightsClient = OpenRouterClient(httpClient)
        val insightsManager = InsightsManager(ctx, insightsClient, tripDao, idleDrainDao, chargeDao, settingsRepo)

        val backupManager = mockk<BackupManager>(relaxed = true)
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val gigaAmModelManager = mockk<com.dika.voice.asr.AsrModelManager>(relaxed = true)
        val continuousAsr = mockk<com.dika.voice.asr.ContinuousAsr>(relaxed = true)
        val voiceModelDownloads = com.dika.app.voice.VoiceModelDownloads(
            tts = ttsModelManager,
            gigaAm = gigaAmModelManager,
            continuousAsr = continuousAsr,
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + testDispatcher),
        )

        // Real recorder with an exec seam that would blow up: these tests never record.
        val logRecorder = com.dika.app.diagnostics.LogRecorder(ctx) {
            throw UnsupportedOperationException("no logcat in tests")
        }
        val localePreferences = LocalePreferences(ctx)
        val energyDataDeadDetector: com.dika.app.data.local.EnergyDataDeadDetector = mockk(relaxed = true)
        val splitPreferences: com.dika.app.split.SplitPreferences = mockk(relaxed = true)
        val ruleDao: com.dika.app.data.local.dao.RuleDao = mockk(relaxed = true)
        val costCalculator: com.dika.app.domain.cost.CostCalculator = mockk(relaxed = true)
        val adbVerdictMonitor: com.dika.app.data.autoservice.AdbVerdictMonitor = mockk(relaxed = true) {
            io.mockk.every { verdict } returns kotlinx.coroutines.flow.MutableStateFlow(null)
            io.mockk.every { checking } returns kotlinx.coroutines.flow.MutableStateFlow(false)
        }
        val vehicleKindMonitor: com.dika.app.data.nativestack.VehicleKindMonitor = mockk(relaxed = true)
        val dumpWriter = DiagnosticDumpWriter(
            appContext = ctx,
            settingsRepository = settingsRepo,
            historyImporter = historyImporter,
            localePreferences = localePreferences,
            chargingStateStore = com.dika.app.data.charging.ChargingStateStore(settingsRepo),
            catchUpJournal = com.dika.app.data.charging.CatchUpJournal(settingsRepo),
            windowChannelStore = windowChannelStore,
            helperClient = helperClient,
            helperBootstrap = helperBootstrap,
            llmConnectionResolver = activeResolver,
            energyDataDeadDetector = energyDataDeadDetector,
            hudController = mockk(relaxed = true),
            fidPushChannel = mockk(relaxed = true),
            splitPreferences = splitPreferences,
            splitSessionManager = mockk(relaxed = true),
            splitJournal = com.dika.app.split.NoSplitJournal,
            adbRestoreManager = com.dika.app.data.autoservice.AdbRestoreManager(
                com.dika.app.data.autoservice.AdbRestorePreferencesImpl(ctx),
                mockk(relaxed = true),
                kotlinx.coroutines.test.TestScope(),
            ),
            cloudOverWifiManager = mockk(relaxed = true),
            fidCatalogManager = mockk(relaxed = true),
            ruleDao = ruleDao,
            automationEngine = mockk(relaxed = true),
            voiceJournal = com.dika.voice.session.VoiceJournal(),
            costCalculator = costCalculator,
            blindSpotController = mockk(relaxed = true),
            adbVerdictMonitor = adbVerdictMonitor,
            clusterMusicBridge = mockk(relaxed = true),
            vehicleWriteLogDao = mockk(relaxed = true),
            vehicleKindMonitor = vehicleKindMonitor,
            carAutoTypeReader = com.dika.app.data.dtc.CarAutoTypeReader(helperClient, AppCarProfileSource()),
            carProfile = AppCarProfileSource(),
        )
        return SettingsViewModel(
            appContext = ctx,
            settingsRepository = settingsRepo,
            updateChecker = UpdateChecker(httpClient, com.dika.app.util.AppStrings(ctx)),
            historyImporter = historyImporter,
            insightsManager = insightsManager,
            localePreferences = localePreferences,
            backupManager = backupManager,
            voiceModelDownloads = voiceModelDownloads,
            continuousAsr = continuousAsr,
            ttsEngine = ttsEngine,
            voiceSamples = mockk(relaxed = true),
            seatChannelStore = seatChannelStore,
            helperClient = helperClient,
            helperBootstrap = helperBootstrap,
            agentOrchestrator = agentOrchestrator,
            llmConnectionResolver = activeResolver,
            openRouterClient = openRouterClient,
            energyDataDeadDetector = energyDataDeadDetector,
            logRecorder = logRecorder,
            logUploader = com.dika.app.diagnostics.LogUploader(
                logRecorder, settingsRepo, httpClient, "http://localhost",
            ),
            dumpWriter = dumpWriter,
            splitPreferences = splitPreferences,
            driverMemory = com.dika.voice.agent.DriverMemory(
                ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
            ),
            dayMemory = com.dika.voice.agent.DayMemory(
                ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
            ),
            ruleDao = ruleDao,
            tariffPeriodDao = mockk(relaxed = true),
            costCalculator = costCalculator,
            adbVerdictMonitor = adbVerdictMonitor,
            autoBackupScheduler = mockk(relaxed = true),
            appStrings = com.dika.app.util.AppStrings(ctx),
            vehicleKindMonitor = vehicleKindMonitor,
            llmConnectionCheck = LlmConnectionCheck(activeResolver, openRouterClient, settingsRepo),
            carProfile = AppCarProfileSource(),
            voiceSettings = com.dika.app.data.settings.voiceSettingsRepositoryOf(ctx),
        )
    }

    // --- Tests ---

    @Test fun `applyCustomPreset fills name url and model but not the key`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveCustomApiKey("existing-key")
        testDispatcher.scheduler.advanceUntilIdle()

        vm.applyCustomPreset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("DeepSeek", state.customName)
        assertEquals("https://api.deepseek.com/v1", state.customBaseUrl)
        assertEquals("deepseek-chat", state.customModel)
        assertEquals("existing-key", state.customApiKey)
    }

    @Test fun `selectPrimaryConn persists agent_primary_conn`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.selectPrimaryConn("custom")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("custom", vm.uiState.value.primaryConn)
        assertEquals("custom", settingsDao.map[SettingsRepository.KEY_AGENT_PRIMARY_CONN])
    }

    @Test fun `selectFallbackConn empty clears fallback`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.selectFallbackConn("openrouter")
        testDispatcher.scheduler.advanceUntilIdle()
        vm.selectFallbackConn("")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("", vm.uiState.value.fallbackConn)
        assertEquals("", settingsDao.map[SettingsRepository.KEY_AGENT_FALLBACK_CONN])
    }

    @Test fun `agentConnConfigured follows primary connection`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.selectPrimaryConn("custom")
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(!vm.uiState.value.agentConnConfigured)

        vm.saveCustomBaseUrl("https://api.example.com/v1")
        vm.saveCustomApiKey("ck")
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(!vm.uiState.value.agentConnConfigured) // the model is still missing

        vm.saveCustomModel("m")
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.agentConnConfigured)
    }

    @Test fun `testConnection reports round trip on success`() = runTest {
        val conn = LlmConnection(id = "custom", label = "Своё", baseUrl = "https://api.example.com/v1", apiKey = "ck", model = "m")
        coEvery { llmConnectionResolver.get("custom") } returns conn
        val message = JSONObject().put("role", "assistant").put("content", "готов")
        coEvery { openRouterClient.chatRaw(conn.baseUrl, conn.apiKey, conn.model, any<JSONArray>(), null) } returns
            Result.success(message)

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.testConnection("custom")
        testDispatcher.scheduler.advanceUntilIdle()

        val result = vm.uiState.value.connTestResults["custom"]
        assertTrue(result != null)
        // Locale-agnostic: assert the "check_ok" branch ran (elapsed-seconds figure present),
        // not the "not configured" branch (Robolectric's default locale is en_US, not ru).
        assertTrue(result!!.contains(Regex("""\d+\.\d""")))
        assertEquals(null, vm.uiState.value.connTestRunning)
        coVerify { openRouterClient.chatRaw(conn.baseUrl, conn.apiKey, conn.model, any<JSONArray>(), null) }
    }

    @Test fun `testConnection on unconfigured connection reports not configured`() = runTest {
        coEvery { llmConnectionResolver.get("custom") } returns null

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.testConnection("custom")
        testDispatcher.scheduler.advanceUntilIdle()

        val ctx: Context = ApplicationProvider.getApplicationContext()
        val expected = ctx.getString(com.dika.app.R.string.settings_conn_not_configured)
        assertEquals(expected, vm.uiState.value.connTestResults["custom"])
        assertEquals(null, vm.uiState.value.connTestRunning)
    }

    // --- Wave O T10 fix: default-fill race + model name ---

    @Test fun `saveOpenRouterApiKey default-fill does not clobber concurrent selectModel`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("", vm.uiState.value.openRouterModel)

        // Queue the save coroutine without running it yet
        vm.saveOpenRouterApiKey("sk-key")
        // Before the coroutine runs, user selects a model (sync state update + queued persist)
        vm.selectModel(OpenRouterModel(id = "meta/llama-4", name = "Llama 4", pricingPrompt = 0.0))
        // Now run both coroutines to completion
        testDispatcher.scheduler.advanceUntilIdle()

        // Default-fill must NOT have fired: user's explicit choice wins
        assertEquals("meta/llama-4", vm.uiState.value.openRouterModel)
        assertEquals("meta/llama-4", settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL])
    }

    @Test fun `saveOpenRouterApiKey default-fill sets openRouterModelName`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("", vm.uiState.value.openRouterModel)

        vm.saveOpenRouterApiKey("sk-key")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SettingsViewModel.DEFAULT_OPENROUTER_MODEL, vm.uiState.value.openRouterModel)
        assertEquals("gemini-3.5-flash-lite", vm.uiState.value.openRouterModelName)
    }

    @Test fun `testConnection second tap while running is ignored`() = runTest {
        val conn = LlmConnection(id = "custom", label = "Своё", baseUrl = "https://api.example.com/v1", apiKey = "ck", model = "m")
        coEvery { llmConnectionResolver.get("custom") } returns conn
        val gate = CompletableDeferred<Unit>()
        coEvery { openRouterClient.chatRaw(any(), any(), any(), any<JSONArray>(), null) } coAnswers {
            gate.await()
            Result.success(JSONObject().put("role", "assistant").put("content", "готов"))
        }

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.testConnection("custom")
        testDispatcher.scheduler.runCurrent() // in flight, suspended on gate
        assertEquals("custom", vm.uiState.value.connTestRunning)

        vm.testConnection("custom") // second tap while running — must be ignored
        testDispatcher.scheduler.runCurrent()

        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { openRouterClient.chatRaw(any(), any(), any(), any<JSONArray>(), null) }
    }

    // --- Wave O T10: default OpenRouter model ---

    @Test fun `saveOpenRouterApiKey with empty model auto-fills DEFAULT_OPENROUTER_MODEL`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("", vm.uiState.value.openRouterModel)

        vm.saveOpenRouterApiKey("sk-test-key")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SettingsViewModel.DEFAULT_OPENROUTER_MODEL, vm.uiState.value.openRouterModel)
        assertEquals(SettingsViewModel.DEFAULT_OPENROUTER_MODEL, settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL])
    }

    @Test fun `saveOpenRouterApiKey with existing model leaves model unchanged`() = runTest {
        val vm = buildViewModel()
        // Pre-populate model before loadSettings coroutine runs
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL] = "my-chosen-model"
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("my-chosen-model", vm.uiState.value.openRouterModel)

        vm.saveOpenRouterApiKey("sk-test-key")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("my-chosen-model", vm.uiState.value.openRouterModel)
        assertEquals("my-chosen-model", settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL])
    }

    @Test fun `saveOpenRouterApiKey persists the key trimmed`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveOpenRouterApiKey(" sk-or-v1-abc \n")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("sk-or-v1-abc", settingsDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY])
    }

    // --- Wave O T11: custom connection model list + Russian network errors ---

    @Test fun `loadCustomModels fetches and stores model list`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveCustomBaseUrl("https://ai-gateway.vercel.sh/v1")
        vm.saveCustomApiKey("vercel-test-key")
        testDispatcher.scheduler.advanceUntilIdle()

        coEvery {
            openRouterClient.fetchModelsFromUrl("https://ai-gateway.vercel.sh/v1", "vercel-test-key")
        } returns Result.success(listOf("openai/gpt-4o-mini", "openai/gpt-4o"))

        vm.loadCustomModels()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("openai/gpt-4o-mini", "openai/gpt-4o"), vm.uiState.value.customModelList)
        assertEquals(null, vm.uiState.value.customModelsError)
    }

    @Test fun `loadCustomModels with UnknownHostException shows Russian DNS error`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveCustomBaseUrl("https://bad-host.invalid/v1")
        vm.saveCustomApiKey("test-key")
        testDispatcher.scheduler.advanceUntilIdle()

        coEvery {
            openRouterClient.fetchModelsFromUrl("https://bad-host.invalid/v1", "test-key")
        } returns Result.failure(java.net.UnknownHostException("bad-host.invalid"))

        vm.loadCustomModels()
        testDispatcher.scheduler.advanceUntilIdle()

        val ctx: Context = ApplicationProvider.getApplicationContext()
        val expected = ctx.getString(com.dika.app.R.string.settings_error_dns)
        assertEquals(expected, vm.uiState.value.customModelsError)
        assertTrue(vm.uiState.value.customModelList.isEmpty())
    }

    // --- Wave O T11 fix round 1: unwrap causes + stale list ---

    @Test fun `loadCustomModels with wrapped UnknownHostException shows Russian DNS error`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveCustomBaseUrl("https://bad-host.invalid/v1")
        vm.saveCustomApiKey("test-key")
        testDispatcher.scheduler.advanceUntilIdle()

        // Wrapped exception: IOException("wrap", UnknownHostException(...))
        val wrapped = java.io.IOException("wrap", java.net.UnknownHostException("bad-host.invalid"))
        coEvery {
            openRouterClient.fetchModelsFromUrl("https://bad-host.invalid/v1", "test-key")
        } returns Result.failure(wrapped)

        vm.loadCustomModels()
        testDispatcher.scheduler.advanceUntilIdle()

        val ctx: Context = ApplicationProvider.getApplicationContext()
        val expected = ctx.getString(com.dika.app.R.string.settings_error_dns)
        assertEquals(expected, vm.uiState.value.customModelsError)
    }

    @Test fun `loadCustomModels with LlmHttpException 403 shows HTTP 403 not LLM HTTP`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveCustomBaseUrl("https://api.example.com/v1")
        vm.saveCustomApiKey("bad-key")
        testDispatcher.scheduler.advanceUntilIdle()

        coEvery {
            openRouterClient.fetchModelsFromUrl("https://api.example.com/v1", "bad-key")
        } returns Result.failure(com.dika.voice.agent.LlmHttpException(403))

        vm.loadCustomModels()
        testDispatcher.scheduler.advanceUntilIdle()

        val error = vm.uiState.value.customModelsError ?: ""
        assertTrue("error should contain 'HTTP 403': $error", error.contains("HTTP 403"))
        assertTrue("error must not contain 'LLM HTTP': $error", !error.contains("LLM HTTP"))
    }

    @Test fun `loadCustomModels on error clears stale model list`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveCustomBaseUrl("https://api.example.com/v1")
        vm.saveCustomApiKey("test-key")
        testDispatcher.scheduler.advanceUntilIdle()

        // First load succeeds — seeds the list
        coEvery {
            openRouterClient.fetchModelsFromUrl("https://api.example.com/v1", "test-key")
        } returns Result.success(listOf("model-a", "model-b"))
        vm.loadCustomModels()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf("model-a", "model-b"), vm.uiState.value.customModelList)

        // Second load fails — stale list must be cleared immediately (while loading)
        coEvery {
            openRouterClient.fetchModelsFromUrl("https://api.example.com/v1", "test-key")
        } returns Result.failure(java.io.IOException("timeout"))
        vm.loadCustomModels()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("stale list must be empty on error", vm.uiState.value.customModelList.isEmpty())
        assertTrue("error must be set", vm.uiState.value.customModelsError != null)
    }

    @Test fun `saveCustomBaseUrl clears stale customModelList`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveCustomBaseUrl("https://api.example.com/v1")
        vm.saveCustomApiKey("test-key")
        testDispatcher.scheduler.advanceUntilIdle()

        // Seed a model list
        coEvery {
            openRouterClient.fetchModelsFromUrl("https://api.example.com/v1", "test-key")
        } returns Result.success(listOf("model-x"))
        vm.loadCustomModels()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf("model-x"), vm.uiState.value.customModelList)

        // Change the URL — list must be cleared immediately
        vm.saveCustomBaseUrl("https://other-provider.com/v1")
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("model list must be cleared on URL change", vm.uiState.value.customModelList.isEmpty())
        assertEquals(null, vm.uiState.value.customModelsError)
    }

    // --- loaded flag, reloadConnections ---

    @Test fun `settings load flips the loaded flag`() = runTest {
        assertFalse(SettingsUiState().loaded)

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.loaded)
    }

    @Test fun `reloadConnections picks up connection keys written behind ViewModel back`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.customConfigured)

        settingsDao.map[SettingsRepository.KEY_CUSTOM_BASE_URL] = "https://x/v1"
        settingsDao.map[SettingsRepository.KEY_CUSTOM_API_KEY] = "ck"
        settingsDao.map[SettingsRepository.KEY_CUSTOM_MODEL] = "cm"
        vm.reloadConnections()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("ck", vm.uiState.value.customApiKey)
        assertTrue(vm.uiState.value.customConfigured)
    }

    // --- Step 4c: per-connection check status ---

    @Test fun `loadSettings populates connChecks for configured connection and keeps unconfigured non-Ok`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY] = "sk-or-test"
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL] = "openai/gpt-4o-mini"
        val fixedAt = 1_700_000_000_000L
        val checker = LlmConnectionCheck(LlmConnectionResolver(settingsRepo), openRouterClient, settingsRepo) { fixedAt }
        checker.markChecked(LlmConnectionResolver.ID_OPENROUTER, true)

        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            CheckStatus.Ok(fixedAt),
            vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER],
        )
        val customStatus = vm.uiState.value.connChecks[LlmConnectionResolver.ID_CUSTOM]
        assertTrue(customStatus == null || customStatus == CheckStatus.Unchecked)
    }

    @Test fun `testConnection updates connChecks to Ok on success and Failed on network error`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY] = "sk-or-test"
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL] = "openai/gpt-4o-mini"
        testDispatcher.scheduler.advanceUntilIdle()

        val message = JSONObject().put("role", "assistant").put("content", "готов")
        coEvery {
            openRouterClient.chatRaw(
                LlmConnectionResolver.OPENROUTER_BASE_URL,
                "sk-or-test",
                "openai/gpt-4o-mini",
                any<JSONArray>(),
                null,
            )
        } returns Result.success(message)

        vm.testConnection(LlmConnectionResolver.ID_OPENROUTER)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER] is CheckStatus.Ok)

        coEvery {
            openRouterClient.chatRaw(
                LlmConnectionResolver.OPENROUTER_BASE_URL,
                "sk-or-test",
                "openai/gpt-4o-mini",
                any<JSONArray>(),
                null,
            )
        } returns Result.failure(java.io.IOException("network error"))

        vm.testConnection(LlmConnectionResolver.ID_OPENROUTER)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER] is CheckStatus.Failed)
    }

    @Test fun `reloadConnections invalidates connChecks when key changes in storage and picks up new markChecked`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY] = "sk-or-old"
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL] = "openai/gpt-4o-mini"
        val oldAt = 1_700_000_000_000L
        LlmConnectionCheck(LlmConnectionResolver(settingsRepo), openRouterClient, settingsRepo) { oldAt }
            .markChecked(LlmConnectionResolver.ID_OPENROUTER, true)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(CheckStatus.Ok(oldAt), vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER])

        // Key changes in storage behind the ViewModel's back (as KeyIntake does).
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY] = "sk-or-new"
        vm.reloadConnections()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(CheckStatus.Unchecked, vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER])

        val newAt = 1_700_000_123_000L
        LlmConnectionCheck(LlmConnectionResolver(settingsRepo), openRouterClient, settingsRepo) { newAt }
            .markChecked(LlmConnectionResolver.ID_OPENROUTER, true)
        vm.reloadConnections()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(CheckStatus.Ok(newAt), vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER])
    }

    // --- C5: invalidate connChecks & clear connTestResults on edits / reload ---

    private fun seedCheckedCustom(vm: SettingsViewModel) {
        vm.saveCustomBaseUrl("https://api.example.com/v1")
        vm.saveCustomApiKey("ck-1")
        vm.saveCustomModel("m-1")
        testDispatcher.scheduler.advanceUntilIdle()
        val message = JSONObject().put("role", "assistant").put("content", "готов")
        coEvery {
            openRouterClient.chatRaw("https://api.example.com/v1", "ck-1", "m-1", any<JSONArray>(), null)
        } returns Result.success(message)
        vm.testConnection(LlmConnectionResolver.ID_CUSTOM)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.connChecks[LlmConnectionResolver.ID_CUSTOM] is CheckStatus.Ok)
        assertTrue(vm.uiState.value.connTestResults.containsKey(LlmConnectionResolver.ID_CUSTOM))
    }

    @Test fun `selectModel invalidates openrouter connChecks and clears openrouter connTestResults`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY] = "sk-or-test"
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL] = "openai/gpt-4o-mini"
        testDispatcher.scheduler.advanceUntilIdle()

        val message = JSONObject().put("role", "assistant").put("content", "готов")
        coEvery {
            openRouterClient.chatRaw(
                LlmConnectionResolver.OPENROUTER_BASE_URL,
                "sk-or-test",
                "openai/gpt-4o-mini",
                any<JSONArray>(),
                null,
            )
        } returns Result.success(message)
        vm.testConnection(LlmConnectionResolver.ID_OPENROUTER)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER] is CheckStatus.Ok)
        assertTrue(vm.uiState.value.connTestResults.containsKey(LlmConnectionResolver.ID_OPENROUTER))

        vm.selectModel(OpenRouterModel(id = "anthropic/claude-sonnet", name = "Claude Sonnet", pricingPrompt = 0.0))
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(CheckStatus.Unchecked, vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER])
        assertFalse(vm.uiState.value.connTestResults.containsKey(LlmConnectionResolver.ID_OPENROUTER))
    }

    @Test fun `saveCustomApiKey invalidates custom connChecks and clears custom connTestResults`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        testDispatcher.scheduler.advanceUntilIdle()
        seedCheckedCustom(vm)

        vm.saveCustomApiKey("k2")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(CheckStatus.Unchecked, vm.uiState.value.connChecks[LlmConnectionResolver.ID_CUSTOM])
        assertFalse(vm.uiState.value.connTestResults.containsKey(LlmConnectionResolver.ID_CUSTOM))
    }

    @Test fun `saveCustomBaseUrl invalidates custom connChecks and clears custom connTestResults`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        testDispatcher.scheduler.advanceUntilIdle()
        seedCheckedCustom(vm)

        vm.saveCustomBaseUrl("https://other/v1")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(CheckStatus.Unchecked, vm.uiState.value.connChecks[LlmConnectionResolver.ID_CUSTOM])
        assertFalse(vm.uiState.value.connTestResults.containsKey(LlmConnectionResolver.ID_CUSTOM))
    }

    @Test fun `saveCustomModel invalidates custom connChecks and clears custom connTestResults`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        testDispatcher.scheduler.advanceUntilIdle()
        seedCheckedCustom(vm)

        vm.saveCustomModel("m2")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(CheckStatus.Unchecked, vm.uiState.value.connChecks[LlmConnectionResolver.ID_CUSTOM])
        assertFalse(vm.uiState.value.connTestResults.containsKey(LlmConnectionResolver.ID_CUSTOM))
    }

    @Test fun `applyCustomPreset invalidates custom connChecks and clears custom connTestResults`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        testDispatcher.scheduler.advanceUntilIdle()
        seedCheckedCustom(vm)

        vm.applyCustomPreset("Other", "https://other/v1", "m2")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(CheckStatus.Unchecked, vm.uiState.value.connChecks[LlmConnectionResolver.ID_CUSTOM])
        assertFalse(vm.uiState.value.connTestResults.containsKey(LlmConnectionResolver.ID_CUSTOM))
    }

    @Test fun `reloadConnections clears connTestResults`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        testDispatcher.scheduler.advanceUntilIdle()
        seedCheckedCustom(vm)

        vm.reloadConnections()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.connTestResults.isEmpty())
    }

    // --- D1: deleteConnKey ---

    @Test fun `deleteConnKey clears openrouter key, keeps model, sets Unchecked, and removes test line`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY] = "sk-1"
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL] = "m1"
        testDispatcher.scheduler.advanceUntilIdle()

        val message = JSONObject().put("role", "assistant").put("content", "готов")
        coEvery {
            openRouterClient.chatRaw(LlmConnectionResolver.OPENROUTER_BASE_URL, "sk-1", "m1", any<JSONArray>(), null)
        } returns Result.success(message)
        vm.testConnection(LlmConnectionResolver.ID_OPENROUTER)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER] is CheckStatus.Ok)
        assertTrue(vm.uiState.value.connTestResults.containsKey(LlmConnectionResolver.ID_OPENROUTER))

        vm.deleteConnKey(LlmConnectionResolver.ID_OPENROUTER)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("", settingsDao.map[SettingsRepository.KEY_OPENROUTER_API_KEY])
        assertEquals("m1", settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL])
        assertEquals("", vm.uiState.value.openRouterApiKey)
        assertEquals(CheckStatus.Unchecked, vm.uiState.value.connChecks[LlmConnectionResolver.ID_OPENROUTER])
        assertFalse(vm.uiState.value.connTestResults.containsKey(LlmConnectionResolver.ID_OPENROUTER))
    }

    // --- D2: testAgentModel names active primary model ---

    @Test fun `testAgentModel with custom primary names custom model and not openRouterModel`() = runTest {
        val vm = buildViewModel(useRealResolver = true)
        settingsDao.map[SettingsRepository.KEY_AGENT_PRIMARY_CONN] = LlmConnectionResolver.ID_CUSTOM
        settingsDao.map[SettingsRepository.KEY_CUSTOM_BASE_URL] = "https://custom.test/v1"
        settingsDao.map[SettingsRepository.KEY_CUSTOM_API_KEY] = "ck-1"
        settingsDao.map[SettingsRepository.KEY_CUSTOM_MODEL] = "custom-x"
        settingsDao.map[SettingsRepository.KEY_OPENROUTER_MODEL] = "or-model"
        testDispatcher.scheduler.advanceUntilIdle()

        coEvery { agentOrchestrator.ask(any()) } returns AgentOutcome.Answer("Заряд 80%")
        vm.testAgentModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val result = vm.uiState.value.modelTestResult ?: ""
        assertTrue("Expected modelTestResult to contain custom-x, got: $result", result.contains("custom-x"))
        assertFalse("Expected modelTestResult not to contain or-model, got: $result", result.contains("or-model"))
    }

    // --- F3: chooseOfflineVoice ---

    @Test fun `chooseOfflineVoice keeps current voice and starts download when chosen voice is not ready`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val voicePrefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        voicePrefs.edit().putString("tts_voice", "aishell3-m").putString("tts_source", TtsRouter.OFFLINE).apply()

        val tts = mockk<TtsModelManager>(relaxed = true)
        val female = TtsVoiceCatalog.byId("aishell3-f")
        val gate = CompletableDeferred<Unit>()
        every { tts.isReady(any()) } returns false
        every { tts.isReady(TtsVoiceCatalog.byId("aishell3-m")) } returns true
        coEvery { tts.download(female, any()) } coAnswers {
            gate.await()
            Result.success(Unit)
        }

        val vm = buildViewModel(ttsModelManager = tts)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.chooseOfflineVoice("aishell3-f")
        testDispatcher.scheduler.runCurrent()

        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        assertEquals(TtsRouter.OFFLINE, vm.uiState.value.ttsSource)
        assertEquals("aishell3-m", voicePrefs.getString("tts_voice", null))
        assertEquals(TtsRouter.OFFLINE, voicePrefs.getString("tts_source", null))
        coVerify(exactly = 1) { tts.download(female, any()) }

        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test fun `chooseOfflineVoice selects ready voice immediately without starting download`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val voicePrefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        voicePrefs.edit().putString("tts_voice", "aishell3-m").putString("tts_source", TtsRouter.OFFLINE).apply()

        val tts = mockk<TtsModelManager>(relaxed = true)
        every { tts.isReady(any()) } returns true

        val vm = buildViewModel(ttsModelManager = tts)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.chooseOfflineVoice("aishell3-f")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-f", vm.uiState.value.ttsVoice)
        assertEquals(TtsRouter.OFFLINE, vm.uiState.value.ttsSource)
        assertEquals("aishell3-f", voicePrefs.getString("tts_voice", null))
        assertEquals(TtsRouter.OFFLINE, voicePrefs.getString("tts_source", null))
        coVerify(exactly = 0) { tts.download(any(), any()) }
    }

    @Test fun `chooseOfflineVoice switches source from gemini to OFFLINE when chosen voice is ready`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val voicePrefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        voicePrefs.edit().putString("tts_voice", "aishell3-m").putString("tts_source", "gemini").apply()

        val tts = mockk<TtsModelManager>(relaxed = true)
        every { tts.isReady(any()) } returns true

        val vm = buildViewModel(ttsModelManager = tts)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.chooseOfflineVoice("aishell3-f")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-f", vm.uiState.value.ttsVoice)
        assertEquals(TtsRouter.OFFLINE, vm.uiState.value.ttsSource)
        assertEquals("aishell3-f", voicePrefs.getString("tts_voice", null))
        assertEquals(TtsRouter.OFFLINE, voicePrefs.getString("tts_source", null))
        coVerify(exactly = 0) { tts.download(any(), any()) }
    }
}
