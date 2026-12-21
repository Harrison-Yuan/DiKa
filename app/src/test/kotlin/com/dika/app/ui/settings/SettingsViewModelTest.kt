package com.dika.app.ui.settings

import com.dika.app.car.AppCarProfileSource
import com.dika.voice.core.VoiceSettingsKeys

import com.dika.voice.session.VoiceJournal
import com.dika.voice.session.VoiceJournalEntry

import com.dika.voice.core.VoiceOverlayText

import com.dika.voice.core.AgentErrorCode

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.dika.app.data.automation.RouteNavigatorUris
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.diagnostics.TraceRecorder
import com.dika.app.data.backup.BackupManager
import com.dika.app.data.charging.ChargeConnector
import com.dika.app.data.local.EnergyDataDeadDetector
import com.dika.app.data.local.LocalePreferences
import com.dika.app.data.local.EnergyDataReader
import com.dika.app.data.local.HistoryImporter
import com.dika.app.data.local.dao.BatterySnapshotDao
import com.dika.app.data.local.dao.ChargeDao
import com.dika.app.data.local.dao.ChargeSummary
import com.dika.app.data.local.dao.IdleDrainDao
import com.dika.app.data.local.dao.SettingsDao
import com.dika.app.data.local.dao.TariffPeriodDao
import com.dika.app.data.local.dao.TripDao
import com.dika.app.data.local.dao.TripPointDao
import com.dika.app.data.local.dao.TripCounterStats
import com.dika.app.data.local.dao.TripSummary
import com.dika.app.data.local.dao.TripTombstoneDao
import com.dika.app.data.local.database.AppDatabase
import com.dika.app.data.local.entity.BatterySnapshotEntity
import com.dika.app.data.local.entity.ChargeEntity
import com.dika.app.data.local.entity.IdleDrainEntity
import com.dika.app.data.local.entity.SettingEntity
import com.dika.app.data.local.entity.TariffPeriodEntity
import com.dika.app.data.local.entity.TripEntity
import com.dika.app.data.local.entity.TripPointEntity
import com.dika.app.data.remote.InsightsManager
import com.dika.app.data.remote.OpenRouterClient
import com.dika.app.util.appLocalizedContext
import java.io.File
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.data.repository.TripRepository
import com.dika.app.service.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import com.dika.app.data.vehicle.DumpFidsResult
import com.dika.app.data.vehicle.SeatChannel
import com.dika.app.data.vehicle.SeatChannelStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.core.AgentOutcome
import com.dika.app.agent.LlmConnectionCheck
import com.dika.app.agent.LlmConnectionResolver
import com.dika.app.data.vehicle.HelperBootstrap
import com.dika.app.data.vehicle.HelperClient

import com.dika.voice.tts.TtsVoiceCatalog
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.dika.voice.asr.AsrModelManager
import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.tts.TtsEngine
import com.dika.voice.tts.TtsModelManager
import com.dika.voice.core.VoiceGender
import com.dika.voice.agent.DriverMemory
import com.dika.voice.agent.DayMemory
import com.dika.voice.core.ToolOutcome

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SettingsViewModelTest {

    @get:Rule val trace = TraceRecorder()

    private val testDispatcher = StandardTestDispatcher()
    private val seatChannelStore: SeatChannelStore = mockk(relaxed = true)
    private val windowChannelStore: com.dika.app.data.vehicle.WindowChannelStore = mockk(relaxed = true)
    private val helperClient: HelperClient = mockk(relaxed = true)
    // relaxed → ensureRunning() defaults to false; tests that need the daemon "up" stub it true.
    private val helperBootstrap: HelperBootstrap = mockk(relaxed = true)
    private val agentOrchestrator: AgentOrchestrator = mockk(relaxed = true)
    private val energyDataDeadDetector: EnergyDataDeadDetector = mockk(relaxed = true)

    // Collaborators the diagnostic header reads; lazy, so a test that never touches them pays as before.
    private val ruleDao: com.dika.app.data.local.dao.RuleDao by lazy { mockk(relaxed = true) }
    private val automationEngine: com.dika.app.data.automation.AutomationEngine by lazy { mockk(relaxed = true) }
    private val hudController: com.dika.app.hud.HudController by lazy { mockk(relaxed = true) }
    private val blindSpotController: com.dika.app.camera.BlindSpotController by lazy { mockk(relaxed = true) }
    private val clusterMusicBridge: com.dika.app.media.ClusterMusicBridge by lazy { mockk(relaxed = true) }
    private val splitPreferences: com.dika.app.split.SplitPreferences by lazy { mockk(relaxed = true) }
    private val splitSessionManager: com.dika.app.split.SplitSessionManager by lazy { mockk(relaxed = true) }
    private val cloudOverWifiManager: com.dika.app.data.autoservice.CloudOverWifiManager by lazy { mockk(relaxed = true) }
    private val vehicleWriteLogDao: com.dika.app.data.local.dao.VehicleWriteLogDao by lazy { mockk(relaxed = true) }
    private val fidPushChannel: com.dika.app.data.push.FidPushChannel by lazy { mockk(relaxed = true) }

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

    // --- Fake DAOs ---

    private class FakeSettingsDao : SettingsDao {
        val map = mutableMapOf<String, String>()
        override suspend fun get(key: String): String? = map[key]
        override suspend fun getMany(keys: List<String>): List<SettingEntity> =
            keys.mapNotNull { k -> map[k]?.let { SettingEntity(k, it) } }
        override fun observe(key: String): Flow<String?> = flowOf(map[key])
        override suspend fun set(entity: SettingEntity) { map[entity.key] = entity.value ?: "" }
        override suspend fun setAll(settings: List<SettingEntity>) { settings.forEach { set(it) } }
    }

    private open class StubTripDao : TripDao {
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

    private open class StubChargeDao : ChargeDao {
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

    private class StubBatterySnapshotDao : BatterySnapshotDao {
        override fun getAll(): Flow<List<BatterySnapshotEntity>> = flowOf(emptyList())
        override suspend fun insert(snapshot: BatterySnapshotEntity): Long = 0L
        override suspend fun getLast(): BatterySnapshotEntity? = null
    }

    // --- Factory ---

    private lateinit var settingsDao: FakeSettingsDao
    private lateinit var settingsRepo: SettingsRepository

    // Tariff fixture: fields rather than factory parameters, the factory is long enough.
    private var exportCostCalculator: com.dika.app.domain.cost.CostCalculator? = null

    // Car type handed to the next built VM; null keeps the relaxed monitor.
    private var vehicleKind: com.dika.app.data.nativestack.VehicleKind? = null
    private var tariffPeriodDaoOverride: TariffPeriodDao? = null
    // Recorder state handed to the next built VM; null keeps the real recorder that never records.
    private var logRecorderState: kotlinx.coroutines.flow.MutableStateFlow<com.dika.app.diagnostics.LogRecorder.State>? = null

    /** In-memory stand-in for the Room DAO, including the unique `start_ts` constraint. */
    private class FakeTariffPeriodDao(initial: List<TariffPeriodEntity>) : TariffPeriodDao {
        val rows = initial.toMutableList()
        private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1L
        override suspend fun insert(period: TariffPeriodEntity): Long {
            val id = if (period.id == 0L) nextId++ else period.id
            rows.removeAll { it.id == id || it.startTs == period.startTs }
            rows.add(period.copy(id = id))
            return id
        }
        override suspend fun update(period: TariffPeriodEntity) {
            check(rows.none { it.id != period.id && it.startTs == period.startTs }) {
                "UNIQUE constraint failed: tariff_periods.start_ts"
            }
            rows.replaceAll { if (it.id == period.id) period else it }
        }
        override suspend fun delete(period: TariffPeriodEntity) { rows.removeAll { it.id == period.id } }
        override suspend fun getAllAsc(): List<TariffPeriodEntity> = rows.sortedBy { it.startTs }
        override suspend fun getByStartTs(startTs: Long): TariffPeriodEntity? = rows.find { it.startTs == startTs }
        override suspend fun count(): Int = rows.size
    }

    // Stub BackupManager: no AppDatabase available in unit tests, use mockk
    private var backupManager: BackupManager = mockk(relaxed = true)

    private fun buildVoiceModelDownloads(
        tts: com.dika.voice.tts.TtsModelManager = mockk(relaxed = true),
        gigaAm: com.dika.voice.asr.AsrModelManager = mockk(relaxed = true),
        continuousAsr: com.dika.voice.asr.ContinuousAsr = mockk(relaxed = true),
        asrManager: (com.dika.voice.asr.AsrModelSpec) -> com.dika.voice.asr.AsrModelManager = { gigaAm },
    ): com.dika.app.voice.VoiceModelDownloads = com.dika.app.voice.VoiceModelDownloads(
        tts = tts,
        gigaAm = gigaAm,
        continuousAsr = continuousAsr,
        scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + testDispatcher),
        asrManager = asrManager,
    )

    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod") // test rig: one default per collaborator
    private fun buildViewModel(
        updateChecker: UpdateChecker? = null,
        ttsModelManager: com.dika.voice.tts.TtsModelManager? = null,
        ttsEngine: com.dika.voice.tts.TtsEngine? = null,
        voiceSamples: com.dika.app.voice.VoiceSamples? = null,
        gigaAmModelManager: com.dika.voice.asr.AsrModelManager? = null,
        voiceModelDownloads: com.dika.app.voice.VoiceModelDownloads? = null,
        llmConnectionResolver: LlmConnectionResolver? = null,
        voiceJournal: com.dika.voice.session.VoiceJournal = com.dika.voice.session.VoiceJournal(),
        continuousAsr: com.dika.voice.asr.ContinuousAsr? = null,
        windowMethodChannel: com.dika.app.data.vehicle.WindowMethodChannel? = null,
        carProfileSource: AppCarProfileSource = AppCarProfileSource(),
    ): SettingsViewModel {
        val ctx: Context = ApplicationProvider.getApplicationContext()

        settingsDao = FakeSettingsDao()
        settingsRepo = SettingsRepository(settingsDao, mockk<LocalePreferences>(relaxed = true))

        val tripDao = object : StubTripDao() {
            override fun getAll(): Flow<List<TripEntity>> = flowOf(emptyList())
        }
        val tripPointDao = StubTripPointDao()
        val tripRepo = TripRepository(tripDao, tripPointDao, mockk<TripTombstoneDao>(relaxed = true), mockk<AppDatabase>(relaxed = true))

        val chargeDao = object : StubChargeDao() {
            override fun getAll(): Flow<List<ChargeEntity>> = flowOf(emptyList())
        }
        val idleDrainDao = StubIdleDrainDao()

        val httpClient = OkHttpClient()
        val resolvedUpdateChecker = updateChecker ?: UpdateChecker(httpClient, com.dika.app.util.AppStrings(ctx))

        val energyReader = EnergyDataReader(ctx)
        val historyImporter = HistoryImporter(
            ctx, energyReader, tripRepo, tripDao, tripPointDao, idleDrainDao,
            settingsRepo, com.dika.app.data.repository.LastSessionRepository(ctx),
            mockk<TripTombstoneDao>(relaxed = true), mockk(relaxed = true),
            com.dika.app.data.repository.OdometerMarks(ctx),
            com.dika.app.data.nativestack.kindMonitor(), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true),
        )

        val openRouterClient = OpenRouterClient(httpClient)
        val insightsManager = InsightsManager(ctx, openRouterClient, tripDao, idleDrainDao, chargeDao, settingsRepo)

        // Voice deps are not exercised by most settings tests; relaxed mocks keep them inert.
        val resolvedTtsEngine = ttsEngine ?: mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val resolvedVoiceSamples = voiceSamples ?: mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)
        val resolvedContinuousAsr = continuousAsr ?: mockk<com.dika.voice.asr.ContinuousAsr>(relaxed = true)
        val resolvedVoiceModelDownloads = voiceModelDownloads ?: buildVoiceModelDownloads(
            tts = ttsModelManager ?: mockk(relaxed = true),
            gigaAm = gigaAmModelManager ?: mockk(relaxed = true),
            continuousAsr = resolvedContinuousAsr,
        )

        // Real recorder with an exec seam that returns immediate EOF so diagnostic-header
        // tests keep the written header without spawning logcat or failing start().
        val logRecorder = logRecorderState?.let { flow ->
            mockk<com.dika.app.diagnostics.LogRecorder>(relaxed = true) { every { state } returns flow }
        } ?: com.dika.app.diagnostics.LogRecorder(ctx) {
            object : Process() {
                override fun getOutputStream() = java.io.ByteArrayOutputStream()
                override fun getInputStream() = java.io.ByteArrayInputStream(ByteArray(0))
                override fun getErrorStream() = java.io.ByteArrayInputStream(ByteArray(0))
                override fun waitFor() = 0
                override fun exitValue() = 0
                override fun destroy() = Unit
            }
        }
        val localePreferences = LocalePreferences(ctx)
        val resolvedLlmConnectionResolver = llmConnectionResolver ?: mockk(relaxed = true)
        val costCalculator = exportCostCalculator ?: mockk(relaxed = true)
        val adbVerdictMonitor: com.dika.app.data.autoservice.AdbVerdictMonitor = mockk(relaxed = true) {
            io.mockk.every { verdict } returns kotlinx.coroutines.flow.MutableStateFlow(null)
            io.mockk.every { checking } returns kotlinx.coroutines.flow.MutableStateFlow(false)
        }
        val vehicleKindMonitor = vehicleKind?.let { com.dika.app.data.nativestack.kindMonitor(it) }
            ?: mockk(relaxed = true)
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
            llmConnectionResolver = resolvedLlmConnectionResolver,
            energyDataDeadDetector = energyDataDeadDetector,
            hudController = hudController,
            fidPushChannel = fidPushChannel,
            splitPreferences = splitPreferences,
            splitSessionManager = splitSessionManager,
            splitJournal = com.dika.app.split.NoSplitJournal,
            adbRestoreManager = com.dika.app.data.autoservice.AdbRestoreManager(
                com.dika.app.data.autoservice.AdbRestorePreferencesImpl(ctx),
                mockk(relaxed = true),
                kotlinx.coroutines.test.TestScope(),
            ),
            cloudOverWifiManager = cloudOverWifiManager,
            fidCatalogManager = mockk(relaxed = true),
            ruleDao = ruleDao,
            automationEngine = automationEngine,
            voiceJournal = voiceJournal,
            costCalculator = costCalculator,
            blindSpotController = blindSpotController,
            adbVerdictMonitor = adbVerdictMonitor,
            clusterMusicBridge = clusterMusicBridge,
            vehicleWriteLogDao = vehicleWriteLogDao,
            vehicleKindMonitor = vehicleKindMonitor,
            carAutoTypeReader = com.dika.app.data.dtc.CarAutoTypeReader(helperClient, carProfileSource),
            carProfile = carProfileSource,
        )
        return SettingsViewModel(
            appContext = ctx,
            settingsRepository = settingsRepo,
            updateChecker = resolvedUpdateChecker,
            historyImporter = historyImporter,
            insightsManager = insightsManager,
            localePreferences = localePreferences,
            backupManager = backupManager,
            voiceModelDownloads = resolvedVoiceModelDownloads,
            continuousAsr = resolvedContinuousAsr,
            ttsEngine = resolvedTtsEngine,
            voiceSamples = resolvedVoiceSamples,
            seatChannelStore = seatChannelStore,
            helperClient = helperClient,
            helperBootstrap = helperBootstrap,
            agentOrchestrator = agentOrchestrator,
            llmConnectionResolver = resolvedLlmConnectionResolver,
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
            tariffPeriodDao = tariffPeriodDaoOverride ?: mockk(relaxed = true),
            costCalculator = costCalculator,
            adbVerdictMonitor = adbVerdictMonitor,
            autoBackupScheduler = mockk(relaxed = true),
            appStrings = com.dika.app.util.AppStrings(ctx),
            vehicleKindMonitor = vehicleKindMonitor,
            llmConnectionCheck = LlmConnectionCheck(resolvedLlmConnectionResolver, openRouterClient, settingsRepo),
            windowMethod = windowMethodChannel,
            carProfile = carProfileSource,
            voiceSettings = com.dika.app.data.settings.voiceSettingsRepositoryOf(ctx),
        )
    }

    // --- Tests ---

    @Test
    fun `window method switch follows a profile that selects METHOD_AREA`() = runTest {
        val store = object : com.dika.app.data.vehicle.WindowChannelStore {
            override fun winner() = com.dika.app.data.vehicle.WindowChannel.UNKNOWN
            override fun setWinner(channel: com.dika.app.data.vehicle.WindowChannel) = Unit
            override fun ctrlCandidateAtMs() = 0L
            override fun setCtrlCandidateAtMs(ts: Long) = Unit
            override fun methodChannelEnabled() = false
        }
        val block = com.dika.car.ProfileOverride.parse(
            """{ "id": "method", "match": { "autoTypes": [90] }, "strategies": { "windows": "METHOD_AREA" } }""",
        )
        val profile = AppCarProfileSource(
            com.dika.car.WriteTable.EMPTY,
            com.dika.car.ProfileBlocks.Loaded(listOf(block), emptyList()),
        )
        val channel = com.dika.app.data.vehicle.WindowMethodChannel(
            mockk(relaxed = true), { null }, store,
            strategy = { profile.profile.strategies.windows },
        )
        val vm = buildViewModel(windowMethodChannel = channel, carProfileSource = profile)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.windowMethodFromProfile.value)
        assertFalse(vm.windowMethodOn.value)

        profile.publishAutoType(90)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.windowMethodFromProfile.value)
        assertTrue(vm.windowMethodOn.value)
    }

    @Test
    fun `setFontScale writes through to LocalePreferences and updates the flow`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1.0f, vm.fontScale.value)

        vm.setFontScale(1.3f)

        assertEquals(1.3f, vm.fontScale.value)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        assertEquals(1.3f, LocalePreferences(ctx).getFontScale())
    }

    @Test
    fun `initial state has default home tariff`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SettingsRepository.DEFAULT_HOME_TARIFF, vm.uiState.value.homeTariff)
    }

    // «Разъём для зарядки»: GB/T until the driver picks another, the pick is saved.
    @Test
    fun `charge connector starts as GB-T and a pick is saved`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(ChargeConnector.GBT, vm.uiState.value.chargeConnector)

        vm.saveChargeConnector(ChargeConnector.CHADEMO)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(ChargeConnector.CHADEMO, vm.uiState.value.chargeConnector)
        assertEquals("chademo", settingsDao.map[SettingsRepository.KEY_CHARGE_CONNECTOR])
    }

    // Issue #23: pressing "Close" while an update is downloading must cancel the
    // download coroutine and clear the Downloading state. Without cancellation the
    // progress callback keeps re-emitting Downloading (re-opening the dialog) and
    // the download eventually fires the system install prompt unexpectedly.
    @Test
    fun `closing update dialog during download cancels job and clears downloading state`() = runTest {
        val uc = mockk<UpdateChecker>(relaxed = true)
        val info = UpdateChecker.UpdateInfo(
            version = "9.9.9",
            downloadUrl = "http://example.invalid/DiKa.apk",
            releaseNotes = ""
        )
        coEvery { uc.checkForUpdate(any(), any()) } returns info
        val onProgressSlot = slot<(String) -> Unit>()
        coEvery { uc.downloadAndInstall(any(), any(), capture(onProgressSlot)) } coAnswers {
            onProgressSlot.captured.invoke("10%")
            delay(10_000)                       // still downloading...
            onProgressSlot.captured.invoke("100%") // must NOT run after the dialog is closed
        }

        val vm = buildViewModel(updateChecker = uc)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.downloadUpdate()
        testDispatcher.scheduler.runCurrent() // start download, emit "10%", suspend on delay

        vm.hideUpdateDialog()
        testDispatcher.scheduler.advanceUntilIdle() // cancelled job must not resurrect state

        assertEquals(UpdateState.Idle, vm.uiState.value.updateDialogState)
    }

    @Test fun `resetSeatChannel sets winner to UNKNOWN`() = runTest {
        val vm = buildViewModel()
        vm.resetSeatChannel()
        verify { seatChannelStore.setWinner(SeatChannel.UNKNOWN) }
    }

    @Test fun `setDisableNativeAssistant updates state and applies via helper`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        coEvery { helperBootstrap.ensureRunning() } returns true
        coEvery { helperClient.setAppHidden("com.byd.autovoice", true) } returns true

        vm.setDisableNativeAssistant(true)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.disableNativeAssistant)
        assertNull(vm.uiState.value.nativeAssistantError)
        coVerify { helperClient.setAppHidden("com.byd.autovoice", true) }
    }

    @Test fun `a helper that did not bootstrap keeps the choice but reports it did not apply`() = runTest {
        // The daemon is down: the choice must survive (the service replays it once the channel is
        // back) but the screen must not read as a change that landed. Before this fix it silently
        // turned the readiness row green on a car where nothing happened.
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        coEvery { helperBootstrap.ensureRunning() } returns false

        vm.setDisableNativeAssistant(true)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.disableNativeAssistant)
        assertEquals("true", settingsDao.map[SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT])
        assertNotNull(vm.uiState.value.nativeAssistantError)
        coVerify(exactly = 0) { helperClient.setAppHidden(any(), any()) }
    }

    @Test fun `a daemon that refuses the pm call reports the toggle as not applied`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        coEvery { helperBootstrap.ensureRunning() } returns true
        coEvery { helperClient.setAppHidden("com.byd.autovoice", true) } returns false

        vm.setDisableNativeAssistant(true)
        testDispatcher.scheduler.advanceUntilIdle()

        assertNotNull(vm.uiState.value.nativeAssistantError)
    }

    @Test fun `switching the native assistant toggle on asks first and touches nothing yet`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.toggleDisableNativeAssistant(true)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.showDisableNativeAssistantDialog)
        assertFalse(vm.uiState.value.disableNativeAssistant)
        coVerify(exactly = 0) { helperClient.setAppHidden(any(), any()) }
        assertNull(settingsDao.map[SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT])
    }

    @Test fun `confirming the native assistant warning disables it`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        coEvery { helperBootstrap.ensureRunning() } returns true

        vm.toggleDisableNativeAssistant(true)
        vm.confirmDisableNativeAssistant()
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.showDisableNativeAssistantDialog)
        assertTrue(vm.uiState.value.disableNativeAssistant)
        assertEquals("true", settingsDao.map[SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT])
        coVerify { helperClient.setAppHidden("com.byd.autovoice", true) }
    }

    @Test fun `cancelling the native assistant warning leaves the toggle off and calls nothing`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.toggleDisableNativeAssistant(true)
        vm.dismissDisableNativeAssistantDialog()
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.showDisableNativeAssistantDialog)
        assertFalse(vm.uiState.value.disableNativeAssistant)
        coVerify(exactly = 0) { helperClient.setAppHidden(any(), any()) }
        assertNull(settingsDao.map[SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT])
    }

    // --- No saved choice (a reinstall after an uninstall that left the assistant disabled): the
    // toggle shows what the system has; a saved choice keeps ruling as before. ---

    private fun installAssistantPackage(pkg: String, state: Int) {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        org.robolectric.Shadows.shadowOf(ctx.packageManager).installPackage(
            android.content.pm.PackageInfo().apply {
                packageName = pkg
                applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = pkg }
            },
        )
        ctx.packageManager.setApplicationEnabledSetting(pkg, state, 0)
    }

    @Test fun `no saved choice and a user-disabled autovoice show the toggle on`() = runTest {
        installAssistantPackage("com.byd.autovoice", PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)
        installAssistantPackage("com.byd.vrassistant", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.disableNativeAssistant)
        coVerify(exactly = 0) { helperClient.setAppHidden(any(), any()) }
        assertNull(settingsDao.map[SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT])
    }

    @Test fun `no saved choice and only a user-disabled vrassistant show the toggle on`() = runTest {
        installAssistantPackage("com.byd.autovoice", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        installAssistantPackage("com.byd.vrassistant", PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.disableNativeAssistant)
    }

    @Test fun `no saved choice and only a user-disabled autovoice engine show the toggle on`() = runTest {
        installAssistantPackage("com.byd.autovoice", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        installAssistantPackage("com.byd.autovoice.engine", PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)
        installAssistantPackage("com.byd.vrassistant", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.disableNativeAssistant)
    }

    @Test fun `no saved choice and both packages enabled show the toggle off`() = runTest {
        installAssistantPackage("com.byd.autovoice", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        installAssistantPackage("com.byd.vrassistant", PackageManager.COMPONENT_ENABLED_STATE_ENABLED)

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.disableNativeAssistant)
    }

    @Test fun `a saved choice rules over the system state`() = runTest {
        installAssistantPackage("com.byd.autovoice", PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)

        val vm = buildViewModel()
        settingsDao.map[SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT] = "false"
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.disableNativeAssistant)
        assertTrue(trace.events().none { "native-assistant-from-system" in it })
    }

    @Test fun `switching off a toggle shown on from the system enables the assistant without the warning`() = runTest {
        installAssistantPackage("com.byd.autovoice", PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)
        installAssistantPackage("com.byd.vrassistant", PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        coEvery { helperBootstrap.ensureRunning() } returns true
        assertTrue(vm.uiState.value.disableNativeAssistant)

        vm.toggleDisableNativeAssistant(false)
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.showDisableNativeAssistantDialog)
        assertFalse(vm.uiState.value.disableNativeAssistant)
        assertEquals("false", settingsDao.map[SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT])
        coVerify(exactly = 1) { helperClient.setAppHidden("com.byd.autovoice", false) }
        coVerify(exactly = 1) { helperClient.setAppHidden("com.byd.vrassistant", false) }
    }

    @Test fun `switching the native assistant toggle off goes without the warning`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        coEvery { helperBootstrap.ensureRunning() } returns true
        vm.setDisableNativeAssistant(true)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.toggleDisableNativeAssistant(false)
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(vm.uiState.value.showDisableNativeAssistantDialog)
        assertFalse(vm.uiState.value.disableNativeAssistant)
        assertEquals("false", settingsDao.map[SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT])
        coVerify { helperClient.setAppHidden("com.byd.autovoice", false) }
    }

    /** One voice-settings case: prefs before the view model starts, one action, then what state and prefs show. */
    private class VoiceSettingCase(
        val label: String,
        val prefsBefore: (SharedPreferences.Editor) -> Unit = {},
        val act: (SettingsViewModel) -> Unit = {},
        val check: (SettingsViewModel, SharedPreferences) -> Unit,
        val engineReloads: Int? = null,
        val engineSpeaks: Int? = null,
    )

    private val voiceSettingCases by lazy {
        listOf(
            VoiceSettingCase(
                "setVoiceEnabled persists and mirrors into voice prefs",
                act = { it.setVoiceEnabled(true) },
                check = { vm, prefs ->
                    assertTrue(vm.uiState.value.voiceEnabled)
                    assertTrue(prefs.getBoolean(VoiceSettingsKeys.VOICE_ENABLED, false))
                },
            ),
            VoiceSettingCase(
                "setTtsEnabled persists and mirrors to voice prefs",
                act = { it.setTtsEnabled(true) },
                check = { vm, prefs ->
                    assertTrue(vm.uiState.value.ttsEnabled)
                    assertTrue(prefs.getBoolean(VoiceSettingsKeys.TTS_ENABLED, false))
                },
            ),
            VoiceSettingCase(
                "setTtsVoice persists, mirrors to voice prefs, and reloads the engine",
                act = { it.setTtsVoice("irina") },
                check = { vm, prefs ->
                    assertEquals("irina", vm.uiState.value.ttsVoice)
                    assertEquals("irina", prefs.getString("tts_voice", null))
                },
                engineReloads = 1,
            ),
            VoiceSettingCase(
                "agent identity initializes from voice prefs",
                prefsBefore = { it.putString("agent_name", "Лео").putString("agent_persona", "snarky") },
                check = { vm, _ ->
                    assertEquals("Лео", vm.uiState.value.agentName)
                    assertEquals("snarky", vm.uiState.value.agentPersona)
                },
            ),
            VoiceSettingCase(
                "setTtsRate persists, mirrors to voice prefs, and reloads the engine",
                act = { it.setTtsRate(1.2f) },
                check = { vm, prefs ->
                    assertEquals(1.2f, vm.uiState.value.ttsRate)
                    assertEquals(1.2f, prefs.getFloat("tts_rate", -1f))
                },
                engineReloads = 1,
            ),
            VoiceSettingCase(
                "setTtsLiveliness persists, mirrors to voice prefs, and reloads the engine",
                act = { it.setTtsLiveliness(80) },
                check = { vm, prefs ->
                    assertEquals(80, vm.uiState.value.ttsLiveliness)
                    assertEquals(80, prefs.getInt("tts_liveliness", -1))
                },
                engineReloads = 1,
            ),
            VoiceSettingCase(
                "previewVoice reloads the engine and speaks the sample line via speakOffline",
                act = { it.previewVoice() },
                check = { _, _ -> },
                engineReloads = 1,
                engineSpeaks = 1,
            ),
        )
    }

    @Test fun `voice settings reach state and the voice prefs, and the engine reloads where it should`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        for (c in voiceSettingCases) {
            val editor = prefs.edit().clear()
            c.prefsBefore(editor)
            editor.commit()
            val ttsModelManager = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
            coEvery { ttsModelManager.isReady(com.dika.voice.tts.TtsVoiceCatalog.byId("irina")) } returns true
            val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)

            val vm = buildViewModel(ttsModelManager = ttsModelManager, ttsEngine = ttsEngine)
            testDispatcher.scheduler.advanceUntilIdle()
            c.act(vm)
            testDispatcher.scheduler.advanceUntilIdle()

            try {
                c.check(vm, prefs)
                c.engineReloads?.let { verify(exactly = it) { ttsEngine.reload() } }
                c.engineSpeaks?.let { verify(exactly = it) { ttsEngine.speakOffline(any()) } }
            } catch (e: AssertionError) {
                throw AssertionError("case: ${c.label}: ${e.message}", e)
            }
        }
    }

    @Test fun `voice toggles load from the voice config store`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val wakeId = com.dika.voice.input.WakeWords.DEFAULT.id
        ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).edit()
            .putBoolean(VoiceSettingsKeys.VOICE_ENABLED, false)
            .putBoolean(VoiceSettingsKeys.TTS_ENABLED, false)
            .putBoolean(VoiceSettingsKeys.WAKE_WORD_ENABLED, true)
            .putString(VoiceSettingsKeys.WAKE_WORD_ID, wakeId)
            .putInt(VoiceSettingsKeys.VOICE_KEYCODE, 321)
            .commit()
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.voiceEnabled)
        assertFalse(state.ttsEnabled)
        assertTrue(state.wakeWordEnabled)
        assertEquals(wakeId, state.wakeWordId)
        assertEquals(321, state.voiceKeycode)
    }

    // «Прослушать» on MiniMax without its own key: MiniMax cannot be selected, so the source stays
    // and nothing plays (no live line, no recorded sample). The other rows: the listen tests below.
    @Test fun `listening to minimax without its key neither selects it nor plays anything`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("tts_source", OnlineVoiceCatalog.GEMINI).commit()
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val voiceSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)
        val vm = buildViewModel(ttsEngine = ttsEngine, voiceSamples = voiceSamples)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.listenOnlineVoice("minimax")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
        verify(exactly = 0) { ttsEngine.speak(any()) }
        verify(exactly = 0) { voiceSamples.play(any(), any(), any()) }
    }

    /**
     * Fix (Finding 3b): enabling Voice must best-effort re-bind the a11y key service (the same
     * daemon call ClusterProjectionManager.enableStarControl uses) — otherwise the PTT key filter
     * (SteeringWheelKeyService) is never bound on a fresh install with no cluster-projection toggle.
     * The daemon must be bootstrapped FIRST: HelperClient only resolves an existing binder, so
     * without ensureRunning() the re-bind silently no-ops when the daemon is not up.
     */
    @Test fun `setVoiceEnabled true bootstraps daemon then triggers accessibility re-bind`() = runTest {
        coEvery { helperBootstrap.ensureRunning() } returns true
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceEnabled(true)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerifyOrder {
            helperBootstrap.ensureRunning()
            helperClient.enableAccessibilityService()
        }
    }

    @Test fun `setVoiceEnabled true skips a11y re-bind when daemon bootstrap fails`() = runTest {
        coEvery { helperBootstrap.ensureRunning() } returns false
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceEnabled(true)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { helperClient.enableAccessibilityService() }
    }

    @Test fun `setVoiceEnabled false does not touch daemon or accessibility re-bind`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceEnabled(false)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 0) { helperBootstrap.ensureRunning() }
        coVerify(exactly = 0) { helperClient.enableAccessibilityService() }
    }

    @Test fun `driver memory facts land in state and forgetAgentMemory clears storage`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        val memory = com.dika.voice.agent.DriverMemory(prefs)
        memory.remember("зовут Андрей")
        memory.remember("любит 22 градуса в салоне")

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, vm.uiState.value.agentMemoryFacts.size)

        vm.forgetAgentMemory()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(emptyList<String>(), vm.uiState.value.agentMemoryFacts)
        assertEquals(emptyList<String>(), com.dika.voice.agent.DriverMemory(prefs).facts())
    }

    // Final review fix, finding 3: a legacy "denis"/"dmitri" id read verbatim into state left no
    // radio row selected in Settings, even though playback already resolves it via byId(). State
    // must resolve through the same catalog lookup so the migrated voice shows selected.
    @Test fun `state resolves a legacy persisted voice id to its migrated catalog id`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
            .edit()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("tts_voice", "denis")
            .apply()

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
    }

    @Test fun `setAgentName and setAgentPersona mirror to voice prefs`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setAgentName("Майк")
        vm.setAgentPersona("engineer")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Майк", vm.uiState.value.agentName)
        assertEquals("engineer", vm.uiState.value.agentPersona)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        assertEquals("Майк", prefs.getString("agent_name", null))
        assertEquals("engineer", prefs.getString("agent_persona", null))
    }

    @Test fun `viewModel mirrors VoiceModelDownloads state for TTS success and ASR storage failure`() = runTest {
        voicePrefs().edit().clear().putString(VoiceLanguage.PREF_KEY, "zh").commit()
        val mb = 1024L * 1024L
        val tts = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        val voice = com.dika.voice.tts.TtsVoiceCatalog.byId("aishell3-m")
        coEvery { tts.download(voice, any()) } returns Result.success(Unit)
        every { tts.isReady(voice) } returns true
        val gigaAm = mockk<com.dika.voice.asr.AsrModelManager>(relaxed = true)
        coEvery { gigaAm.download(any()) } returns Result.failure(
            com.dika.voice.asr.AsrModelManager.InsufficientStorageException(
                requiredBytes = 300 * mb,
                availableBytes = 100 * mb,
            )
        )
        every { gigaAm.isReady() } returns false

        val vm = buildViewModel(ttsModelManager = tts, gigaAmModelManager = gigaAm)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.downloadTtsVoice("aishell3-m")
        vm.downloadLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val specId = com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL.id
        assertTrue("aishell3-m" in vm.uiState.value.ttsReadyVoices)
        assertTrue(specId in vm.uiState.value.asrDownloadFailed)
        assertEquals(SpaceShortfall(requiredMb = 300, availableMb = 100), vm.uiState.value.asrSpaceShortfall[specId])
    }

    @Test fun `downloadAllVoiceModels triggers both the asr and tts downloads for a zh gap`() = runTest {
        voicePrefs().edit().clear().putString(VoiceLanguage.PREF_KEY, "zh").commit()
        // Nothing on disk is ready for zh: both the recognition model and the chosen voice are missing.
        val tts = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        every { tts.isReady(any()) } returns false
        coEvery { tts.download(any(), any()) } returns Result.failure(Exception("stop after call check"))
        val gigaAm = mockk<com.dika.voice.asr.AsrModelManager>(relaxed = true)
        every { gigaAm.isReady() } returns false
        every { gigaAm.isVadReady() } returns false
        coEvery { gigaAm.download(any()) } returns Result.failure(Exception("stop after call check"))

        val vm = buildViewModel(ttsModelManager = tts, gigaAmModelManager = gigaAm)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.downloadAllVoiceModels()
        testDispatcher.scheduler.advanceUntilIdle()

        // ASR bundles the VAD, so the recognition download fired (not a bare VAD), and the voice download too.
        coVerify(atLeast = 1) { gigaAm.download(any()) }
        coVerify(atLeast = 1) { tts.download(any(), any()) }
    }

    @Test fun `downloadLanguageAsrModel survives ViewModel clear`() = runTest {
        voicePrefs().edit().clear().putString(VoiceLanguage.PREF_KEY, "zh").commit()
        val gate = CompletableDeferred<Unit>()
        var ready = false
        var returnedNormally = false
        val gigaAm = mockk<com.dika.voice.asr.AsrModelManager>(relaxed = true)
        every { gigaAm.isReady() } answers { ready }
        coEvery { gigaAm.download(any()) } coAnswers {
            gate.await()
            ready = true
            returnedNormally = true
            Result.success(Unit)
        }

        val holder = buildVoiceModelDownloads(gigaAm = gigaAm)
        val store = androidx.lifecycle.ViewModelStore()
        val vm = buildViewModel(voiceModelDownloads = holder)
        val factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = vm as T
        }
        androidx.lifecycle.ViewModelProvider(store, factory)[SettingsViewModel::class.java]
        testDispatcher.scheduler.advanceUntilIdle()

        val specId = com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL.id
        vm.downloadLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue((holder.state.value.asrProgress[specId] ?: -1) >= 0)

        // Simulate leaving Settings while the download is still in flight.
        store.clear()
        testDispatcher.scheduler.advanceUntilIdle()

        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(returnedNormally)
        assertTrue(specId in holder.state.value.asrReady)
        assertFalse(specId in holder.state.value.asrProgress)
    }

    @Test fun `two ViewModels sharing one VoiceModelDownloads observe and guard the same TTS download`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var ready = false
        val tts = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        every { tts.isReady(any()) } answers {
            ready && firstArg<com.dika.voice.tts.TtsVoice>().id == "aishell3-m"
        }
        coEvery { tts.download(com.dika.voice.tts.TtsVoiceCatalog.byId("aishell3-m"), any()) } coAnswers {
            gate.await()
            ready = true
            Result.success(Unit)
        }

        val holder = buildVoiceModelDownloads(tts = tts)
        val vm1 = buildViewModel(voiceModelDownloads = holder)
        testDispatcher.scheduler.advanceUntilIdle()

        vm1.downloadTtsVoice("aishell3-m")
        testDispatcher.scheduler.advanceUntilIdle()

        val vm2 = buildViewModel(voiceModelDownloads = holder)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("aishell3-m" in vm2.uiState.value.ttsDownloadProgress)

        vm2.downloadTtsVoice("aishell3-m")
        testDispatcher.scheduler.advanceUntilIdle()

        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { tts.download(any(), any()) }
        assertTrue("aishell3-m" in vm2.uiState.value.ttsReadyVoices)
    }

    @Test fun `opening settings re-reads the disk, so a model removed elsewhere shows as not ready`() = runTest {
        // ModelGuardRecovery deletes a GigaAM model that keeps failing to load, outside the holder.
        var onDisk = true
        val gigaAm = mockk<com.dika.voice.asr.AsrModelManager>(relaxed = true)
        every { gigaAm.isReady() } answers { onDisk }

        val specId = com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL.id
        val holder = buildVoiceModelDownloads(gigaAm = gigaAm)
        holder.refresh()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(specId in holder.state.value.asrReady)

        onDisk = false
        val vm = buildViewModel(voiceModelDownloads = holder)
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(specId in vm.uiState.value.asrReady)
    }

    @Test fun `setAgentGender switches selected local voice to its counterpart`() = runTest {
        voicePrefs().edit().clear().putString(VoiceLanguage.PREF_KEY, "zh").commit()
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val vm = buildViewModel(ttsEngine = ttsEngine)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("aishell3-m", vm.uiState.value.ttsVoice) // default voice, male

        vm.setAgentGender("f")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("f", vm.uiState.value.agentGender)
        assertEquals("aishell3-f", vm.uiState.value.ttsVoice)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        assertEquals("f", ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).getString("agent_gender", null))
    }

    @Test fun `setAgentGender is a no-op on the voice when it already matches`() = runTest {
        voicePrefs().edit().clear().putString(VoiceLanguage.PREF_KEY, "zh").commit()
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val vm = buildViewModel(ttsEngine = ttsEngine)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setAgentGender("m") // already male (default voice is aishell3-m)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        verify(exactly = 0) { ttsEngine.reload() }
    }

    // --- Wave N: online TTS source (Gemini/OpenAI via OpenRouter, MiniMax) ---

    @Test fun `setTtsSource persists an online id to voice prefs`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setTtsSource("gemini")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("gemini", vm.uiState.value.ttsSource)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        assertEquals(
            "gemini",
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).getString("tts_source", null)
        )
    }

    @Test fun `setTtsSource minimax is rejected while no key is saved`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setTtsSource("minimax")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(TtsRouter.OFFLINE, vm.uiState.value.ttsSource)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        assertEquals(
            null,
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).getString("tts_source", null)
        )
    }

    @Test fun `setTtsSource minimax is accepted once a key is saved`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setMinimaxKey("mm-key")
        testDispatcher.scheduler.advanceUntilIdle()
        vm.setTtsSource("minimax")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("minimax", vm.uiState.value.ttsSource)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        assertEquals(
            "minimax",
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).getString("tts_source", null)
        )
    }

    @Test fun `setMinimaxKey persists via SettingsRepository and flips minimaxKeySet`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(!vm.uiState.value.minimaxKeySet)

        vm.setMinimaxKey("mm-key")
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value.minimaxKeySet)
        assertEquals("mm-key", settingsDao.map[SettingsRepository.KEY_MINIMAX_TTS_KEY])
    }

    @Test fun `setMinimaxKey with a blank value clears minimaxKeySet`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.setMinimaxKey("mm-key")
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.minimaxKeySet)

        vm.setMinimaxKey("")
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(!vm.uiState.value.minimaxKeySet)
    }

    @Test fun `setMinimaxKey with a blank value resets tts_source from minimax to offline`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.setMinimaxKey("mm-key")
        testDispatcher.scheduler.advanceUntilIdle()
        vm.setTtsSource("minimax")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("minimax", vm.uiState.value.ttsSource)

        vm.setMinimaxKey("")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(TtsRouter.OFFLINE, vm.uiState.value.ttsSource)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        assertEquals(
            TtsRouter.OFFLINE,
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).getString("tts_source", null)
        )
    }

    @Test fun `setMinimaxKey with a blank value leaves a non-minimax source untouched`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.setMinimaxKey("mm-key")
        testDispatcher.scheduler.advanceUntilIdle()
        vm.setTtsSource("gemini")
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setMinimaxKey("")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("gemini", vm.uiState.value.ttsSource)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        assertEquals(
            "gemini",
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).getString("tts_source", null)
        )
    }

    /** Wave 1: the dump carries the agent section — tools and answer of the last turns. */
    @Test fun `the diagnostic header reports the agent journal`() = runTest {
        val journal = com.dika.voice.session.VoiceJournal()
        journal.add(
            com.dika.voice.session.VoiceJournalEntry(
                timestampMs = System.currentTimeMillis(),
                transcript = "закрой окна",
                route = com.dika.voice.session.VoiceJournalEntry.Route.AGENT,
                detail = "Окна закрыты",
                outcome = com.dika.voice.session.VoiceJournalEntry.Outcome.OK,
                tools = listOf(ToolOutcome("vehicle_control", true)),
                answer = "Окна закрыты",
            )
        )
        val vm = buildViewModel(voiceJournal = journal)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.startLogRecording()
        testDispatcher.scheduler.advanceUntilIdle()
        val header = awaitDiagnosticHeader()

        assertTrue("no agent section, was:\n$header", header.contains("--- agent ---"))
        assertTrue("no tool line, was:\n$header", header.contains("vehicle_control:ok"))
        assertTrue("no answer line, was:\n$header", header.contains("answer: Окна закрыты"))
        assertTrue("no voice section, was:\n$header", header.contains("--- voice ---"))
        assertTrue("no counters, was:\n$header", header.contains("sessions=1 nlu_ok=0 automation_ok=0 agent=1 refused=0"))
        assertTrue("no session line, was:\n$header", header.contains("route=agent heard=\"закрой окна\" cmd=- reason=- result=ok"))
    }

    /** #238: the backup section prints the parts of the automatic and of the manual save. */
    @Test fun `the diagnostic header reports the backup parts`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        settingsDao.map[SettingsRepository.KEY_AUTO_BACKUP_PARTS] = "keys,tables"

        vm.startLogRecording()
        testDispatcher.scheduler.advanceUntilIdle()
        val header = awaitDiagnosticHeader()

        assertTrue(header, header.contains("parts: auto=tables,keys manual=tables,settings"))
    }

    /** The trace closes the header: what the app did before the recording, newest event last. */
    @Test fun `the diagnostic header ends with the trace, newest event last`() = runTest {
        val ptt = Trace.event(TraceArea.USER, "ptt", "listening" to false)
        Trace.event(TraceArea.VOICE, "session-start", by = ptt)
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.startLogRecording()
        testDispatcher.scheduler.advanceUntilIdle()
        val header = awaitDiagnosticHeader(until = "voice  session-start #2 by=#1")

        val section = header.substringAfter("--- trace ---\n").substringBefore("===============================")
        val events = section.lines().filter { it.isNotBlank() && !it.startsWith("-- ") }.map { it.substringAfter(' ') }
        assertEquals(listOf("user   ptt listening=false #1", "voice  session-start #2 by=#1"), events)
        assertTrue(header, header.indexOf("--- last crash ---") < header.indexOf("--- trace ---"))
    }

    /**
     * Pins the whole header text as one string, so moving the writer into its own class cannot
     * change a character of what users send us. The reference is `diagnostic-dump/reference-header.txt`.
     */
    @Test fun `the diagnostic header text is pinned as a whole`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        // The header prints process-wide state that another test class in the same JVM may have left behind:
        // the self-heal history and the live state of the cluster projection object. Both start as on a cold start.
        com.dika.app.service.GrantSelfHeal.clearHistory()
        io.mockk.mockkObject(com.dika.app.cluster.ClusterProjectionManager)
        io.mockk.every { com.dika.app.cluster.ClusterProjectionManager.diag() } returns
            com.dika.app.cluster.ClusterProjectionManager.Diag(
                mode = com.dika.app.cluster.ClusterMode.OFF, projectedPackage = null, vdDisplayId = -1,
                directDisplayId = -1, overlayAttached = false, attemptInProgress = false, lastFailure = null,
                directDensityDpi = -1,
            )
        // Every time in the header is printed in the default zone: pin it so the test is the same on any machine.
        val zone = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        try {
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).edit()
                .putString("tts_source", "minimax").putString("tts_voice", "anna").putString("agent_gender", "f")
                .putBoolean("voice_enabled", true).putInt("voice_keycode", 321).commit()
            ctx.getSharedPreferences(com.dika.app.service.BootReceiver.PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(com.dika.app.service.BootReceiver.KEY_CHAIN_LOG, "boot>worker>service").commit()
            ctx.getSharedPreferences(com.dika.app.hud.HudController.PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(com.dika.app.hud.HudController.KEY_ENABLED, true).commit()
            val journal = com.dika.voice.session.VoiceJournal()
            journal.add(
                com.dika.voice.session.VoiceJournalEntry(
                    timestampMs = 1_700_000_000_000L,
                    transcript = "закрой окна",
                    route = com.dika.voice.session.VoiceJournalEntry.Route.AGENT,
                    detail = "Окна закрыты",
                    outcome = com.dika.voice.session.VoiceJournalEntry.Outcome.OK,
                    tools = listOf(ToolOutcome("vehicle_control", true)),
                    answer = "Окна закрыты",
                )
            )
            vehicleKind = com.dika.app.data.nativestack.VehicleKind.EV
            // The hub is a process-wide singleton: another test's route would leak into the
            // pinned hub_snapshot and route_summary lines.
            com.dika.app.navdata.NavGuidanceHub.reset()
            com.dika.app.navdata.NavGuidanceHub.hudWay = 0
            val vm = buildViewModel(voiceJournal = journal)
            testDispatcher.scheduler.advanceUntilIdle()
            fillHeaderSettings()
            testDispatcher.scheduler.advanceUntilIdle()

            stubHeaderCollaborators()

            vm.startLogRecording()
            testDispatcher.scheduler.advanceUntilIdle()
            val header = awaitDiagnosticHeader(until = "===============================")
            // The only lines the set-up cannot fix; everything else is compared character for character.
            val normalized = normalizePinnedHeader(header)
            val reference = javaClass.getResourceAsStream("/diagnostic-dump/reference-header.txt")!!
                .bufferedReader().use { it.readText() }
            assertEquals(reference, normalized)
        } finally {
            java.util.TimeZone.setDefault(zone)
            io.mockk.unmockkObject(com.dika.app.cluster.ClusterProjectionManager)
        }
    }

    private fun normalizePinnedHeader(header: String): String = header
        // timestamp: the moment the header was written.
        .replace(Regex("(?m)^timestamp: \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}$"), "timestamp: <now>")
        // app: the version name and code move with every release.
        .replace(Regex("(?m)^(app: \\S+) v\\S+ \\(code=\\d+\\)$"), "$1 v<version> (code=<code>)")
        // theme: process-wide static snapshot may vary if another test touched ThemeModeController.
        .replace(
            Regex("(?m)^theme: mode=\\S+ isDark=(true|false) source=\\S+ uiMode=\\S+ ui_platformized=(true|false) car_screen_mode=\\S+ car_day_or_night=\\S+ light_day_night_fid=\\S+ lightSide=\\S+ lightLow=\\S+$"),
            "theme: <snapshot>",
        )
        // input devices: /proc/bus/input/devices is absent on macOS and present on Linux CI.
        .replace(
            Regex("(?s)--- input devices ---\\n.*?\\n--- autostart ---"),
            "--- input devices ---\n<input-devices>\n--- autostart ---",
        )
        // storage: device code differs per sandbox, free space differs per machine.
        .replace(Regex("(?m)^device_code=\\S+$"), "device_code=<code>")
        .replace(Regex("(?m)^data_free=\\d+MB data_total=\\d+MB$"), "data_free=<free>MB data_total=<total>MB")

    /** The stored settings the pinned header prints; fixed values only. */
    private fun fillHeaderSettings() {
        settingsDao.map.putAll(
            mapOf(
                SettingsRepository.KEY_BATTERY_CAPACITY to "72,9",
                SettingsRepository.KEY_WEBHOOK_ENABLED to "true",
                SettingsRepository.KEY_WEBHOOK_URL to "https://example.com/hook",
                SettingsRepository.KEY_CAR_MODEL_NAME to "byd:leopard3",
                SettingsRepository.KEY_CHARGING_BASELINE_SOC to "64",
                SettingsRepository.KEY_LAST_MILEAGE_KM to "12345.5",
                SettingsRepository.KEY_LAST_STATE_TS to "1700000000000",
                SettingsRepository.KEY_CATCHUP_JOURNAL to "2023-11-14 22:13:20 STILL_CHARGING soc=64",
                SettingsRepository.KEY_AUTO_BACKUP_PERIOD to "daily",
                SettingsRepository.KEY_AUTO_BACKUP_LAST_TS to "1700000000000",
                SettingsRepository.KEY_AUTO_BACKUP_LAST_RESULT to "ok",
                SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT to "true",
                "trip1_reset_ts" to "1700000000000",
                "trip1_corr_km" to "1.5",
            )
        )
    }

    /** What the relaxed collaborators answer while the pinned header is written. */
    private fun stubHeaderCollaborators() {
        coEvery { ruleDao.getAllList() } returns listOf(
            com.dika.app.data.local.entity.RuleEntity(
                id = 7, name = "Morning", triggers = "[]", actions = "[]", lastTriggeredAt = 1_700_000_000_000L,
            )
        )
        coEvery { automationEngine.serviceStartDumpLine() } returns "service_start: fixed"
        coEvery { automationEngine.journalDumpLines() } returns listOf("journal line 1", "journal line 2")
        every { automationEngine.paramSnapshotLine(any()) } returns "params: fixed"
        every { hudController.status } returns kotlinx.coroutines.flow.MutableStateFlow(
            com.dika.app.hud.HudController.Status.ON
        )
        every { hudController.mode() } returns 2
        every { hudController.diag() } returns com.dika.app.hud.HudController.HudDiag(
            framesSent = 10, lastFrameTs = 20, lastRc = 0, nonZeroRcCount = 1,
        )
        every { blindSpotController.dumpLines() } returns listOf("blind line")
        every { clusterMusicBridge.dumpLines() } returns listOf("music line")
        coEvery { cloudOverWifiManager.dumpLine() } returns "cloud_over_wifi: fixed"
        coEvery { fidPushChannel.diagnosticsSnapshot() } returns listOf("push line")
        coEvery { vehicleWriteLogDao.getLatest(any()) } returns listOf(
            com.dika.app.data.local.entity.VehicleWriteLogEntity(
                ts = 1_700_000_000_000L, actionName = "seat_heat", dev = 1, fid = 2, requested = 3,
                readback = 3, status = 0, error = null, validated = true,
            )
        )
        val pair = com.dika.app.split.SplitPair("pkg.narrow", "pkg.wide", com.dika.app.split.SplitSide.LEFT)
        every { splitPreferences.getLastPair() } returns pair
        every { splitPreferences.getMenuPair() } returns pair
        every { splitPreferences.getSessionPair() } returns pair
        every { splitPreferences.isFeatureEnabled() } returns true
        every { splitPreferences.getSteeringKeyCode() } returns 322
        every { splitSessionManager.state } returns kotlinx.coroutines.flow.MutableStateFlow<com.dika.app.split.SplitSessionState>(
            com.dika.app.split.SplitSessionState.Active(pair, 11, 12)
        )
        every { splitSessionManager.departedPanePkgs() } returns setOf("pkg.gone")
        every { windowChannelStore.winner() } returns com.dika.app.data.vehicle.WindowChannel.PERCENT
        every { helperBootstrap.daemonEverAlive() } returns true
        every { helperBootstrap.lastSpawnFailure() } returns com.dika.app.data.vehicle.HelperBootstrap.SpawnFailure(
            1_700_000_000_000L, com.dika.app.data.vehicle.HelperBootstrap.SpawnFailReason.ADB_UNREACHABLE, "detail one\ndetail two",
        )
        coEvery { helperClient.isAlive() } returns true
        coEvery { helperClient.readBatch(any()) } answers {
            firstArg<List<com.dika.app.data.vehicle.BatchReadItem>>().mapIndexed { i, _ -> 0 to (i % 3) }
        }
    }

    /** The header lands on the real Dispatchers.IO, which the test scheduler cannot advance.
     *  [until] is a text the finished header contains. */
    private fun awaitDiagnosticHeader(timeoutMs: Long = 10_000, until: String = "--- settings ---"): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val file = listOf(publicDumpDir(), fallbackDumpDir())
                .flatMap { it.listFiles()?.toList() ?: emptyList() }
                .filter { it.name.startsWith("dika_logs_") }
                .maxByOrNull { it.lastModified() }
            val text = file?.readText().orEmpty()
            if (text.contains(until)) return text
            Thread.sleep(10)
        }
        throw AssertionError("no diagnostic header was written within $timeoutMs ms")
    }

    @Test fun `testAgentModel on Answer sets result with seconds and answer prefix`() = runTest {
        coEvery { agentOrchestrator.ask(any()) } returns AgentOutcome.Answer("Заряд батареи 62 процента.")
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.testAgentModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val result = vm.uiState.value.modelTestResult
        assertTrue(result != null)
        assertTrue(result!!.contains(Regex("""\d+\.\d""")))
        assertTrue(result.contains("Заряд батареи 62 процента."))
        assertTrue(!vm.uiState.value.modelTestRunning)
    }

    @Test fun `testAgentModel on Error sets result with error prefix`() = runTest {
        coEvery { agentOrchestrator.ask(any()) } returns AgentOutcome.Error(AgentErrorCode.NO_CONNECTION)
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.testAgentModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val ctx: Context = ApplicationProvider.getApplicationContext()
        val expected = ctx.getString(
            com.dika.app.R.string.settings_error_with_message,
            VoiceOverlayText.agentError(
                AgentErrorCode.NO_CONNECTION,
                VoiceLanguage.fromCode(vm.uiState.value.voiceLanguage),
            ),
        )
        assertEquals(expected, vm.uiState.value.modelTestResult)
        assertTrue(!vm.uiState.value.modelTestRunning)
    }

    @Test fun `testAgentModel second tap while running is ignored`() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { agentOrchestrator.ask(any()) } coAnswers {
            gate.await()
            AgentOutcome.Answer("ok")
        }
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.testAgentModel()
        testDispatcher.scheduler.runCurrent() // in flight, suspended on gate
        assertTrue(vm.uiState.value.modelTestRunning)

        vm.testAgentModel() // second tap while running — must be ignored
        testDispatcher.scheduler.runCurrent()

        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { agentOrchestrator.ask(any()) }
    }

    // Wave O T3: stored "openai" tts_source must be migrated to "offline" on first load,
    // because the OpenAI TTS backend was removed (model not available on OpenRouter).
    @Test fun `stored openai tts_source is migrated to offline on load and prefs are rewritten`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
            .edit()
            .putString("tts_source", "openai")
            .apply()

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("offline", vm.uiState.value.ttsSource)
        assertEquals(
            "offline",
            ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).getString("tts_source", null)
        )
    }

    @Test
    fun `resetTripSourceDetection also clears the energydata import watermark (#348)`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        // A watermark poisoned by a future-dated energydata row, and a source fingerprint that
        // would make the next sync skip the unchanged file.
        settingsDao.map[SettingsRepository.KEY_LAST_ENERGYDATA_IMPORT_TS] = "4102444800" // 2100-01-01
        ctx.getSharedPreferences("energydata_sync", Context.MODE_PRIVATE).edit()
            .putLong("lastModified", 1L).putLong("fileSize", 2L).putString("filePath", "/x").commit()

        vm.resetTripSourceDetection()
        testDispatcher.scheduler.advanceUntilIdle()

        verify(exactly = 1) { energyDataDeadDetector.reset() }
        assertEquals(
            "reset must clear the import watermark",
            0L,
            SettingsRepository(settingsDao, mockk(relaxed = true)).getLastEnergyImportTs(),
        )
        assertFalse(
            "reset must also forget the source fingerprint so the next sync re-reads the file",
            ctx.getSharedPreferences("energydata_sync", Context.MODE_PRIVATE).contains("lastModified"),
        )
    }

    @Test
    fun `dumpFids calls ensureRunning before helperClient dumpFids (C-3)`() = runTest {
        // C-3: ensureRunning must be called before dumpFids so a stale old-format daemon is
        // replaced before the TX_DUMP_FIDS call is attempted.
        //
        // Anti-vacuity: removing helperBootstrap.ensureRunning() from SettingsViewModel.dumpFids()
        // makes "ensureRunning" absent from callOrder, failing the assertEquals assertion.
        val callOrder = mutableListOf<String>()
        coEvery { helperBootstrap.ensureRunning() } answers { callOrder += "ensureRunning"; true }
        coEvery { helperClient.dumpFids() } answers { callOrder += "dumpFids"; DumpFidsResult.BinderAbsent }
        val vm = buildViewModel()
        vm.dumpFids()
        awaitFidDumpDone(vm)
        assertEquals(
            "ensureRunning must be called before dumpFids",
            listOf("ensureRunning", "dumpFids"),
            callOrder,
        )
    }

    @Test
    fun `dumpFids sets unavailable error status when helperClient returns BinderAbsent`() = runTest {
        coEvery { helperClient.dumpFids() } returns DumpFidsResult.BinderAbsent
        val vm = buildViewModel()
        vm.dumpFids()
        // dumpFids() runs on the real Dispatchers.IO, which the test scheduler cannot advance.
        val status = awaitFidDumpDone(vm)
        // settings_fid_dump_error_unavailable renders as "демон недоступен" (RU) or "daemon unavailable" (EN).
        assertTrue(
            "BinderAbsent must map to unavailable string, was: $status",
            status.contains("daemon") || status.contains("демон"),
        )
    }

    @Test
    fun `dumpFids sets read-error status when helperClient returns ReadError`() = runTest {
        coEvery { helperClient.dumpFids() } returns DumpFidsResult.ReadError("status=-1 at chunk 0")
        val vm = buildViewModel()
        vm.dumpFids()
        // dumpFids() runs on the real Dispatchers.IO, which the test scheduler cannot advance.
        val status = awaitFidDumpDone(vm)
        // settings_fid_dump_error_read renders as "ошибка чтения: ..." (RU) or "read error: ..." (EN).
        // Also must NOT use the unavailable string (would be the wrong failure kind).
        assertTrue(
            "ReadError must map to read-error string, was: $status",
            status.contains("read error") || status.contains("ошибка чтения"),
        )
        assertFalse(
            "ReadError must not map to unavailable string, was: $status",
            status.contains("daemon") || status.contains("демон"),
        )
    }

    @Test
    fun `dumpFids sets empty-firmware status when helperClient returns Success with blank string`() = runTest {
        coEvery { helperClient.dumpFids() } returns DumpFidsResult.Success("")
        val vm = buildViewModel()
        vm.dumpFids()
        // dumpFids() runs on the real Dispatchers.IO, which the test scheduler cannot advance.
        val status = awaitFidDumpDone(vm)
        // Matches both English ("empty") and Russian ("пуст") renderings of the status string.
        assertTrue(
            "Success blank dump must show empty-firmware status, was: $status",
            status.contains("empty") || status.contains("пуст"),
        )
    }

    // ---------------------------------------------------------------------------
    // W6-F4: the dump must land straight in the public Download folder so the user
    // can reach it with a file manager or adb pull (filesDir was unreachable). No
    // subfolder: CSV export, backup, APK update and the log export all write there too.
    // ---------------------------------------------------------------------------

    private fun publicDumpDir(): File =
        android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS
        )

    private fun fallbackDumpDir(): File =
        ApplicationProvider.getApplicationContext<Context>().getExternalFilesDir(null)!!

    private fun dumpFilesIn(dir: File): List<File> =
        dir.listFiles { _, name -> name.startsWith("fid-dump-") && name.endsWith(".txt") }
            ?.toList() ?: emptyList()

    /** Download is shared with other exports — clear only our own dumps, never the folder. */
    private fun clearDumpsIn(dir: File) = dumpFilesIn(dir).forEach { it.delete() }

    @Test
    fun `openRestorePicker lists backups into the state, close clears it`() = runTest {
        val files = listOf(File("/sdcard/Download/dika_backup_2.zip"), File("/sdcard/Download/dika_backup_1.zip"))
        backupManager = mockk { every { listBackups() } returns files }
        val vm = buildViewModel().apply { ioDispatcher = testDispatcher }
        assertNull(vm.uiState.value.restoreCandidates)

        vm.openRestorePicker()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(files, vm.uiState.value.restoreCandidates)

        vm.closeRestorePicker()
        assertNull(vm.uiState.value.restoreCandidates)
    }

    @Test
    fun `a picked backup opens the parts dialog with the parts its manifest lists`() = runTest {
        val file = File("/sdcard/Download/dika_backup_1.zip")
        val parts = setOf(com.dika.app.data.backup.BackupPart.TABLES)
        backupManager = mockk { every { archiveParts(file) } returns parts }
        val vm = buildViewModel().apply { ioDispatcher = testDispatcher }

        vm.pickRestoreFile(file)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(RestoreChoice(file, parts), vm.uiState.value.restoreChoice)
        vm.dismissRestoreChoice()
        assertNull(vm.uiState.value.restoreChoice)
    }

    @Test
    fun `restoreConfig ignores a second restore while the first one runs`() = runTest {
        val file = File("/sdcard/Download/dika_backup_1.zip")
        val parts = setOf(com.dika.app.data.backup.BackupPart.TABLES)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        backupManager = mockk { every { restore(file, parts) } answers { calls.incrementAndGet(); error("broken") } }
        val vm = buildViewModel().apply { ioDispatcher = testDispatcher }

        vm.restoreConfig(file, parts)
        assertTrue(vm.uiState.value.restoreInProgress)
        vm.restoreConfig(file, parts)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, calls.get())
        assertFalse(vm.uiState.value.restoreInProgress)
        assertTrue(vm.uiState.value.configStatus!!.contains("broken"))
    }

    @Test
    fun `openRestorePicker ignores repeated taps while a scan runs`() = runTest {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        backupManager = mockk { every { listBackups() } answers { calls.incrementAndGet(); emptyList() } }
        val vm = buildViewModel().apply { ioDispatcher = testDispatcher }

        vm.openRestorePicker()          // job created, not yet run on StandardTestDispatcher
        vm.openRestorePicker()
        vm.openRestorePicker()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, calls.get())
    }

    @Test
    fun `closeRestorePicker during a scan drops the scan result`() = runTest {
        val files = listOf(File("/sdcard/Download/dika_backup_1.zip"))
        lateinit var vm: SettingsViewModel
        // The scan closes the picker from inside listBackups(): ensureActive() after it must drop the result.
        backupManager = mockk { every { listBackups() } answers { vm.closeRestorePicker(); files } }
        vm = buildViewModel().apply { ioDispatcher = testDispatcher }

        vm.openRestorePicker()
        testDispatcher.scheduler.advanceUntilIdle()

        assertNull(vm.uiState.value.restoreCandidates)
    }

    /**
     * dumpFids() runs on the real [Dispatchers.IO], so the test scheduler cannot advance it —
     * poll the status until it leaves the "in progress" state.
     */
    private fun awaitFidDumpDone(vm: SettingsViewModel, timeoutMs: Long = 10_000): String {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val inProgress = ctx.appLocalizedContext()
            .getString(com.dika.app.R.string.settings_fid_dump_in_progress)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val status = vm.uiState.value.fidDumpStatus
            if (status != null && status != inProgress) return status
            Thread.sleep(10)
        }
        throw AssertionError("dumpFids did not finish within $timeoutMs ms")
    }

    @Test
    fun `dumpFids writes into the public Download folder keeping the 3-line header (W6-F4)`() = runTest {
        // Anti-vacuity: any other target (filesDir, or a DiKa/ subfolder) leaves Download
        // itself empty and the size assertion fails.
        clearDumpsIn(publicDumpDir())
        val dump = "FID_A=1\nFID_B=2\n"
        coEvery { helperClient.dumpFids() } returns DumpFidsResult.Success(dump)
        val vm = buildViewModel()

        vm.dumpFids()
        val status = awaitFidDumpDone(vm)

        val files = dumpFilesIn(publicDumpDir())
        assertEquals("dump must be written straight to Download, status was: $status", 1, files.size)
        val file = files.single()
        assertTrue(
            "file name must stay fid-dump-<yyyyMMdd-HHmmss>.txt, was ${file.name}",
            Regex("""fid-dump-\d{8}-\d{6}\.txt""").matches(file.name),
        )
        val lines = file.readText().lines()
        // Full structure, not just the prefix: dropping the version code, the timestamp, the
        // build id or the double space between model and build must fail the assertions.
        assertTrue(
            "line 1 must be 'DiKa <name> (<code>), <yyyy-MM-dd HH:mm>', was: ${lines[0]}",
            Regex("""^DiKa .+ \(\d+\), \d{4}-\d{2}-\d{2} \d{2}:\d{2}$""").matches(lines[0]),
        )
        assertTrue(
            "line 2 must be 'model: <model>  build: <build>' (double space), was: ${lines[1]}",
            Regex("""^model: .+ {2}build: .+$""").matches(lines[1]),
        )
        assertEquals("line 3 must be the separator", "---", lines[2])
        assertEquals("body must be the raw dump", dump, file.readText().substringAfter("---\n"))
        // Path shape only. The share sheet cannot be asserted here: Robolectric puts
        // getExternalStorageDirectory() under external-cache/ while the public Download lives
        // under external-files/, so <external-path path="Download/"> never matches in tests.
        // The fallback branch, whose root IS resolvable, carries the share assertion instead.
        assertTrue(
            "status must end with the visible path without a subfolder, was: $status",
            status.endsWith("Download/${file.name}"),
        )
    }

    @Test
    fun `dumpFids keeps a two-file rolling window in the public folder (W6-F4)`() = runTest {
        // Anti-vacuity: pointing the cleanup at any other folder leaves all 3 files here.
        val dir = publicDumpDir().apply { mkdirs() }
        clearDumpsIn(dir)
        val oldest = File(dir, "fid-dump-20200101-000000.txt").apply {
            writeText("oldest"); setLastModified(1_000_000L)
        }
        val newer = File(dir, "fid-dump-20200102-000000.txt").apply {
            writeText("newer"); setLastModified(2_000_000L)
        }
        coEvery { helperClient.dumpFids() } returns DumpFidsResult.Success("FID_A=1\n")
        val vm = buildViewModel()

        vm.dumpFids()
        val status = awaitFidDumpDone(vm)

        val names = dumpFilesIn(dir).map { it.name }
        assertEquals("rolling window must keep exactly 2 dumps, was $names (status: $status)", 2, names.size)
        assertFalse("oldest dump must be deleted", oldest.exists())
        assertTrue("most recent previous dump must survive", newer.exists())
    }

    @Test
    fun `dumpFids falls back to app external files dir when public folder is unavailable (W6-F4)`() = runTest {
        // Force the public candidate to fail by making Download read-only. (Replacing it with a
        // regular file does not work: the Robolectric shadow re-creates the public dir on every
        // getExternalStoragePublicDirectory() call.)
        val publicDir = publicDumpDir().apply { mkdirs(); setWritable(false) }
        assertFalse(
            "precondition: Download must be non-writable for this test (are you running as root?)",
            publicDir.canWrite(),
        )
        clearDumpsIn(fallbackDumpDir())
        try {
            coEvery { helperClient.dumpFids() } returns DumpFidsResult.Success("FID_A=1\n")
            val vm = buildViewModel()

            vm.dumpFids()
            val status = awaitFidDumpDone(vm)

            val files = dumpFilesIn(fallbackDumpDir())
            assertEquals("dump must land in the getExternalFilesDir fallback, status: $status", 1, files.size)
            assertFalse(
                "fallback must not surface an error, status: $status",
                status.contains("Ошибка") || status.contains("Error"),
            )
            assertTrue("status must name the saved file, was: $status", status.contains(files.single().name))
        } finally {
            publicDir.setWritable(true)
        }
    }

    // --- Tariff periods: the unique start date and the reach of a recalculation ---

    private val augustStart = 1_754_006_400_000L   // 01.08.2026
    private val septemberStart = 1_756_684_800_000L // 01.09.2026

    private fun twoPeriods() = FakeTariffPeriodDao(
        listOf(
            TariffPeriodEntity(id = 1, startTs = augustStart, homeRate = 0.10, dcRate = 0.50),
            TariffPeriodEntity(id = 2, startTs = septemberStart, homeRate = 0.20, dcRate = 0.60),
        )
    )

    @Test
    fun `saving a period onto a date another one holds is refused instead of crashing`() = runTest {
        val dao = twoPeriods()
        tariffPeriodDaoOverride = dao
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveTariffPeriod(dao.rows.first { it.id == 2L }.copy(startTs = augustStart))
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue("the dialog must say why", vm.uiState.value.tariffPeriodError != null)
        assertEquals(septemberStart, dao.rows.first { it.id == 2L }.startTs)
        assertEquals(2, dao.rows.size)
    }

    // The earliest period also prices everything before its own date, so editing or deleting
    // it has to re-price the whole history, not just the span from its start.
    @Test
    fun `editing the earliest period recalculates the whole history`() = runTest {
        val dao = twoPeriods()
        tariffPeriodDaoOverride = dao
        val calculator = mockk<com.dika.app.domain.cost.CostCalculator>(relaxed = true)
        exportCostCalculator = calculator
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveTariffPeriod(dao.rows.first { it.id == 1L }.copy(homeRate = 0.99))
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { calculator.recalculate(0L, Long.MAX_VALUE) }
    }

    @Test
    fun `deleting the earliest period recalculates the whole history`() = runTest {
        val dao = twoPeriods()
        tariffPeriodDaoOverride = dao
        val calculator = mockk<com.dika.app.domain.cost.CostCalculator>(relaxed = true)
        exportCostCalculator = calculator
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.deleteTariffPeriod(dao.rows.first { it.id == 1L })
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { calculator.recalculate(0L, Long.MAX_VALUE) }
        assertEquals(1, dao.rows.size)
    }

    @Test
    fun `editing a later period recalculates only from its own date`() = runTest {
        val dao = twoPeriods()
        tariffPeriodDaoOverride = dao
        val calculator = mockk<com.dika.app.domain.cost.CostCalculator>(relaxed = true)
        exportCostCalculator = calculator
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveTariffPeriod(dao.rows.first { it.id == 2L }.copy(homeRate = 0.42))
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { calculator.recalculate(septemberStart, Long.MAX_VALUE) }
    }

    // DM-i (#184): the litre price is part of a period, so a new price re-prices from its date only.
    @Test
    fun `a new period with a litre price recalculates only from its own date`() = runTest {
        val dao = twoPeriods()
        tariffPeriodDaoOverride = dao
        val calculator = mockk<com.dika.app.domain.cost.CostCalculator>(relaxed = true)
        exportCostCalculator = calculator
        vehicleKind = com.dika.app.data.nativestack.VehicleKind.HYBRID
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        val octoberStart = 1_759_276_800_000L // 01.10.2026

        vm.saveTariffPeriod(
            TariffPeriodEntity(startTs = octoberStart, homeRate = 0.20, dcRate = 0.60, fuelPricePerLiter = 2.5)
        )
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { calculator.recalculate(octoberStart, Long.MAX_VALUE) }
        coVerify(exactly = 0) { calculator.recalculate(0L, any()) }
        assertEquals(2.5, dao.rows.single { it.startTs == octoberStart }.fuelPricePerLiter!!, 0.0)
        assertNull(dao.rows.single { it.startTs == septemberStart }.fuelPricePerLiter)
    }

    // --- Sharing a saved log (#380) ---

    private fun savedLog(bytes: Long = 10): File =
        File.createTempFile("dika_logs_", ".txt").apply {
            deleteOnExit()
            java.io.RandomAccessFile(this, "rw").use { it.setLength(bytes) }
        }

    /** A VM whose recorder goes idle -> recording -> stopped at [log]. */
    private fun vmWithStoppedLog(log: File): SettingsViewModel {
        val recorder = kotlinx.coroutines.flow.MutableStateFlow(com.dika.app.diagnostics.LogRecorder.State())
        logRecorderState = recorder
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        recorder.value = com.dika.app.diagnostics.LogRecorder.State(isRecording = true, filePath = log.absolutePath)
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.canShareLog)
        recorder.value = com.dika.app.diagnostics.LogRecorder.State(
            lastStopped = com.dika.app.diagnostics.LogRecorder.Stopped(log.absolutePath, 0),
        )
        testDispatcher.scheduler.advanceUntilIdle()
        return vm
    }

    @Test
    fun `the share button shows only for a saved log`() = runTest {
        val log = savedLog()
        assertTrue(vmWithStoppedLog(log).uiState.value.canShareLog)

        logRecorderState = null
        val idle = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(idle.uiState.value.canShareLog)
    }

    @Test
    fun `canShareLog requires a saved log and no active recording`() {
        assertFalse(SettingsUiState().canShareLog)
        assertFalse(
            SettingsUiState(
                lastLogPath = "/tmp/log.txt",
                isRecordingLogs = true,
            ).canShareLog,
        )
        assertTrue(
            SettingsUiState(
                lastLogPath = "/tmp/log.txt",
                isRecordingLogs = false,
            ).canShareLog,
        )
    }

    // --- Step 4c: custom currency ---

    @Test
    fun `saveCustomCurrency trims and persists custom currency and symbol`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.saveCustomCurrency("  сомони ")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SettingsRepository.CUSTOM_CURRENCY_CODE, vm.uiState.value.currency)
        assertEquals("сомони", vm.uiState.value.currencySymbol)
        assertEquals(
            SettingsRepository.Currency(SettingsRepository.CUSTOM_CURRENCY_CODE, "сомони"),
            settingsRepo.getCurrency(),
        )
    }

    @Test
    fun `saveCustomCurrency ignores blank input and leaves state and storage unchanged`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.saveCurrency("RUB")
        testDispatcher.scheduler.advanceUntilIdle()
        val storageBefore = settingsDao.map.toMap()

        vm.saveCustomCurrency("   ")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("RUB", vm.uiState.value.currency)
        assertEquals("₽", vm.uiState.value.currencySymbol)
        assertEquals(storageBefore, settingsDao.map)
    }

    @Test
    fun `saveCustomCurrency caps symbol at CUSTOM_CURRENCY_MAX_CHARS in state and storage`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        val longText = "abcdefghijk"
        val expectedSymbol = longText.take(SettingsRepository.CUSTOM_CURRENCY_MAX_CHARS)

        vm.saveCustomCurrency(longText)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(SettingsRepository.CUSTOM_CURRENCY_CODE, vm.uiState.value.currency)
        assertEquals(expectedSymbol, vm.uiState.value.currencySymbol)
        assertEquals(expectedSymbol, settingsDao.map[SettingsRepository.KEY_CURRENCY_CUSTOM])
        assertEquals(
            SettingsRepository.Currency(SettingsRepository.CUSTOM_CURRENCY_CODE, expectedSymbol),
            settingsRepo.getCurrency(),
        )
    }

    @Test
    fun `saveCurrency switches back from custom currency to standard currency and symbol`() = runTest {
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.saveCustomCurrency("сомони")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(SettingsRepository.CUSTOM_CURRENCY_CODE, vm.uiState.value.currency)

        vm.saveCurrency("RUB")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("RUB", vm.uiState.value.currency)
        assertEquals("₽", vm.uiState.value.currencySymbol)
        assertEquals(SettingsRepository.Currency("RUB", "₽"), settingsRepo.getCurrency())
    }

    // A fresh install with empty voice prefs must show default Gemini and Seed voices in settings UI.
    @Test
    fun `onlineVoiceSelection loads defaults for Gemini and Seed when nothing is stored`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("voice", Context.MODE_PRIVATE).edit().clear().commit()

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val selection = vm.uiState.value.onlineVoiceSelection
        assertEquals("Charon", selection[OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.GEMINI, VoiceGender.MALE)])
        assertEquals("Kore", selection[OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE)])
        assertEquals(
            "multi_male_pavel_v3_uranus_bigtts",
            selection[OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.SEED, VoiceGender.MALE)],
        )
        assertEquals(
            "multi_female_audiobookolen_v3_uranus_bigtts",
            selection[OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE)],
        )
    }

    // Picking a Seed male voice must persist it, activate Seed, update UI state, and leave the female voice untouched.
    @Test
    fun `selectOnlineVoice persists voice and source and leaves other gender at default`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        val vladId = "multi_male_vlad_v3_uranus_bigtts"
        vm.selectOnlineVoice(OnlineVoiceCatalog.SEED, vladId)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(vladId, prefs.getString("tts_online_voice_seed_m", null))
        assertEquals(OnlineVoiceCatalog.SEED, prefs.getString("tts_source", null))
        assertEquals(OnlineVoiceCatalog.SEED, vm.uiState.value.ttsSource)
        assertEquals(
            vladId,
            vm.uiState.value.onlineVoiceSelection[OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.SEED, VoiceGender.MALE)],
        )
        assertEquals(
            "multi_female_audiobookolen_v3_uranus_bigtts",
            vm.uiState.value.onlineVoiceSelection[OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE)],
        )
        assertNull(prefs.getString("tts_online_voice_seed_f", null))
    }

    // Tapping preview on an online voice row must save that voice and source and play the recorded sample without live TTS.
    @Test
    fun `listenOnlineVoice with voiceId selects the voice and source and plays the recorded sample`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "ru").commit()
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val voiceSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)

        val vm = buildViewModel(ttsEngine = ttsEngine, voiceSamples = voiceSamples)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.listenOnlineVoice(OnlineVoiceCatalog.GEMINI, "Puck")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Puck", prefs.getString("tts_online_voice_gemini_m", null))
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(
            "Puck",
            vm.uiState.value.onlineVoiceSelection[OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.GEMINI, VoiceGender.MALE)],
        )
        verify(exactly = 1) { voiceSamples.play(OnlineVoiceCatalog.GEMINI, "Puck", VoiceLanguage.RU) }
        verify(exactly = 0) { ttsEngine.speak(any()) }
    }

    // Tapping «Прослушать» on a downloaded offline voice must select it and play the sample instead of live TTS.
    @Test
    fun `listenOfflineVoice on a downloaded voice selects it and plays the recorded sample`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "ru").commit()
        val ttsModelManager = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        every { ttsModelManager.isReady(com.dika.voice.tts.TtsVoiceCatalog.byId("aishell3-f")) } returns true
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val voiceSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)

        val vm = buildViewModel(
            ttsModelManager = ttsModelManager,
            ttsEngine = ttsEngine,
            voiceSamples = voiceSamples,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        vm.listenOfflineVoice("aishell3-f")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-f", prefs.getString("tts_voice", null))
        assertEquals(TtsRouter.OFFLINE, prefs.getString("tts_source", null))
        assertEquals("aishell3-f", vm.uiState.value.ttsVoice)
        assertEquals(TtsRouter.OFFLINE, vm.uiState.value.ttsSource)
        verify(exactly = 1) { voiceSamples.play(TtsRouter.OFFLINE, "aishell3-f", VoiceLanguage.ZH) }
        verify(exactly = 0) { ttsEngine.speakOffline(any()) }
    }

    // Tapping «Прослушать» on an undownloaded offline voice must play its sample without switching the active voice or starting a download.
    @Test
    fun `listenOfflineVoice on an undownloaded voice plays sample only without changing prefs or downloading`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("tts_voice", "aishell3-m")
            .putString("tts_source", OnlineVoiceCatalog.GEMINI)
            .commit()
        val ttsModelManager = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val voiceSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)

        val vm = buildViewModel(
            ttsModelManager = ttsModelManager,
            ttsEngine = ttsEngine,
            voiceSamples = voiceSamples,
        )
        testDispatcher.scheduler.advanceUntilIdle()

        vm.listenOfflineVoice("aishell3-f")
        testDispatcher.scheduler.advanceUntilIdle()

        verify(exactly = 1) { voiceSamples.play(TtsRouter.OFFLINE, "aishell3-f", VoiceLanguage.ZH) }
        assertEquals("aishell3-m", prefs.getString("tts_voice", null))
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        coVerify(exactly = 0) { ttsModelManager.download(any(), any()) }
        verify(exactly = 0) { ttsEngine.speakOffline(any()) }
    }

    // Tapping «Прослушать» on an online source without a specific voiceId must play the selected voice for the active agent gender.
    @Test
    fun `listenOnlineVoice without voiceId selects source and plays default voice for agent gender`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "ru").commit()
        val maleVoiceSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)

        val maleVm = buildViewModel(voiceSamples = maleVoiceSamples)
        testDispatcher.scheduler.advanceUntilIdle()

        maleVm.listenOnlineVoice(OnlineVoiceCatalog.SEED)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(OnlineVoiceCatalog.SEED, prefs.getString("tts_source", null))
        assertEquals(OnlineVoiceCatalog.SEED, maleVm.uiState.value.ttsSource)
        verify(exactly = 1) { maleVoiceSamples.play(OnlineVoiceCatalog.SEED, "multi_male_pavel_v3_uranus_bigtts", VoiceLanguage.RU) }

        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("agent_gender", "f")
            .commit()
        val femaleVoiceSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)

        val femaleVm = buildViewModel(voiceSamples = femaleVoiceSamples)
        testDispatcher.scheduler.advanceUntilIdle()

        femaleVm.listenOnlineVoice(OnlineVoiceCatalog.SEED)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(OnlineVoiceCatalog.SEED, prefs.getString("tts_source", null))
        assertEquals(OnlineVoiceCatalog.SEED, femaleVm.uiState.value.ttsSource)
        verify(exactly = 1) { femaleVoiceSamples.play(OnlineVoiceCatalog.SEED, "multi_female_audiobookolen_v3_uranus_bigtts", VoiceLanguage.RU) }
    }

    // MiniMax has no recorded samples, so tapping «Прослушать» on MiniMax with a saved key must still synthesize live via ttsEngine.
    @Test
    fun `listenOnlineVoice minimax with saved key speaks live and never plays a sample`() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val prefs = ctx.getSharedPreferences("voice", Context.MODE_PRIVATE)
        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "ru").commit()
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val voiceSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)

        val vm = buildViewModel(ttsEngine = ttsEngine, voiceSamples = voiceSamples)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.setMinimaxKey("mm-key")
        testDispatcher.scheduler.advanceUntilIdle()

        vm.listenOnlineVoice("minimax")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("minimax", vm.uiState.value.ttsSource)
        verify(exactly = 1) { ttsEngine.speak(any()) }
        verify(exactly = 0) { voiceSamples.play(any(), any(), any()) }
    }

    // --- Round B: voice language selection, voice/source switching, gender & previews ---

    private fun voicePrefs(): SharedPreferences =
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("voice", Context.MODE_PRIVATE)

    @Test
    fun `loadSettings reads voice_language from voice prefs and defaults unknown or missing to zh`() = runTest {
        val prefs = voicePrefs()

        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "de").commit()
        val deVm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("de", deVm.uiState.value.voiceLanguage)

        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "xx").commit()
        val unknownVm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("zh", unknownVm.uiState.value.voiceLanguage)

        prefs.edit().clear().commit()
        val missingVm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("zh", missingVm.uiState.value.voiceLanguage)
    }

    @Test
    fun `setVoiceLanguage persists code to voice prefs and updates uiState`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear().commit()
        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("en")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("en", vm.uiState.value.voiceLanguage)
        assertEquals("en", prefs.getString(VoiceLanguage.PREF_KEY, null))
    }

    @Test
    fun `setVoiceLanguage RU to EN keeps the Chinese voice and switches source to gemini when no offline voice speaks EN`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("agent_gender", "m")
            .putString("tts_voice", "dmitri")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()
        val ttsModelManager = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        every { ttsModelManager.isReady(TtsVoiceCatalog.byId("dmitri")) } returns true

        val vm = buildViewModel(ttsModelManager = ttsModelManager)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("en")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
    }

    @Test
    fun `setVoiceLanguage RU to EN with a female agent keeps the Chinese voice and switches source to gemini`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("agent_gender", "f")
            .putString("tts_voice", "irina")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()
        val ttsModelManager = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        every { ttsModelManager.isReady(TtsVoiceCatalog.byId("irina")) } returns true

        val vm = buildViewModel(ttsModelManager = ttsModelManager)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("en")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
    }

    @Test
    fun `setVoiceLanguage RU to EN switches to gemini with an OpenRouter key as well`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("agent_gender", "m")
            .putString("tts_voice", "dmitri")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()
        val ttsModelManager = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        every { ttsModelManager.isReady(TtsVoiceCatalog.byId("dmitri")) } returns true

        val vm = buildViewModel(ttsModelManager = ttsModelManager)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.saveOpenRouterApiKey("sk-test")
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("en")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
    }

    @Test
    fun `setVoiceLanguage RU to EN switches to gemini even when the Chinese voice is ready and OpenRouter key is set`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("agent_gender", "m")
            .putString("tts_voice", "dmitri")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()
        val ttsModelManager = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        every { ttsModelManager.isReady(TtsVoiceCatalog.byId("dmitri")) } returns true
        every { ttsModelManager.isReady(TtsVoiceCatalog.byId("aishell3-m")) } returns true

        val vm = buildViewModel(ttsModelManager = ttsModelManager)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.saveOpenRouterApiKey("sk-test")
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("en")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
    }

    @Test
    fun `setVoiceLanguage RU to DE switches minimax to gemini when MiniMax and OpenRouter keys are set`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("tts_source", "minimax")
            .commit()

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        vm.setMinimaxKey("mm-key")
        vm.saveOpenRouterApiKey("sk-test")
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("de")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
    }

    @Test
    fun `setVoiceLanguage keeps seed for DE and switches seed to gemini for KK`() = runTest {
        val prefs = voicePrefs()

        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("agent_gender", "m")
            .putString("tts_source", OnlineVoiceCatalog.SEED)
            .commit()
        val deVm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        deVm.saveOpenRouterApiKey("sk-test")
        testDispatcher.scheduler.advanceUntilIdle()

        deVm.setVoiceLanguage("de")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(OnlineVoiceCatalog.SEED, deVm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.SEED, prefs.getString("tts_source", null))

        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("agent_gender", "m")
            .putString("tts_source", OnlineVoiceCatalog.SEED)
            .commit()
        val kkVm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        kkVm.saveOpenRouterApiKey("sk-test")
        testDispatcher.scheduler.advanceUntilIdle()

        kkVm.setVoiceLanguage("kk")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(OnlineVoiceCatalog.GEMINI, kkVm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
    }

    @Test
    fun `setVoiceLanguage EN to KK falls back to the Chinese voice and switches offline to gemini`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "en")
            .putString("agent_gender", "m")
            .putString("tts_voice", "mark")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()
        val ttsModelManager = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        every { ttsModelManager.isReady(TtsVoiceCatalog.byId("mark")) } returns true

        val vm = buildViewModel(ttsModelManager = ttsModelManager)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.saveOpenRouterApiKey("sk-test")
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("kk")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
    }

    @Test
    fun `setVoiceLanguage EN to RU falls back to the Chinese voice and switches offline to gemini`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "en")
            .putString("agent_gender", "m")
            .putString("tts_voice", "mark")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()
        val ttsModelManager = mockk<com.dika.voice.tts.TtsModelManager>(relaxed = true)
        every { ttsModelManager.isReady(TtsVoiceCatalog.byId("mark")) } returns true

        val vm = buildViewModel(ttsModelManager = ttsModelManager)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("ru")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
    }

    @Test
    fun `setVoiceLanguage RU to RU leaves preferences untouched apart from voice_language`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("agent_gender", "m")
            .putString("tts_voice", "dmitri")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)

        val vm = buildViewModel(ttsEngine = ttsEngine)
        testDispatcher.scheduler.advanceUntilIdle()
        val beforeOtherPrefs = prefs.all.filterKeys { it != VoiceLanguage.PREF_KEY }

        vm.setVoiceLanguage("ru")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(beforeOtherPrefs, prefs.all.filterKeys { it != VoiceLanguage.PREF_KEY })
        assertEquals("aishell3-m", vm.uiState.value.ttsVoice)
        assertEquals(TtsRouter.OFFLINE, vm.uiState.value.ttsSource)
        verify(exactly = 0) { ttsEngine.reload() }
    }

    @Test
    fun `setAgentGender female switches the Chinese male voice to its female counterpart`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "en")
            .putString("agent_gender", "m")
            .putString("tts_voice", "mark")
            .commit()

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setAgentGender("f")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("f", vm.uiState.value.agentGender)
        assertEquals("aishell3-f", vm.uiState.value.ttsVoice)
        assertEquals("aishell3-f", prefs.getString("tts_voice", null))
    }

    @Test
    fun `listenOfflineVoice plays recorded sample in the selected pack's effective language`() = runTest {
        val prefs = voicePrefs()

        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "de").commit()
        val deSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)
        val deVm = buildViewModel(voiceSamples = deSamples)
        testDispatcher.scheduler.advanceUntilIdle()
        deVm.listenOfflineVoice("aishell3-m")
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { deSamples.play(TtsRouter.OFFLINE, "aishell3-m", VoiceLanguage.ZH) }

        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "ru").commit()
        val ruSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)
        val ruVm = buildViewModel(voiceSamples = ruSamples)
        testDispatcher.scheduler.advanceUntilIdle()
        ruVm.listenOfflineVoice("aishell3-f")
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { ruSamples.play(TtsRouter.OFFLINE, "aishell3-f", VoiceLanguage.ZH) }
    }

    @Test
    fun `listenOnlineVoice gemini Kore while language is DE with OpenRouter key selects Kore and speaks DE preview live`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "de")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val voiceSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)

        val vm = buildViewModel(ttsEngine = ttsEngine, voiceSamples = voiceSamples)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.saveOpenRouterApiKey("sk-test")
        testDispatcher.scheduler.advanceUntilIdle()

        vm.listenOnlineVoice(OnlineVoiceCatalog.GEMINI, "Kore")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "Kore",
            prefs.getString(OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE), null),
        )
        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
        verify(exactly = 1) { ttsEngine.speak(VoiceLanguage.DE.previewPhrase) }
        verify(exactly = 0) { voiceSamples.play(any(), any(), any()) }
    }

    @Test
    fun `listenOnlineVoice gemini Kore while language is DE without OpenRouter key is a no-op`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "de")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()
        val ttsEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val voiceSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)

        val vm = buildViewModel(ttsEngine = ttsEngine, voiceSamples = voiceSamples)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.listenOnlineVoice(OnlineVoiceCatalog.GEMINI, "Kore")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(TtsRouter.OFFLINE, vm.uiState.value.ttsSource)
        assertEquals(TtsRouter.OFFLINE, prefs.getString("tts_source", null))
        assertNull(prefs.getString(OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE), null))
        verify(exactly = 0) { ttsEngine.speak(any()) }
        verify(exactly = 0) { voiceSamples.play(any(), any(), any()) }
    }

    @Test
    fun `listenOnlineVoice ignores sources unsupported for the active voice language`() = runTest {
        val prefs = voicePrefs()

        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "kk")
            .putString("tts_source", OnlineVoiceCatalog.GEMINI)
            .commit()
        val kkEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val kkSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)
        val kkVm = buildViewModel(ttsEngine = kkEngine, voiceSamples = kkSamples)
        testDispatcher.scheduler.advanceUntilIdle()
        kkVm.saveOpenRouterApiKey("sk-test")
        testDispatcher.scheduler.advanceUntilIdle()

        kkVm.listenOnlineVoice(OnlineVoiceCatalog.SEED, null)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(OnlineVoiceCatalog.GEMINI, kkVm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
        verify(exactly = 0) { kkEngine.speak(any()) }
        verify(exactly = 0) { kkSamples.play(any(), any(), any()) }

        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "de")
            .putString("tts_source", OnlineVoiceCatalog.GEMINI)
            .commit()
        val deEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val deSamples = mockk<com.dika.app.voice.VoiceSamples>(relaxed = true)
        val deVm = buildViewModel(ttsEngine = deEngine, voiceSamples = deSamples)
        testDispatcher.scheduler.advanceUntilIdle()
        deVm.setMinimaxKey("mm-key")
        testDispatcher.scheduler.advanceUntilIdle()

        deVm.listenOnlineVoice("minimax", null)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(OnlineVoiceCatalog.GEMINI, deVm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
        verify(exactly = 0) { deEngine.speak(any()) }
        verify(exactly = 0) { deSamples.play(any(), any(), any()) }
    }

    @Test
    fun `previewVoice speaks the preview phrase in the selected pack's own language`() = runTest {
        val prefs = voicePrefs()

        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "de").commit()
        val deEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val deVm = buildViewModel(ttsEngine = deEngine)
        testDispatcher.scheduler.advanceUntilIdle()
        deVm.previewVoice()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { deEngine.reload() }
        // The only local pack speaks Chinese, so its preview uses the Chinese phrase.
        verify(exactly = 1) { deEngine.speakOffline(VoiceLanguage.ZH.previewPhrase) }

        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "ru").commit()
        val ruEngine = mockk<com.dika.voice.tts.TtsEngine>(relaxed = true)
        val ruVm = buildViewModel(ttsEngine = ruEngine)
        testDispatcher.scheduler.advanceUntilIdle()
        ruVm.previewVoice()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { ruEngine.reload() }
        verify(exactly = 1) { ruEngine.speakOffline(VoiceLanguage.ZH.previewPhrase) }
    }

    // --- Round E: voice language switching persists the language and reconciles the voice source ---

    @Test
    fun `setVoiceLanguage persists the active language to prefs and uiState`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "ru").commit()

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("de")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("de", vm.uiState.value.voiceLanguage)
        assertEquals("de", prefs.getString(VoiceLanguage.PREF_KEY, null))

        vm.setVoiceLanguage("ru")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("ru", vm.uiState.value.voiceLanguage)
        assertEquals("ru", prefs.getString(VoiceLanguage.PREF_KEY, null))
    }

    @Test
    fun `setVoiceLanguage to language with no offline voice moves offline source to gemini even without key`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear()
            .putString(VoiceLanguage.PREF_KEY, "ru")
            .putString("agent_gender", "m")
            .putString("tts_voice", "dmitri")
            .putString("tts_source", TtsRouter.OFFLINE)
            .commit()

        val vm = buildViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        vm.setVoiceLanguage("kk")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(OnlineVoiceCatalog.GEMINI, vm.uiState.value.ttsSource)
        assertEquals(OnlineVoiceCatalog.GEMINI, prefs.getString("tts_source", null))
    }

    @Test
    fun `downloadLanguageAsrModel and deleteLanguageAsrModel act on active language spec`() = runTest {
        val prefs = voicePrefs()

        fun buildWithSpy(langCode: String): Pair<SettingsViewModel, com.dika.app.voice.VoiceModelDownloads> {
            prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, langCode).commit()
            val gigaAm = mockk<com.dika.voice.asr.AsrModelManager>(relaxed = true)
            coEvery { gigaAm.download(any()) } returns Result.success(Unit)
            val downloads = io.mockk.spyk(buildVoiceModelDownloads(gigaAm = gigaAm))
            val vm = buildViewModel(voiceModelDownloads = downloads)
            testDispatcher.scheduler.advanceUntilIdle()
            return vm to downloads
        }

        // EN -> the shared bilingual default (PARAFORMER_ZH_SMALL)
        val (enVm, enDownloads) = buildWithSpy("en")
        enVm.downloadLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { enDownloads.downloadAsr(com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL) }

        enVm.deleteLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { enDownloads.deleteAsr(com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL) }

        // ZH -> PARAFORMER_ZH_SMALL
        val (zhVm, zhDownloads) = buildWithSpy("zh")
        zhVm.downloadLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { zhDownloads.downloadAsr(com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL) }

        zhVm.deleteLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { zhDownloads.deleteAsr(com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL) }

        // PL (online-only) -> neither download nor delete
        val (plVm, plDownloads) = buildWithSpy("pl")
        plVm.downloadLanguageAsrModel()
        plVm.deleteLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 0) { plDownloads.downloadAsr(any()) }
        verify(exactly = 0) { plDownloads.deleteAsr(any()) }
        verify(exactly = 0) { plDownloads.downloadVad() }
    }

    @Test
    fun `deleteLanguageAsrModel removes the running model and downloadLanguageAsrModel always targets the default`() = runTest {
        val prefs = voicePrefs()

        fun buildWithReady(
            upgradeReady: Boolean,
        ): Pair<SettingsViewModel, com.dika.app.voice.VoiceModelDownloads> {
            prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "zh").commit()
            val target = mockk<com.dika.voice.asr.AsrModelManager>(relaxed = true).also {
                every { it.isReady() } returns !upgradeReady
                coEvery { it.download(any()) } returns Result.success(Unit)
            }
            val upgrade = mockk<com.dika.voice.asr.AsrModelManager>(relaxed = true).also {
                every { it.isReady() } returns upgradeReady
            }
            val downloads = io.mockk.spyk(
                buildVoiceModelDownloads(
                    gigaAm = target,
                    asrManager = { spec ->
                        when (spec) {
                            com.dika.voice.asr.AsrModelSpec.SENSEVOICE_ZH -> upgrade
                            com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL -> target
                            else -> mockk(relaxed = true)
                        }
                    },
                ),
            )
            val vm = buildViewModel(voiceModelDownloads = downloads)
            testDispatcher.scheduler.advanceUntilIdle()
            return vm to downloads
        }

        // Only the default ready -> delete removes the default, download still targets it
        val (defaultVm, defaultDownloads) = buildWithReady(upgradeReady = false)
        assertEquals(setOf(com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL.id), defaultVm.uiState.value.asrReady)
        defaultVm.deleteLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { defaultDownloads.deleteAsr(com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL) }
        verify(exactly = 0) { defaultDownloads.deleteAsr(com.dika.voice.asr.AsrModelSpec.SENSEVOICE_ZH) }
        defaultVm.downloadLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { defaultDownloads.downloadAsr(com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL) }

        // The upgrade on disk -> delete removes the running upgrade, not the default
        val (upgradeVm, upgradeDownloads) = buildWithReady(upgradeReady = true)
        upgradeVm.deleteLanguageAsrModel()
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { upgradeDownloads.deleteAsr(com.dika.voice.asr.AsrModelSpec.SENSEVOICE_ZH) }
        verify(exactly = 0) { upgradeDownloads.deleteAsr(com.dika.voice.asr.AsrModelSpec.PARAFORMER_ZH_SMALL) }
    }

    @Test
    fun `setVoiceLanguage warms up continuousAsr only when language changes`() = runTest {
        val prefs = voicePrefs()
        prefs.edit().clear().putString(VoiceLanguage.PREF_KEY, "pl").commit()
        val asr = mockk<com.dika.voice.asr.ContinuousAsr>(relaxed = true)
        val vm = buildViewModel(continuousAsr = asr).apply { ioDispatcher = testDispatcher }
        testDispatcher.scheduler.advanceUntilIdle()

        // Same language -> no warm-up
        vm.setVoiceLanguage("pl")
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 0) { asr.warmUp() }

        // Switch pl -> ru -> warm-up once
        vm.setVoiceLanguage("ru")
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { asr.warmUp() }

        // Same language again -> no second warm-up
        vm.setVoiceLanguage("ru")
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 1) { asr.warmUp() }
    }
}
