package com.dika.app.agent

import android.content.Context
import android.content.Intent
import android.location.Location
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.Log
import com.dika.app.BuildConfig
import com.dika.app.cluster.ClusterMode
import com.dika.app.cluster.ClusterVoiceControl
import com.dika.app.camera.BlindSpotPreferences
import com.dika.app.data.automation.ActionDispatcher
import com.dika.app.data.automation.ActionValidationError
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.data.automation.ConfirmOverlayManager
import com.dika.app.data.automation.DispatchResult
import com.dika.app.data.automation.PlaceGeometry
import com.dika.app.data.automation.PowerStateRuleMigration
import com.dika.app.data.automation.RouteNavigatorUris
import com.dika.app.data.automation.RuleDraftValidator
import com.dika.app.data.automation.RuleInserts
import com.dika.app.data.automation.TriggerValidationError
import com.dika.app.data.automation.ScheduleSpec
import com.dika.app.data.automation.VoiceFireResult
import com.dika.app.data.automation.hhmmToMinute
import com.dika.app.data.charging.AheadOutcome
import com.dika.app.data.charging.ChargeConnector
import com.dika.app.data.charging.ChargerChoice
import com.dika.app.data.charging.ChargerPick
import com.dika.app.data.charging.ChargerSearchClient
import com.dika.app.data.charging.ChargerSelection
import com.dika.app.data.charging.ChargerWhere
import com.dika.app.data.charging.LatLon
import com.dika.app.data.autoservice.AdbVerdictMonitor
import com.dika.app.data.autoservice.Pm25Reader
import com.dika.app.data.autoservice.SentinelDecoder
import com.dika.app.data.carstatus.CarStatusReader
import com.dika.app.data.docs.InAppDocsRepository
import com.dika.app.data.dtc.DtcScanRepository
import com.dika.app.data.headunit.HeadUnitMonitorRepository
import com.dika.app.data.local.dao.ChargeDao
import com.dika.app.data.local.dao.RuleDao
import com.dika.app.data.local.dao.RuleLogDao
import com.dika.app.data.local.dao.TariffPeriodDao
import com.dika.app.data.local.dao.TripDao
import com.dika.app.data.local.entity.ActionDef
import com.dika.app.data.local.entity.ChargeEntity
import com.dika.app.data.local.entity.PlaceEntity
import com.dika.app.data.local.entity.RuleEntity
import com.dika.app.data.local.entity.RuleLogEntity
import com.dika.app.data.local.entity.TriggerDef
import com.dika.app.data.nativestack.MotorSplit
import com.dika.app.data.nativestack.SharedPrefsMotorPresenceStore
import com.dika.app.data.nativestack.VehicleKind
import com.dika.app.data.nativestack.VehicleKindMonitor
import com.dika.app.data.nativestack.motorSplitPercent
import com.dika.app.data.remote.DiParsData
import com.dika.app.data.remote.InsightData
import com.dika.app.data.remote.InsightStatsAggregator
import com.dika.app.data.remote.InsightsManager
import com.dika.app.data.remote.OpenRouterClient
import com.dika.app.data.repository.PlaceRepository
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.data.settings.voiceSettingsOf
import com.dika.app.data.tpms.TpmsRepository
import com.dika.app.data.trips.TripCounterResets
import com.dika.app.data.vehicle.CommandTranslator
import com.dika.app.data.vehicle.DriveMode
import com.dika.app.data.vehicle.HelperClient
import com.dika.app.data.vehicle.WriteAllowlist
import com.dika.app.domain.battery.BatteryStateRepository
import com.dika.app.domain.calculator.RangeCalculator
import com.dika.app.domain.calculator.RangeEstimate
import com.dika.app.domain.cost.CostCalculator
import com.dika.app.domain.tracker.TrackPoint
import com.dika.app.domain.tracker.TravelCourse
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.cluster.SteeringWheelKeyService
import com.dika.app.data.camera.CameraStateMonitor
import com.dika.app.media.MediaSessionListenerService
import com.dika.app.navdata.NavGuidanceHub
import com.dika.app.navdata.NavManeuverCodes
import com.dika.app.navdata.NavPackages
import com.dika.app.service.TrackingService
import com.dika.app.ui.automation.OPERATORS
import com.dika.app.ui.automation.TRIGGER_PARAMS
import com.dika.app.ui.automation.TriggerParamOption
import com.dika.app.ui.automation.localizedEnumLabel
import com.dika.app.ui.theme.ThemeMode
import com.dika.app.ui.theme.ThemeModeController
import com.dika.app.voice.VoiceCommandLabels
import com.dika.app.voice.VoiceGate
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.VoiceOverlayText
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import com.dika.app.split.DisabledSplitPreferences
import com.dika.app.split.Pane
import com.dika.app.split.SplitPair
import com.dika.app.split.SplitPreferences
import com.dika.app.split.SplitSessionManager
import com.dika.app.split.SplitSessionState
import com.dika.app.split.SplitSide
import com.dika.app.split.SplitStartResult
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import com.dika.voice.agent.DriverMemory
import com.dika.voice.agent.RememberResult
import com.dika.voice.agent.LlmConnection
import com.dika.voice.agent.AgentToolbox
import com.dika.voice.agent.AgentToolCall
import com.dika.voice.agent.DayMemory
import com.dika.voice.agent.AgentToolErrorCode
import com.dika.voice.agent.LlmAgentBackend

/**
 * Tool registry + executor for the voice agent. Tools are the ONLY surface the
 * LLM sees: reads go through existing repositories, writes go exclusively through
 * ActionDispatcher (kind="param"/"media_volume") so every safety gate applies.
 * Executor results are compact JSON strings fed back as tool-role messages.
 */
@Suppress("LargeClass", "TooManyFunctions") // one cohesive tool registry
@Singleton
class AgentTools @Inject @Suppress("LongParameterList") constructor( // Hilt-injected dependencies
    private val gate: VoiceGate,
    private val batteryStateRepository: BatteryStateRepository,
    private val rangeCalculator: RangeCalculator,
    private val tripDao: TripDao,
    private val chargeDao: ChargeDao,
    private val actionDispatcher: ActionDispatcher,
    private val ruleDao: RuleDao,
    private val automationEngine: AutomationEngine,
    private val placeRepository: PlaceRepository,
    private val weatherClient: WeatherClient,
    private val openRouterClient: OpenRouterClient,
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
    private val clusterVoiceControl: ClusterVoiceControl,
    private val chargerSearchClient: ChargerSearchClient,
    private val insightsManager: InsightsManager,
    private val llmConnections: LlmConnectionResolver,
) : AgentToolbox {
    private val voiceSettings = voiceSettingsOf(context)

    // Split-screen dependencies are not in the @Inject constructor to avoid updating
    // every existing test file. Hilt injects them via method injection after construction;
    // tests that cover split_screen call injectSplit() directly.
    private var splitPrefs: SplitPreferences = DisabledSplitPreferences
    private var splitMgr: SplitSessionManager? = null

    /** Called by Hilt after construction; call manually in unit tests that test split_screen. */
    @Inject
    internal fun injectSplit(prefs: SplitPreferences, mgr: SplitSessionManager) {
        splitPrefs = prefs
        splitMgr = mgr
    }

    // Same method-injection reason as splitPrefs above: keeps every existing test constructor
    // call intact. Null until Hilt injects it; add_charge then leaves the session unpriced
    // rather than inventing a rate.
    private var costCalculator: CostCalculator? = null

    /** Called by Hilt after construction; call manually in unit tests that add charges. */
    @Inject
    internal fun injectCostCalculator(calculator: CostCalculator) {
        costCalculator = calculator
    }

    // Same method-injection reason as splitPrefs above: keeps every existing test constructor
    // call intact. The default is an in-memory instance, so remember_fact never crashes.
    private var driverMemory: DriverMemory = DriverMemory(prefs = null)

    /** Called by Hilt after construction; call manually in unit tests that test the memory tools. */
    @Inject
    internal fun injectDriverMemory(memory: DriverMemory) {
        driverMemory = memory
    }

    // Same method-injection reason as driverMemory above: keeps every existing test constructor
    // call intact. Null until Hilt injects it; forget_fact(all=true) then clears driverMemory only.
    private var dayMemory: DayMemory? = null

    /** Called by Hilt after construction; call manually in unit tests of forget_fact(all=true). */
    @Inject
    internal fun injectDayMemory(memory: DayMemory) {
        dayMemory = memory
    }

    /** Callback wired by AgentOrchestrator to drop active conversation history on forget_fact(all=true). */
    override var onForgetAllHistory: (() -> Unit)? = null

    // Same method-injection reason as splitPrefs above. Null until Hilt injects it; get_vehicle_state
    // then falls back to the old dev=1006 drive_mode mapping (see driveModeName below).
    private var helperClient: HelperClient? = null

    /** Called by Hilt after construction; call manually in unit tests of get_vehicle_state's
     *  drive_mode field. */
    @Inject
    internal fun injectHelperClient(client: HelperClient) {
        helperClient = client
    }

    // Same method-injection reason as splitPrefs above. Null until Hilt injects it; where_am_i
    // then answers with an error instead of guessing.
    private var settlementSearchClient: SettlementSearchClient? = null

    /** Called by Hilt after construction; call manually in unit tests of where_am_i. */
    @Inject
    internal fun injectSettlementSearch(client: SettlementSearchClient) {
        settlementSearchClient = client
    }

    // Same method-injection reason as splitPrefs above. Null until Hilt injects it; the car then
    // counts as not a hybrid and get_vehicle_state answers as on an EV.
    private var vehicleKindMonitor: VehicleKindMonitor? = null

    /** Called by Hilt after construction; call manually in unit tests of the hybrid fields. */
    @Inject
    internal fun injectVehicleKind(monitor: VehicleKindMonitor) {
        vehicleKindMonitor = monitor
    }

    // Wave 6A method injections: keep the primary @Inject constructor stable for existing tests.
    private var carStatusReader: CarStatusReader? = null
    private var dtcScanRepository: DtcScanRepository? = null
    private var tpmsRepository: TpmsRepository? = null
    private var pm25Reader: Pm25Reader? = null

    @Inject
    internal fun injectCarHealthSources(
        carStatusReader: CarStatusReader,
        dtcScanRepository: DtcScanRepository,
        tpmsRepository: TpmsRepository,
        pm25Reader: Pm25Reader,
    ) {
        this.carStatusReader = carStatusReader
        this.dtcScanRepository = dtcScanRepository
        this.tpmsRepository = tpmsRepository
        this.pm25Reader = pm25Reader
    }

    private var tripCounterResets: TripCounterResets? = null
    private var tariffPeriodDao: TariffPeriodDao? = null

    @Inject
    internal fun injectTripExtras(
        tripCounterResets: TripCounterResets,
        tariffPeriodDao: TariffPeriodDao,
    ) {
        this.tripCounterResets = tripCounterResets
        this.tariffPeriodDao = tariffPeriodDao
    }

    private var ruleLogDao: RuleLogDao? = null

    @Inject
    internal fun injectRuleLogDao(dao: RuleLogDao) {
        this.ruleLogDao = dao
    }

    private var themeController: ThemeModeController? = null
    private var headUnitMonitor: HeadUnitMonitorRepository? = null
    private var inAppDocs: InAppDocsRepository? = null

    @Inject
    internal fun injectV5Features(
        themeController: ThemeModeController,
        headUnitMonitor: HeadUnitMonitorRepository,
        inAppDocs: InAppDocsRepository,
    ) {
        this.themeController = themeController
        this.headUnitMonitor = headUnitMonitor
        this.inAppDocs = inAppDocs
    }

    private var adbVerdictMonitor: AdbVerdictMonitor? = null

    @Inject
    internal fun injectAdbVerdictMonitor(monitor: AdbVerdictMonitor) {
        this.adbVerdictMonitor = monitor
    }

    /** Metadata of the active media session returned by `media_control(action="now_playing")`. */
    data class NowPlayingInfo(
        val playing: Boolean,
        val title: String?,
        val artist: String?,
        val packageName: String?,
    )

    /** Test seam — reads active media session metadata for `media_control(now_playing)`. */
    internal var nowPlayingProvider: () -> NowPlayingInfo? = {
        runCatching {
            val controllers = MediaSessionListenerService.activeControllers(context)
            val target = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
                ?: controllers.firstOrNull {
                    val st = it.playbackState?.state
                    st == PlaybackState.STATE_PAUSED || st == PlaybackState.STATE_BUFFERING
                }
            target?.let { c ->
                val meta = c.metadata
                NowPlayingInfo(
                    playing = c.playbackState?.state == PlaybackState.STATE_PLAYING,
                    title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim()?.takeIf { it.isNotEmpty() },
                    artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.trim()?.takeIf { it.isNotEmpty() },
                    packageName = c.packageName?.takeIf { it.isNotBlank() },
                )
            }
        }.getOrNull()
    }

    /** Test seam — false when the front axle has been proven absent by MotorPresence. */
    internal var frontMotorPresentProvider: () -> Boolean = {
        runCatching {
            val prefs = context.getSharedPreferences(SharedPrefsMotorPresenceStore.PREFS_NAME, Context.MODE_PRIVATE)
            "front" !in SharedPrefsMotorPresenceStore(prefs).load()
        }.getOrDefault(true)
    }

    /** Test seam — false when the rear axle has been proven absent by MotorPresence. */
    internal var rearMotorPresentProvider: () -> Boolean = {
        runCatching {
            val prefs = context.getSharedPreferences(SharedPrefsMotorPresenceStore.PREFS_NAME, Context.MODE_PRIVATE)
            "rear" !in SharedPrefsMotorPresenceStore(prefs).load()
        }.getOrDefault(true)
    }

    /** Retained test seam for backwards source compatibility with existing schema tests. */
    internal var ruleWatchScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Test seam — deterministic time for period queries. */
    internal var nowMs: () -> Long = { System.currentTimeMillis() }

    /** Test seam — overlay confirm gate for dangerous agent actions (П7). */
    internal var confirmGate: (Context, String, String, () -> Unit, () -> Unit) -> Boolean =
        { ctx, ruleName, summary, onConfirm, onCancel ->
            ConfirmOverlayManager.show(ctx, ruleName, summary, onConfirm, onCancel)
        }

    /** Test seam — scope that runs a confirmed dangerous dispatch off the UI thread. */
    internal var confirmScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Test seam — live GPS position, default reads TrackingService's last known fix. */
    internal var locationProvider: () -> Pair<Double, Double>? =
        { TrackingService.lastLocation.value?.let { it.latitude to it.longitude } }

    /** A GPS fix for where_am_i: [ageMs] since it was taken, [live] = delivered by the GPS
     *  listener in this service run rather than the start-time last-known seed. */
    internal data class GpsFix(val lat: Double, val lon: Double, val ageMs: Long, val live: Boolean)

    /** Test seam - monotonic clock for [gpsFixAgeMs], default SystemClock.elapsedRealtimeNanos().
     *  Not System.currentTimeMillis()/Location.time: a wall-clock change (manual or NTP) must not
     *  turn a stale fix fresh, or a fresh one stale. */
    internal var elapsedRealtimeNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() }

    /** GPS fix age from the monotonic clock in [elapsedRealtimeNanos], immune to the wall clock
     *  ([nowMs]) changing underneath it. A provider that leaves the monotonic stamp unset (0)
     *  would make every fix look as old as the uptime, so such a fix falls back to the wall clock. */
    internal fun gpsFixAgeMs(location: Location): Long {
        val stamp = location.elapsedRealtimeNanos
        val ageMs = if (stamp > 0L) (elapsedRealtimeNanos() - stamp) / 1_000_000L else nowMs() - location.time
        return ageMs.coerceAtLeast(0L)
    }

    /** Test seam - [locationProvider] plus the age and origin of the fix, for where_am_i. Reads
     *  TrackingService's location+live snapshot once, so the two never come from different fixes. */
    internal var gpsFixProvider: () -> GpsFix? = {
        TrackingService.lastLocationFix?.let { fix ->
            GpsFix(fix.location.latitude, fix.location.longitude, gpsFixAgeMs(fix.location), fix.isLive)
        }
    }

    /** Test seam - launchable apps as label to package pairs. */
    internal var launcherAppsProvider: () -> List<Pair<String, String>> = { queryLauncherApps() }

    /** Test seam - which packages came to the front since [sinceMs]: the UsageStats
     *  ACTIVITY_RESUMED one and the live a11y window one. Android 12 blocks background activity
     *  starts SILENTLY, so a non-throwing startActivity alone is not proof. */
    internal var foregroundPackagesSince: (Long) -> List<String> = { sinceMs ->
        val viaEvents = runCatching {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE)
                as android.app.usage.UsageStatsManager
            CameraStateMonitor.latestResumed(usm, sinceMs, System.currentTimeMillis() + 1)?.first
        }.getOrNull()
        val viaWindow = runCatching {
            SteeringWheelKeyService.instance?.rootInActiveWindow?.packageName?.toString()
        }.getOrNull()
        listOfNotNull(viaEvents, viaWindow)
    }

    /** The same question for a route pinned to an AMap build: that package, not a named navigator. */
    internal var pinnedForegroundCheck: (Long, String) -> Boolean = { since, pkg ->
        pkg in foregroundPackagesSince(since)
    }

    /** Test seam - poll interval for the navigate foreground verification. */
    internal var naviVerifyIntervalMs = 150L

    /** Test seam - poll attempts before declaring the navigator missing (34 x 150ms ≈ 5s). */
    internal var naviVerifyAttempts = 34

    // All agent navigation goes through here: startActivity "success" only means "no exception
    // thrown", Android 12 background-start blocks are silent. Verify the map actually surfaced
    // before letting the LLM claim the route was built.
    private suspend fun dispatchNavigate(displayName: String, payload: JSONObject): DispatchResult {
        val since = System.currentTimeMillis() - 1_000L
        // The route goes to whichever AMap build the registry pinned the intent to, so that
        // package's arrival is the proof. An UNPINNED intent has nothing to prove it by: it is the
        // `geo:` handoff to a map we have never seen, possibly answered by a chooser the driver has
        // not tapped yet. Reporting success there would be a guess, so it reports "unverified".
        val pinned = actionDispatcher.willOpenPinned(payload)?.takeIf { it.isNotBlank() }
        val result = actionDispatcher.dispatch(
            ActionDef(command = "", displayName = displayName, kind = "navigate",
                payload = payload.toString()), data = null)
        if (!result.success) return result
        if (pinned == null) return DispatchResult(false,
            localized(
                "интент отправлен, но целевое приложение не определено (карта AMap не найдена): " +
                    "маршрут не подтверждён, предложи пользователю открыть карту вручную",
                "已发送 Intent，但未确定目标应用（未找到 AMap 地图）：路线未确认，请建议用户手动打开地图",
            ))
        repeat(naviVerifyAttempts) {
            if (runCatching { pinnedForegroundCheck(since, pinned) }.getOrDefault(false)) return result
            delay(naviVerifyIntervalMs)
        }
        return DispatchResult(false,
            localized(
                "интент отправлен, но $pinned не вышел на передний план: маршрут скорее всего " +
                    "не построен, предложи пользователю открыть приложение вручную",
                "已发送 Intent，但 $pinned 没有来到前台：路线可能未生成，请建议用户手动打开该应用",
            ))
    }

    private fun queryLauncherApps(): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0).map {
            it.loadLabel(pm).toString() to it.activityInfo.packageName
        }
    }

    @Suppress("RedundantSuspendModifier") // kept suspend for caller and test compatibility
    override suspend fun schemas(includeAutomationTools: Boolean): JSONArray =
        agentToolSchemas(includeAutomationTools, currentVoiceLanguage())

    // runCatching swallows CancellationException (it is an Exception subtype), which would turn
    // a PTT-stop cancellation mid-suspend-call (e.g. ruleDao.getEnabled(), findByName()) into a
    // caught failure instead of letting it unwind to execute()'s top-level rethrow. Use this in
    // place of runCatching everywhere in this file so cancellation still propagates.
    private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Throwable, not Exception: keeps runCatching's scope so device-only Errors
            // (e.g. NoSuchMethodError absent from JVM tests) still map to the site's
            // Russian error instead of escaping the tool call.
            Result.failure(e)
        }

    // The single tool-name dispatch table is easier to audit in one place.
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    override suspend fun execute(call: AgentToolCall, allowAutomationTools: Boolean): String {
        val args = runCatchingCancellable { JSONObject(call.arguments.ifBlank { "{}" }) }
            .getOrElse { return badArgsError() }
        // Last-resort net: every branch already has its own runCatching guards for specific
        // Russian messages, but a future/overlooked throw must still never escape as a raw
        // exception. CancellationException must be rethrown, not swallowed here, or a PTT-stop
        // mid-tool-call would silently turn into an error JSON instead of cancelling the session.
        return try {
            if (!allowAutomationTools && call.name in AUTOMATION_TOOLS) {
                return errorJson(
                    "инструмент ${call.name} недоступен в сессии, запущенной автоматизацией",
                    "自动化运行会话中无法使用工具 ${call.name}",
                )
            }
            when (call.name) {
                "get_vehicle_state" -> vehicleState()
                "get_car_health" -> getCarHealth(args)
                "get_weather" -> getWeather(args)
                "where_am_i" -> whereAmI()
                "web_search" -> webSearch(args)
                "get_app_status" -> getAppStatus(args)
                "search_app_help" -> buildHelpSearchJson(args, inAppDocs, currentVoiceLanguage().code)
                "get_app_changelog" -> buildAppChangelogJson(args, inAppDocs, currentVoiceLanguage().code, BuildConfig.VERSION_NAME)
                "query_trips" -> queryTrips(args)
                "query_charges" -> queryCharges(args)
                "add_charge" -> addCharge(args)
                "get_stats_summary" -> statsSummary(args)
                "vehicle_control" -> vehicleControl(args)
                "media_volume" -> mediaVolume(args)
                "media_control" -> mediaControl(args)
                "run_automation" -> runAutomation(args)
                "list_automations" -> listAutomations()
                "list_places" -> listPlaces()
                "create_place" -> createPlace(args)
                "remember_fact" -> rememberFact(args)
                "forget_fact" -> forgetFact(args)
                "navigate_to" -> navigateTo(args)
                "show_on_map" -> showOnMap(args)
                "search_on_map" -> searchOnMap(args)
                "show_point_on_map" -> showPointOnMap(args)
                "find_chargers" -> findChargers(args)
                "range_to_destination" -> rangeToDestination(args)
                "get_route_info" -> routeInfo()
                "headunit_control" -> headunitControl(args)
                "go_home" -> dispatchPlain("go_home", localized("Домой", "回家"))
                "go_back" -> dispatchPlain("go_back", localized("Назад", "返回"))
                // The voice session closes itself on this outcome (VoiceController); nothing to do here.
                "end_conversation" -> """{"ok":true}"""
                "play_music" -> playMusic(args)
                "youtube" -> youtubeTool(args)
                "launch_app" -> launchAppTool(args)
                "close_app" -> closeAppTool(args)
                "set_cluster_projection" -> setClusterProjection(args)
                "set_sentry" -> setSentry(args)
                "set_hotspot" -> setHotspot(args)
                "set_screen" -> setScreen(args)
                "split_screen" -> splitScreen(args)
                "set_automation_enabled" -> setAutomationEnabled(args)
                "get_automation_builder_guide" -> automationBuilderGuide()
                "create_automation" -> createAutomation(args)
                else -> errorJson("неизвестный инструмент ${call.name}", "未知工具 ${call.name}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            internalError()
        }
    }

    private suspend fun getCarHealth(args: JSONObject): String = buildCarHealthJson(
        args,
        CarHealthContext(
            snapshot = gate.vehicleSnapshot(),
            carStatusReader = carStatusReader,
            dtcScanRepository = dtcScanRepository,
            tpmsRepository = tpmsRepository,
            pm25Reader = pm25Reader,
            chargeDao = chargeDao,
            frontMotorPresent = runCatchingCancellable { frontMotorPresentProvider() }.getOrDefault(true),
            rearMotorPresent = runCatchingCancellable { rearMotorPresentProvider() }.getOrDefault(true),
            nowMs = nowMs(),
            language = currentVoiceLanguage(),
        ),
    )

    private suspend fun getAppStatus(args: JSONObject): String = buildAppStatusJson(
        args,
        AppStatusContext(
            context = context,
            adbVerdictMonitor = adbVerdictMonitor,
            helperClient = helperClient,
            headUnitMonitor = headUnitMonitor,
        ),
    )

    // --- get_vehicle_state ---

    private suspend fun vehicleState(): String {
        val d = gate.vehicleSnapshot()
            ?: return errorJson("нет данных с машины (нет связи или машина спит)", "没有车辆数据（无连接或车辆休眠）")
        val o = JSONObject()
        fun putIf(key: String, v: Any?) { if (v != null) o.put(key, v) }
        // The snapshot is never cleared on transport loss, so the model needs its age to
        // tell a live reading from a stale one (see TrackingService.lastDataAtMs).
        putIf("age_s", gate.snapshotAgeMs()?.let { it / 1000L })
        putIf("soc_percent", d.soc)
        putIf("speed_kmh", d.speed)
        putIf("power_kw", d.power)
        putIf("gear", when (d.gear) { 1 -> "P"; 2 -> "R"; 3 -> "N"; 4 -> "D"; else -> null })
        putIf("mileage_km", d.mileage)
        putIf("inside_temp_c", d.insideTemp)
        putIf("outside_temp_c", d.exteriorTemp)
        putIf("ac_on", d.acStatus?.let { it == 1 })
        putIf("ac_temp_c", d.acTemp)
        putIf("fan_level", d.fanLevel)
        // Same 1..5 enum the blow-direction actions write (CommandTranslator ac_wind_mode):
        // the agent could set it but not read it back, which is worse than not having it.
        putIf("ac_wind_mode", when (d.acWindMode) {
            1 -> localized("в лицо", "吹面")
            2 -> localized("в лицо и ноги", "吹面吹脚")
            3 -> localized("в ноги", "吹脚")
            4 -> localized("в ноги и на стекло", "吹脚除霜")
            5 -> localized("на стекло", "除霜")
            else -> null
        })
        putIf("recirculation_inner", d.acCirc?.let { it == 1 })
        putIf("defrost_front_on", d.acDefrostFront?.let { it == 1 })
        putIf("ac_auto_mode", d.acCtrlMode?.let { it == 0 })
        putIf("seat_heat_driver_level", d.seatHeatDriver)
        putIf("seat_vent_driver_level", d.seatVentDriver)
        putIf("seat_heat_passenger_level", d.seatHeatPassenger)
        putIf("seat_vent_passenger_level", d.seatVentPassenger)
        putIf("window_front_left_pct", d.windowFL)
        putIf("window_front_right_pct", d.windowFR)
        putIf("window_rear_left_pct", d.windowRL)
        putIf("window_rear_right_pct", d.windowRR)
        putIf("sunroof_pct", d.sunroof)
        putIf("trunk_open", d.trunk?.let { it == 1 })
        putIf("hood_open", d.hood?.let { it == 1 })
        putIf("locked", d.lockFL?.let { it == 2 })
        // Absent door sensors -> omit the key entirely: a hardcoded 0 would read as
        // "all doors closed" while the truth is "unknown" (e.g. reduced D+ payload).
        val doorStates = listOfNotNull(d.doorFL, d.doorFR, d.doorRL, d.doorRR)
        if (doorStates.isNotEmpty()) o.put("doors_open", doorStates.count { it == 1 })
        putIf("tire_press_fl_kpa", d.tirePressFL)
        putIf("tire_press_fr_kpa", d.tirePressFR)
        putIf("tire_press_rl_kpa", d.tirePressRL)
        putIf("tire_press_rr_kpa", d.tirePressRR)
        putIf("tire_temp_fl_c", d.tyreTempFL)
        putIf("tire_temp_fr_c", d.tyreTempFR)
        putIf("tire_temp_rl_c", d.tyreTempRL)
        putIf("tire_temp_rr_c", d.tyreTempRR)
        // Deterministic low-pressure flag so the model reliably warns by voice.
        // 210 kPa is ~16% below the Leopard 3 cold placard (~250 kPa).
        val tirePressures = listOfNotNull(d.tirePressFL, d.tirePressFR, d.tirePressRL, d.tirePressRR)
        if (tirePressures.isNotEmpty() && tirePressures.any { it < TIRE_WARN_MIN_KPA }) {
            o.put("tire_pressure_warning",
                localized("давление в одном из колёс ниже нормы, предупреди водителя",
                    "有一个轮胎胎压偏低，请提醒驾驶员"))
        }
        // Power split between the motors, from the same helper the «Техника» screen uses.
        // Null = single-motor car or no data; Idle = standing still, where the ratio is noise.
        when (val split = motorSplitPercent(d.motorCurrentFront, d.motorCurrentRear)) {
            is MotorSplit.Share -> {
                o.put("motor_share_front_pct", split.frontPercent)
                o.put("motor_share_rear_pct", split.rearPercent)
            }
            MotorSplit.Idle -> o.put("motor_share", localized("моторы сейчас не тянут", "电机当前未出力"))
            null -> Unit
        }
        // What the BMS allows right now; the peak on hard acceleration is higher.
        putIf("bms_max_charge_kw", d.bmsMaxChargeKw)
        putIf("bms_max_discharge_allow_kw", d.bmsMaxDischargeAllowKw)
        // Despite its SDK name this fid is the pack's current nominal capacity, Ah (#402).
        putIf("battery_capacity_ah", d.bmsMaxDischargeKw)
        putIf("voltage_12v", d.voltage12v)
        putIf("battery_temp_avg_c", d.avgBatTemp)
        putIf("battery_temp_max_c", d.maxBatTemp)
        putIf("battery_temp_min_c", d.minBatTemp)
        putIf("cell_voltage_min_v", d.minCellVoltage)
        putIf("cell_voltage_max_v", d.maxCellVoltage)
        // Cell delta in millivolts -- the unit battery diagnostics are discussed in.
        if (d.minCellVoltage != null && d.maxCellVoltage != null) {
            o.put("cell_voltage_delta_mv", ((d.maxCellVoltage - d.minCellVoltage) * 1000).roundToInt())
        }
        // Gun fid: 1=NONE, 2=AC, 3=DC, 4=AC_DC, 5=VTOL -- NONE is 1, not 0.
        putIf("charging_gun_connected", d.chargeGunState?.let { it >= 2 })
        // The old dev=1006 fid (d.driveMode) stays 3/NORMAL for sand/mud/mountain/smart (live L3
        // 2026-09-27); prefer driveModeTarget already present in the snapshot before falling back to IPC.
        putIf("drive_mode", driveModeName(d.driveModeTarget, d.driveMode))
        putIf("work_mode", when (d.workMode) { 0 -> "STOP"; 1 -> "EV"; 2 -> "FORCED_EV"; 3 -> "HEV"; else -> null })
        putIf("light_low_beam_on", d.lightLow?.let { it == 1 })
        putIf("light_high_beam_on", d.lightHigh?.let { it == 1 })
        putIf("light_side_on", d.lightSide?.let { it == 1 })
        // DRL fid: 1=ON, 2=OFF, 0=invalid -- not a plain boolean.
        putIf("light_drl_on", when (d.drl) { 1 -> true; 2 -> false; else -> null })
        // Cabin sensors (sensors wave). Absent sensor -> omit the key: null must
        // read as "unknown", not as a fabricated false.
        putIf("seatbelt_driver_fastened", d.seatbeltFL?.let { it == 1 })
        putIf("seatbelt_front_passenger_fastened", d.seatbeltFR?.let { it == 1 })
        // Occupancy raw codes: 1=free, 2=occupied.
        putIf("seat_occupied_driver", d.occupancyFL?.let { it == 2 })
        putIf("seat_occupied_front_passenger", d.occupancyFR?.let { it == 2 })
        putIf("seat_occupied_rear_left", d.occupancyRL?.let { it == 2 })
        putIf("seat_occupied_rear_middle", d.occupancyRM?.let { it == 2 })
        putIf("seat_occupied_rear_right", d.occupancyRR?.let { it == 2 })
        putIf("ambient_light_level_1dark_5bright", d.lightLevel)
        putIf("key_fob_battery_ok", d.keyBatteryStatus?.let { it == 0 })
        putIf("rain_detected", d.rain?.let { it == 1 })
        putIf("cruise_active", d.cruiseMode?.let { it in 3..7 })
        // Blind-spot cameras are a DiKa feature, not a car parameter: the driver asks why
        // the picture does not appear, and the answer is usually "off" or "below the threshold".
        runCatchingCancellable { BlindSpotPreferences(context) }.getOrNull()?.let { bs ->
            o.put("blind_spot_cameras_enabled", bs.enabled)
            if (bs.enabled) o.put("blind_spot_cameras_from_kmh", bs.thresholdKmh)
        }
        // Deterministic belt flag (same pattern as tire_pressure_warning): moving with
        // the driver unbuckled, or an occupied front passenger seat unbuckled.
        val moving = (d.speed ?: 0) > 0
        val driverUnbuckled = d.seatbeltFL == 0
        val passengerUnbuckled = d.occupancyFR == 2 && d.seatbeltFR == 0
        if (moving && (driverUnbuckled || passengerUnbuckled)) {
            o.put("seatbelt_warning",
                localized("кто-то не пристёгнут при движении, предупреди водителя",
                    "行驶中有人未系安全带，请提醒驾驶员"))
        }
        locationProvider()?.let { (lat, lon) ->
            o.put("gps_lat", lat)
            o.put("gps_lon", lon)
            runCatchingCancellable { placeRepository.getAllSnapshot() }.getOrNull()
                ?.firstOrNull { PlaceGeometry.isInside(lat, lon, it.lat, it.lon, it.radiusM) }
                ?.let { p -> o.put("place", p.name) }
        }
        var soh: Double? = null
        val batteryState = runCatchingCancellable { batteryStateRepository.cached() }
            .getOrNull()?.takeIf { it.autoserviceAvailable }
            ?: runCatchingCancellable { batteryStateRepository.refresh() }.getOrNull()
        batteryState?.let { b ->
            soh = b.sohPercent?.toDouble()
            // Float -> Double: Android org.json has no put(String, float) overload.
            putIf("soh_percent", soh)
            putIf("lifetime_km", b.lifetimeKm?.toDouble())
            putIf("lifetime_kwh", b.lifetimeKwh?.toDouble())
        }
        // A DM-i reports its own ranges; SOC x capacity would be an invented range there.
        val hybrid = isHybrid()
        if (hybrid) {
            val hybridRange = hybridDashboardRange(d)
            putIf("range_km", hybridRange?.evKm)
            putIf("ev_range_km", hybridRange?.evKm)
            putIf("fuel_percent", d.fuelPercent)
            putIf("fuel_range_km", hybridRange?.fuelKm)
            putIf("total_range_km", hybridRange?.totalKm)
            putIf("engine_rpm", d.engineRpm)
            putIf("mileage_hev_km", d.mileageHevKm)
            putIf("mileage_ev_km", d.mileageEvKm)
        }
        // Every figure below is SOC x capacity, so a DM-i gets none of them.
        if (!hybrid) runCatchingCancellable {
            rangeCalculator.estimateDetailed(d.soc, d.totalElecConsumption, d.avgBatTemp, d.exteriorTemp)
        }
            .getOrNull()?.let { est ->
                val nominalCap = runCatchingCancellable { settingsRepository.getBatteryCapacity() }
                    .getOrNull()?.takeIf { it > 0.0 } ?: est.capacityKwh
                o.put("range_km", est.rangeKm.roundToInt())
                o.put("battery_capacity_kwh", nominalCap)
                o.put("battery_remaining_kwh", (est.remainingKwh * 10).roundToInt() / 10.0)
                o.put("avg_consumption_kwh_100km", (est.avgKwhPer100 * 10).roundToInt() / 10.0)
                val s = soh
                if ((s != null && s in com.dika.app.data.charging.AutoserviceChargingDetector.SOH_SANITY_MIN..100.0) ||
                    est.capacityKwh < nominalCap - 0.05
                ) {
                    o.put("battery_effective_capacity_kwh", (est.capacityKwh * 10).roundToInt() / 10.0)
                }
            }
        appendVehicleStateV5Extras(o, d, hybrid, settingsRepository)
        return o.toString()
    }

    /**
     * Real drive mode name from SETTING_TARGET_DRIVING_MODE (dev=1023, the fid DriveModeChannel
     * writes and verifies). Uses [targetFromSnapshot] directly without IPC whenever the snapshot
     * already carries it; falls back to HelperClient read only when [targetFromSnapshot] is null,
     * and finally to the dev=1006 mapping in [fallback].
     */
    private suspend fun driveModeName(targetFromSnapshot: Int?, fallback: Int?): String? {
        val target = if (targetFromSnapshot != null) {
            SentinelDecoder.decodeInt(targetFromSnapshot)
        } else {
            helperClient?.let { hc ->
                runCatchingCancellable { hc.read(WriteAllowlist.DRIVE_MODE_DEV, WriteAllowlist.DRIVE_MODE_TARGET_FID)?.toInt() }
                    .getOrNull()
            }?.let { SentinelDecoder.decodeInt(it) }
        }
        val name = when (target) {
            null -> null
            DriveMode.TARGET_FLOTATION -> "FLOTATION"
            else -> DriveMode.entries.firstOrNull { it.value == target }?.name
        }
        return name ?: when (fallback) { 1 -> "ECO"; 2 -> "SPORT"; 3 -> "NORMAL"; 4 -> "SNOW"; else -> null }
    }

    // --- get_weather ---

    private suspend fun getWeather(args: JSONObject): String {
        val city = args.optString("city").trim().ifBlank { null }
        val lang = currentVoiceLanguage()
        val lat: Double
        val lon: Double
        // Name of the place the forecast is for: the geocoder's name on the city path, the
        // saved Place on the GPS path (Open-Meteo has no reverse geocoding), null if neither.
        val location: String?
        if (city != null) {
            val geo = weatherCall("geocode") { weatherClient.geocode(city, lang) }.getOrElse { return weatherErrorJson(it) }
            lat = geo.lat
            lon = geo.lon
            location = geo.name.ifBlank { null }
        } else {
            val gps = locationProvider() ?: return errorJson("нет GPS и не указан город", "没有 GPS 且未指定城市")
            lat = gps.first
            lon = gps.second
            location = placeNameAt(lat, lon)
        }
        val forecast = weatherCall("forecast") { weatherClient.forecast(lat, lon, lang) }.getOrElse { return weatherErrorJson(it) }
        if (location == null) return forecast
        // location is a String, so no put(String, float) hazard here.
        return JSONObject(forecast).put("location", location).toString()
    }

    // Same saved-place lookup as get_vehicle_state: first Place whose radius contains the fix,
    // exception-safe so a DAO failure just omits the name instead of failing the weather call.
    private suspend fun placeNameAt(lat: Double, lon: Double): String? =
        runCatchingCancellable { placeRepository.getAllSnapshot() }.getOrNull()
            ?.firstOrNull { PlaceGeometry.isInside(lat, lon, it.lat, it.lon, it.radiusM) }
            ?.name

    // One line per failed weather request: exception class, HTTP code and time only. The message
    // and the URL are never logged, the forecast query carries the car's coordinates.
    private suspend fun <T> weatherCall(step: String, call: suspend () -> Result<T>): Result<T> {
        val startMs = nowMs()
        return call().onFailure { e ->
            Log.w(TAG, "get_weather: $step failed: ${e.javaClass.simpleName} " +
                "http=${(e as? WeatherClient.HttpError)?.code ?: "-"} took=${nowMs() - startMs}ms")
        }
    }

    // Raw Throwable messages are English ("timeout", "No value for current") and must not leak
    // into the error JSON the LLM reads back to the driver; only WeatherClient.UserError carries
    // deliberately user-facing Russian text.
    private fun weatherErrorJson(e: Throwable): String {
        val userMsg = (e as? WeatherClient.UserError)?.message
        val msg = when {
            userMsg == null -> localized("погода недоступна", "天气不可用")
            isZh() && userMsg == "город не найден" -> "未找到城市"
            else -> userMsg
        }
        return JSONObject().put("error", msg).toString()
    }

    // --- web_search ---

    // Search is the primary connection's own server-side feature; only when the whole chain
    // fails does it collapse to the fixed Russian string: raw Throwable messages from search
    // engines are English and must never reach the LLM.
    private suspend fun webSearch(args: JSONObject): String {
        val query = args.optString("query").trim()
        if (query.isEmpty()) return errorJson("не указан запрос", "未指定搜索内容")
        return nativeSearch(query)
    }

    /** Native search of the PRIMARY connection; custom connections have none. */
    private suspend fun nativeSearch(query: String): String {
        val conn = runCatchingCancellable { llmConnections.primary() }.getOrNull() ?: return searchError()
        return when (conn.id) {
            LlmConnectionResolver.ID_OPENROUTER -> openRouterWebSearch(conn, query)
            else -> searchError()
        }
    }

    /** One-shot completion with the openrouter:web_search server tool doing the search server-side. */
    private suspend fun openRouterWebSearch(conn: LlmConnection, query: String): String {
        val lang = currentVoiceLanguage()
        val systemPrompt = when (lang) {
            VoiceLanguage.RU -> "Найди в интернете актуальную информацию по запросу пользователя и изложи факты кратко, по-русски, с датами и источниками."
            VoiceLanguage.ZH -> "联网查找用户问题的最新信息，并用中文简短归纳事实，附上日期和来源。"
            else -> "Find up-to-date information on the web for the user's query and summarize the facts concisely in ${lang.promptName}, with dates and sources."
        }
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemPrompt))
            .put(JSONObject().put("role", "user").put("content", query))
        val tools = JSONArray().put(JSONObject().put("type", "openrouter:web_search"))
        val extras = LlmAgentBackend.providerExtras(conn, streaming = false)
        val message = openRouterClient.chatRaw(conn.baseUrl, conn.apiKey, conn.model, messages, tools, extras)
            .getOrElse { return searchError() }
        val content = if (message.isNull("content")) null
            else message.optString("content").takeIf { it.isNotBlank() }
        return content ?: searchError()
    }

    // --- query_trips / query_charges ---

    /** Absolute range from "from"/"to" (YYYY-MM-DD, device timezone, "to" inclusive) when given;
     *  otherwise the legacy relative "period" (day/week/month back from now). Null = bad args. */
    private fun periodRange(args: JSONObject): Pair<Long, Long>? {
        val fromStr = args.optString("from").trim()
        if (fromStr.isNotEmpty()) {
            // SimpleDateFormat.parse consumes a prefix and ignores trailing garbage even with
            // isLenient=false ("2026-06-01xyz" parses fine) -- require the exact shape first.
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
            fun parseDay(s: String): Long? =
                if (!s.matches(Regex("""\d{4}-\d{2}-\d{2}"""))) null
                else runCatching { fmt.parse(s)!!.time }.getOrNull()
            val from = parseDay(fromStr) ?: return null
            val toStr = args.optString("to").trim()
            val toDay = if (toStr.isEmpty()) from else (parseDay(toStr) ?: return null)
            if (toDay < from) return null
            // Half-open day boundary (AC-14): DAO compares start_ts <= :to, so stop
            // 1 ms short of next-day midnight — an exactly-00:00 record belongs to
            // the NEXT day, not this period.
            return from to toDay + DAY_MS - 1
        }
        val now = nowMs()
        val from = when (args.optString("period")) {
            "day" -> now - DAY_MS
            "week" -> now - 7 * DAY_MS
            "month" -> now - 30 * DAY_MS
            else -> return null
        }
        return from to now
    }

    private suspend fun queryTrips(args: JSONObject): String {
        when (args.optString("mode").trim().lowercase(Locale.ROOT)) {
            "recent" -> return buildRecentTripsJson(args, tripDao)
            "counters" -> return buildTripCountersJson(
                TripQueryContext(
                    tripDao = tripDao,
                    tripCounterResets = tripCounterResets,
                    settingsRepository = settingsRepository,
                    sessionStartedAt = sessionProvider(),
                    nowMs = nowMs(),
                    language = currentVoiceLanguage(),
                ),
            )
            "tariffs" -> return buildTariffsJson(tariffPeriodDao, settingsRepository, nowMs())
            "", "summary" -> Unit
            else -> return badArgsError()
        }
        val (from, to) = periodRange(args)
            ?: return periodError()
        val s = tripDao.getPeriodSummary(from, to)
        return JSONObject().apply {
            put("trips", s.tripCount)
            put("distance_km", round1(s.totalKm))
            put("energy_kwh", round1(s.totalKwh))
            if (s.kwhKm > 0.5) put("avg_kwh_per_100km", round1(s.knownDistKwh / s.kwhKm * 100))
            put("cost", round1(s.totalCost))
            if (s.totalFuelLiters > 0.0) {
                put("fuel_liters", round1(s.totalFuelLiters))
                put("fuel_cost", round1(s.totalFuelCost))
                if (s.totalKm > 0.5) put("avg_l_per_100km", round1(s.totalFuelLiters / s.totalKm * 100))
            }
        }.toString()
    }

    private suspend fun queryCharges(args: JSONObject): String {
        val (from, to) = periodRange(args)
            ?: return periodError()
        val summary = chargeDao.getPeriodSummary(from, to)
        val split = InsightStatsAggregator.chargingWeek(
            // <= to matches getPeriodSummary's inclusive upper bound so the AC/DC split always
            // sums to the top-level totals, including a charge starting exactly at the boundary.
            chargeDao.getCompletedSince(from).filter { it.startTs <= to })
        return JSONObject().apply {
            put("sessions", summary.sessionCount)
            put("energy_kwh", round1(summary.totalKwh))
            put("cost", round1(summary.totalCost))
            put("ac_kwh", round1(split.acKwh))
            put("dc_kwh", round1(split.dcKwh))
            put("ac_sessions", split.acSessions)
            put("dc_sessions", split.dcSessions)
        }.toString()
    }

    // Mirrors the manual add path (ChargesViewModel.onCreateNewCharge + ChargeEditDialog):
    // kWh derived from SOC delta x battery capacity when both SOC given, otherwise explicit
    // kwh; cost = kWh x tariff (settings default by type unless spoken). detectionSource
    // stays "manual" so every existing screen/stat treats it like a hand-entered record.
    private suspend fun addCharge(args: JSONObject): String {
        val type = args.optString("type", "AC").uppercase(Locale.US)
        if (type != "AC" && type != "DC") return badArgsError()
        val socStart = if (args.has("soc_start")) args.optInt("soc_start", -1) else null
        val socEnd = if (args.has("soc_end")) args.optInt("soc_end", -1) else null
        if (socStart != null && socStart !in 0..100) return badArgsError()
        if (socEnd != null && socEnd !in 0..100) return badArgsError()
        if (socStart != null && socEnd != null && socEnd <= socStart) {
            return errorJson("конечный процент должен быть больше начального", "结束电量百分比必须大于开始百分比")
        }

        val kwhFromSoc = if (socStart != null && socEnd != null) {
            val capacity = runCatchingCancellable { settingsRepository.getBatteryCapacity() }
                .getOrDefault(72.9)
            (socEnd - socStart) / 100.0 * capacity
        } else null
        val kwhManual = if (args.has("kwh")) args.optDouble("kwh").takeIf { it > 0.0 } else null
        val kwh = kwhFromSoc ?: kwhManual
            ?: return errorJson("нужен либо процент заряда с и по, либо количество кВтч", "需要提供起止电量百分比或充电度数（kWh）")

        val spokenTariff = if (args.has("tariff")) {
            args.optDouble("tariff").takeIf { it >= 0.0 } ?: return badArgsError()
        } else null

        val startTs = args.optString("date").trim().let { dateStr ->
            if (dateStr.isEmpty()) System.currentTimeMillis()
            else parseDayToNoon(dateStr) ?: return errorJson("дата должна быть в формате ГГГГ-ММ-ДД", "日期格式应为 YYYY-MM-DD")
        }

        val cost = chargeCost(spokenTariff, startTs, type, kwh)
        val tariff = if (kwh > 0.0) cost / kwh else 0.0

        val saved = saveManualCharge(
            ChargeEntity(
                id = 0L,
                startTs = startTs,
                endTs = startTs + 3_600_000L,
                type = type,
                gunState = 2,
                detectionSource = "manual",
                socStart = socStart,
                socEnd = socEnd,
                kwhCharged = kwh,
                kwhChargedSoc = kwhFromSoc,
                cost = cost,
                costManual = spokenTariff != null,
            )
        )
        if (!saved) return internalError()

        val currency = runCatchingCancellable { settingsRepository.getCurrency() }.getOrNull()
        return JSONObject()
            .put("ok", true)
            .put("type", type)
            .apply {
                if (socStart != null) put("soc_start", socStart)
                if (socEnd != null) put("soc_end", socEnd)
            }
            .put("kwh", Math.round(kwh * 100) / 100.0)
            .put("cost", Math.round(cost * 100) / 100.0)
            .put("tariff", tariff)
            .apply { currency?.let { put("currency", it.symbol) } }
            .toString()
    }

    /**
     * Stores a hand-entered session and re-prices what it can affect: a backdated charge
     * changes what a kWh in the pack cost from that day on, so the trips already priced
     * after it have to be re-priced too. False when the row could not be written.
     */
    private suspend fun saveManualCharge(charge: ChargeEntity): Boolean {
        runCatchingCancellable { chargeDao.insert(charge) }.getOrElse { return false }
        runCatchingCancellable { costCalculator?.recalculate(charge.startTs, Long.MAX_VALUE) }
        return true
    }

    /**
     * A spoken rate is the user pricing the session by hand; without one the period covering
     * that date decides, losses included.
     */
    private suspend fun chargeCost(
        spokenTariff: Double?,
        startTs: Long,
        type: String,
        kwh: Double,
    ): Double {
        if (spokenTariff != null) return kwh * spokenTariff
        return runCatchingCancellable {
            costCalculator?.costForNewCharge(startTs = startTs, type = type, kwhCharged = kwh)
        }.getOrNull() ?: 0.0
    }

    private suspend fun statsSummary(args: JSONObject): String {
        val periodDays = if (args.optString("period") == "month") 30 else 7
        val metrics = runCatchingCancellable { insightsManager.dynamicsFor(periodDays) }
            .getOrElse { return internalError() }
        val insightJson = buildInsightJson(
            runCatchingCancellable { insightsManager.getDisplayInsight(periodDays) }.getOrNull(),
        )
        if (metrics.isEmpty() && insightJson == null) return errorJson("недостаточно данных за период", "该时间段数据不足")
        val arr = JSONArray()
        for (m in metrics) {
            arr.put(
                JSONObject()
                    .put("label", m.label)
                    .put("current", m.current)
                    .putOpt("previous", m.previous)
                    .putOpt("change_pct", m.changePct)
                    .put("sentiment", m.sentiment),
            )
        }
        return JSONObject()
            .put("period_days", periodDays)
            .put("metrics", arr)
            .putOpt("insight", insightJson)
            .toString()
    }

    private fun buildInsightJson(insight: InsightData?): JSONObject? {
        if (insight == null) return null
        val hasContent = insight.title.isNotBlank() || insight.summary.isNotBlank() || insight.insights.isNotEmpty()
        if (!hasContent) return null
        return JSONObject()
            .putOpt("title", insight.title.takeIf { it.isNotBlank() })
            .putOpt("summary", insight.summary.takeIf { it.isNotBlank() })
            .putOpt("tone", insight.tone.takeIf { it.isNotBlank() })
            .putOpt("findings", insight.insights.takeIf { it.isNotEmpty() }?.let(::JSONArray))
    }

    // Strict YYYY-MM-DD -> that local day at 12:00 (backdated entries need no exact time;
    // noon keeps the record inside the intended calendar day in any timezone math).
    private fun parseDayToNoon(s: String): Long? {
        if (!s.matches(Regex("""\d{4}-\d{2}-\d{2}"""))) return null
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
        val day = runCatching { fmt.parse(s)!!.time }.getOrNull() ?: return null
        return day + 12L * 3_600_000L
    }

    // --- control tools ---

    // П7 origin-based defense: a dangerous agent-initiated action never fires
    // directly. It shows a confirmation overlay and dispatches ONLY from the
    // user's "confirm" tap (via confirmScope, off the UI thread). Fail-closed:
    // if the overlay cannot be shown (SYSTEM_ALERT_WINDOW not granted), the
    // action is refused, never executed silently.
    private fun confirmDangerous(action: ActionDef, summary: String): String {
        val lang = currentVoiceLanguage()
        val localizedSummary = dangerousActionKey(action)
            ?.let { VoiceOverlayText.dangerousActionSummary(lang, it) }
            ?: summary.takeIf { isReadableForLanguage(it, lang) }
            ?: VoiceOverlayText.confirmTitle(lang)
        val shown = confirmGate(
            context,
            VoiceOverlayText.confirmTitle(lang),
            localizedSummary,
            // Re-read live vehicle data at confirm time (mirrors AutomationEngine ~line 573):
            // the overlay can sit open while the car accelerates, so the >30 km/h unlock
            // gate must see current speed, not the stale snapshot captured at tool-call time.
            { confirmScope.launch { actionDispatcher.dispatch(action, TrackingService.lastData.value) } },
            { },
        )
        return if (shown) {
            JSONObject().put("ok", true).put("status", VoiceOverlayText.actionConfirmedStatus(lang)).toString()
        } else {
            JSONObject().put("ok", false)
                .put("error", VoiceOverlayText.actionDeniedError(lang))
                .toString()
        }
    }

    private suspend fun vehicleControl(args: JSONObject): String {
        val device = args.optString("device").trim()
        val legacyInput = args.optString("command").trim()
        if (device.isEmpty() && legacyInput.isEmpty()) return errorJson("не указана команда", "未指定命令")
        val valueOrNull = if (args.has("value") && !args.isNull("value")) args.optInt("value") else null
        val (inputLabel, command) = resolveVehicleControl(args, device, legacyInput, valueOrNull)
            ?: return unknownCommandError(device.ifEmpty { legacyInput })
        val snapshot = gate.vehicleSnapshot()
        // Fail-closed, same invariant as VoiceController.execute: safetyBlockReason()
        // allows window-open when the whole snapshot is missing, so refuse here.
        if (snapshot == null && (ActionDispatcher.isWindowOpenCommand(command) || ActionDispatcher.isSunroofOpenCommand(command))) {
            return errorJson("скорость неизвестна, окна и люк не открываю", "车速未知，不打开车窗和天窗")
        }
        val actionDef = ActionDef(command = command, displayName = command, kind = "param")
        if (ActionDispatcher.isDangerousAction(actionDef)) {
            val label = confirmActionLabel(inputLabel, command, currentVoiceLanguage())
            return confirmDangerous(actionDef.copy(displayName = label), label)
        }
        val result = actionDispatcher.dispatch(actionDef, data = snapshot)
        return dispatchJson(result)
    }

    private fun resolveVehicleControl(
        args: JSONObject,
        device: String,
        legacyInput: String,
        valueOrNull: Int?,
    ): Pair<String, String>? {
        if (device.isNotEmpty()) {
            val target = args.optString("target").trim().ifEmpty { null }
            val action = args.optString("action").trim().ifEmpty { null }
            val resolved = AgentCommandCatalog.resolveStructured(device, target, action, valueOrNull) ?: return null
            val label = listOfNotNull(device, target, action, valueOrNull?.toString()).joinToString("/")
            return label to resolved
        }
        // Backward compatibility for legacy flat catalog ids and raw Chinese strings.
        val resolved = AgentCommandCatalog.resolve(legacyInput, valueOrNull)
            ?: legacyInput.takeIf {
                CommandTranslator.resolve(it).isNotEmpty() ||
                    CommandTranslator.resolveSeat(it) != null ||
                    CommandTranslator.resolveRearSeatHeat(it) != null
            } ?: return null
        return legacyInput to resolved
    }

    private fun dangerousActionKey(action: ActionDef): String? = when (action.kind) {
        "param" -> dangerousParamKey(action.command)
        "sentry" -> if (action.payload == "0") "sentry_off" else null
        "call" -> "call"
        "toggle" -> DANGEROUS_TOGGLE_KEYS[action.payload]
        else -> null
    }

    private fun dangerousParamKey(command: String): String? = when {
        ActionDispatcher.isFrontTrunkOpenCommand(command) -> "front_trunk_open"
        ActionDispatcher.isRearTrunkOpenCommand(command) -> "rear_trunk_open"
        ActionDispatcher.isDoorUnlockCommand(command) -> "doors_unlock"
        else -> null
    }

    /** Human-readable, language-appropriate non-CJK label for the dangerous-action confirmation overlay. */
    private fun confirmActionLabel(input: String, command: String, lang: VoiceLanguage): String {
        dangerousParamKey(command)
            ?.let { VoiceOverlayText.dangerousActionSummary(lang, it) }
            ?.let { return it }
        if (lang == VoiceLanguage.RU) {
            catalogActionLabel(input, command)?.let { return it }
            VoiceCommandLabels.of(command).takeIf(::isReadableLabel)?.let { return it }
        }
        return input.takeIf { isReadableForLanguage(it, lang) } ?: VoiceOverlayText.confirmTitle(lang)
    }

    private fun catalogActionLabel(input: String, command: String): String? =
        AgentCommandCatalog.ALL
            .firstOrNull { it.id == input || (it.value == null && it.chinese(null) == command) }
            ?.ru?.takeIf(::isReadableLabel)

    private fun isReadableLabel(text: String): Boolean = text.isNotBlank() && !containsCjk(text)

    private fun isReadableForLanguage(text: String, lang: VoiceLanguage): Boolean =
        isReadableLabel(text) && (lang in CYRILLIC_VOICE_LANGUAGES || !containsCyrillic(text))

    private fun unknownCommandError(input: String): String {
        val sample = AgentCommandCatalog.ALL.take(10).joinToString(", ") { it.id }
        return JSONObject().put("error", localized(
            "неизвестная команда '$input'. Доступные команды: $sample…",
            "未知命令 '$input'。可用命令：$sample…",
        )).toString()
    }

    private suspend fun mediaVolume(args: JSONObject): String {
        val op = args.optString("op").trim()
        if (op.isEmpty()) return errorJson("не указана операция", "未指定操作")
        val result = actionDispatcher.dispatch(
            ActionDef(command = "media_volume", displayName = "media_volume",
                kind = "media_volume", payload = op),
            data = gate.vehicleSnapshot(),
        )
        return dispatchJson(result)
    }

    private suspend fun mediaControl(args: JSONObject): String =
        when (val action = args.optString("action").trim().lowercase(Locale.ROOT)) {
            "play", "pause", "next", "previous" -> {
                val result = actionDispatcher.dispatch(
                    ActionDef(command = "media_key", displayName = "media_key", kind = "media_key", payload = action),
                    data = gate.vehicleSnapshot(),
                )
                dispatchJson(result)
            }
            "now_playing" -> nowPlayingJson()
            "" -> errorJson("не указано действие media_control", "未指定 media_control 的动作")
            else -> JSONObject().put("error", localized(
                "неизвестное действие media_control: $action",
                "未知的 media_control 动作：$action",
            )).toString()
        }

    private fun nowPlayingJson(): String {
        val info = runCatchingCancellable { nowPlayingProvider() }.getOrNull()
            ?: return JSONObject().put("playing", false).toString()
        return JSONObject()
            .put("playing", info.playing)
            .putOpt("title", info.title?.takeIf { it.isNotBlank() })
            .putOpt("artist", info.artist?.takeIf { it.isNotBlank() })
            .putOpt("package", info.packageName?.takeIf { it.isNotBlank() })
            .toString()
    }

    private suspend fun runAutomation(args: JSONObject): String {
        val name = args.optString("name").trim()
        if (name.isEmpty()) return errorJson("не указано имя", "未指定名称")
        val rule = ruleDao.getEnabled()
            .firstOrNull { it.name.trim().equals(name, ignoreCase = true) }
            ?: return errorJson("автоматизация не найдена", "未找到该自动化")
        return when (automationEngine.fireVoiceRule(rule.id, gate.vehicleSnapshot())) {
            VoiceFireResult.Fired -> OK
            VoiceFireResult.Confirming -> JSONObject()
                .put("ok", true)
                .put("status", VoiceOverlayText.actionConfirmedStatus(currentVoiceLanguage()))
                .toString()
            VoiceFireResult.ParkRequired -> errorJson("выполняется только на паркинге", "仅可在驻车时执行")
            VoiceFireResult.SpeedUnknown -> errorJson("скорость неизвестна", "车速未知")
            VoiceFireResult.NotFound -> errorJson("автоматизация не найдена", "未找到该自动化")
        }
    }

    private suspend fun listAutomations(): String {
        val rules = runCatchingCancellable { ruleDao.getAllList() }
            .getOrElse { return errorJson("не удалось прочитать автоматизации", "无法读取自动化列表") }
        val lastLogsByRule: Map<Long, RuleLogEntity> = ruleLogDao?.let { dao ->
            runCatchingCancellable { dao.getLastPerRule().first() }
                .getOrNull()
                ?.associateBy { it.ruleId }
        }.orEmpty()
        val arr = JSONArray()
        rules.forEach { rule ->
            arr.put(JSONObject().apply {
                put("name", rule.name)
                put("enabled", rule.enabled)
                put("triggers", TriggerDef.listFromJson(rule.triggers).joinToString(", ") { it.displayName })
                put("actions", ActionDef.listFromJson(rule.actions).joinToString(", ") { it.displayName })
                lastLogsByRule[rule.id]?.let { log ->
                    put(
                        "last_run",
                        JSONObject()
                            .put("at", log.triggeredAt)
                            .put("outcome", if (log.success) "ok" else "error")
                            .put("reason", log.actionsResult),
                    )
                }
            })
        }
        return JSONObject().put("automations", arr).toString()
    }

    // --- places ---

    private suspend fun listPlaces(): String {
        val places = runCatchingCancellable { placeRepository.getAllSnapshot() }
            .getOrElse { return errorJson("не удалось прочитать места", "无法读取地点列表") }
        val arr = JSONArray()
        places.forEach { p ->
            arr.put(JSONObject()
                .put("name", p.name)
                .put("lat", p.lat)
                .put("lon", p.lon)
                .put("radius_m", p.radiusM))
        }
        return JSONObject().put("places", arr).toString()
    }

    private suspend fun createPlace(args: JSONObject): String {
        val name = args.optString("name").trim()
        if (name.isEmpty()) return errorJson("не указано имя", "未指定名称")
        if (name.length > 40) return errorJson("имя длиннее 40 символов", "名称超过 40 个字符")
        val existing = runCatchingCancellable { placeRepository.getAllSnapshot() }
            .getOrElse { return errorJson("не удалось создать место", "无法创建地点") }
        if (existing.any { it.name.trim().equals(name, ignoreCase = true) }) {
            return JSONObject().put("error", localized(
                "место с именем «$name» уже существует",
                "名为「$name」的地点已存在",
            )).toString()
        }
        if (existing.size >= MAX_PLACES) {
            return errorJson("достигнут предел в 50 мест", "已达到 50 个地点的上限")
        }
        val hasLat = args.has("lat") && !args.isNull("lat")
        val hasLon = args.has("lon") && !args.isNull("lon")
        val coords: Pair<Double, Double> = when {
            hasLat && hasLon -> {
                val la = args.optDouble("lat", Double.NaN)
                val lo = args.optDouble("lon", Double.NaN)
                if (!la.isFinite() || la !in -90.0..90.0 || !lo.isFinite() || lo !in -180.0..180.0) {
                    return errorJson("некорректные координаты", "坐标不正确")
                }
                la to lo
            }
            hasLat != hasLon -> return errorJson("нужны обе координаты lat и lon", "需要同时提供 lat 和 lon 坐标")
            else -> locationProvider()
                ?: return errorJson(
                    "нет GPS-позиции; назови координаты или создай место на экране Автоматизации",
                    "没有 GPS 定位；请提供坐标，或在自动化界面创建地点",
                )
        }
        // Same radius bounds as PlaceEditDialog (20..500 m).
        val radius = args.optInt("radius_m", 100).coerceIn(20, 500)
        runCatchingCancellable {
            placeRepository.insert(PlaceEntity(name = name, lat = coords.first, lon = coords.second, radiusM = radius))
        }.getOrElse { return errorJson("не удалось создать место", "无法创建地点") }
        return JSONObject().put("ok", true).put("name", name).put("radius_m", radius).toString()
    }

    // --- driver memory ---

    private fun rememberFact(args: JSONObject): String {
        val rawSlot = args.optString("slot").trim().takeIf { it.isNotEmpty() }
        val slot = if (rawSlot != null) {
            DriverMemory.Slot.fromKey(rawSlot)
                ?: return JSONObject().put("error", localized(
                    "неизвестный слот: $rawSlot",
                    "未知槽位：$rawSlot",
                )).toString()
        } else null
        val replaceId = args.optString("replace_id").trim().takeIf { it.isNotEmpty() }
        return when (val result = driverMemory.remember(args.optString("fact"), slot = slot, replaceId = replaceId)) {
            is RememberResult.Stored -> JSONObject().put("ok", true)
                .put("fact", result.fact)
                .apply {
                    slot?.let { put("slot", it.key) }
                    result.evicted?.let { put("evicted", it) }
                }
                .toString()
            RememberResult.Duplicate -> """{"ok":true,"duplicate":true}"""
            is RememberResult.Rejected -> JSONObject().put("error", rememberRejectedReason(result.reason)).toString()
        }
    }

    private fun rememberRejectedReason(reason: String): String = when {
        !isZh() -> reason
        reason == "пустой факт" -> "内容为空"
        reason == "факт не найден" -> "未找到要替换的信息"
        else -> reason
    }

    private fun forgetFact(args: JSONObject): String {
        if (requireBoolArg(args, "all") == true) {
            val count = driverMemory.forgetAll()
            dayMemory?.forgetAll()
            onForgetAllHistory?.invoke()
            return JSONObject().put("ok", true).put("forgotten_all", count).toString()
        }
        val id = args.optString("id").trim()
        if (id.isNotEmpty()) {
            val removed = driverMemory.forgetById(id)
            return JSONObject().put("ok", true).put("id", id).put("removed", removed).toString()
        }
        val rawSlot = args.optString("slot").trim()
        if (rawSlot.isNotEmpty()) {
            val slot = DriverMemory.Slot.fromKey(rawSlot)
                ?: return JSONObject().put("error", localized(
                    "неизвестный слот: $rawSlot",
                    "未知槽位：$rawSlot",
                )).toString()
            return JSONObject().put("ok", true).put("slot", slot.key).put("cleared", driverMemory.clearSlot(slot)).toString()
        }
        val query = args.optString("fact").trim()
        if (query.isEmpty()) return errorJson("не указано, что забыть", "未指定要忘记的内容")
        return JSONObject().put("ok", true)
            .put("forgotten", JSONArray(driverMemory.forget(query))).toString()
    }

    // --- navigation ---

    /** Per-command options of a route: «поехали» vs «построй маршрут». There is no target-app
     *  option: every route goes to the AMap family, so an `app` left in an old rule or an
     *  over-eager model call is simply not read (see [navigateTo]). */
    private data class NavOptions(val go: Boolean = false)

    private suspend fun navigateTo(args: JSONObject): String {
        val destination = args.optString("destination").trim()
        // «поехали туда» vs «построй маршрут»: only the first one lets us press «出发».
        val opts = NavOptions(args.optBoolean("go", false))
        if (args.has("lat") && args.has("lon")) {
            val label = destination.ifEmpty { localized("точка", "该地点") }
            return dispatchRoute(args.getDouble("lat"), args.getDouble("lon"), "destination", label, opts)
        }
        if (destination.isEmpty()) return errorJson("не указано, куда ехать", "未指定目的地")
        homeWorkTarget(destination)?.let { return navigateHomeWork(it, opts).json }
        val placesResult = runCatchingCancellable { placeRepository.getAllSnapshot() }
        val place = placesResult.getOrNull()?.firstOrNull { it.name.equals(destination, ignoreCase = true) }
        if (place != null) return dispatchRoute(place.lat, place.lon, "place", place.name, opts)
        // Free text: geocode (Open-Meteo, city-level) so the Navigator builds a real route from
        // the current position instead of just opening map search (field defect APK 336: «маршрут
        // до Орши» opened a search window). Street-level addresses do not geocode and fall back.
        val geo = runCatchingCancellable { weatherClient.geocode(destination, currentVoiceLanguage()) }
            .getOrNull()?.getOrNull()
        if (geo != null) return dispatchRoute(geo.lat, geo.lon, "destination", geo.name, opts)
        val result = dispatchNavigate(localized("Навигация", "导航"), JSONObject().put("query", destination))
        if (!result.success) return JSONObject()
            .put("error", result.reason ?: localized("не получилось открыть Навигатор", "无法打开导航")).toString()
        routeDestination = null
        return JSONObject().put("ok", true).put("mode", "search")
            .put("note", localized(
                "точку не удалось найти автоматически, открыт поиск на карте",
                "未能自动找到该地点，已打开地图搜索",
            )).toString()
    }

    private suspend fun showOnMap(args: JSONObject): String =
        when (args.optString("mode").trim().lowercase(Locale.ROOT)) {
            "search" -> {
                val searchArgs = if (args.optString("query").isBlank() && args.optString("destination").isNotBlank()) {
                    JSONObject(args.toString()).put("query", args.optString("destination"))
                } else args
                searchOnMap(searchArgs)
            }
            "point" -> {
                val pointArgs = if (args.optString("destination").isBlank() && args.optString("query").isNotBlank()) {
                    JSONObject(args.toString()).put("destination", args.optString("query"))
                } else args
                showPointOnMap(pointArgs)
            }
            "" -> when {
                args.has("lat") && args.has("lon") -> showPointOnMap(args)
                args.optString("query").isNotBlank() -> searchOnMap(args)
                args.optString("destination").isNotBlank() -> showPointOnMap(args)
                else -> badArgsError()
            }
            else -> badArgsError()
        }

    private suspend fun searchOnMap(args: JSONObject): String {
        val query = args.optString("query").trim()
        if (query.isEmpty()) return errorJson("не указано, что искать", "未指定搜索内容")
        val result = dispatchNavigate(localized("Поиск на карте", "地图搜索"), JSONObject().put("query", query))
        if (!result.success) return JSONObject()
            .put("error", result.reason ?: localized("не получилось открыть Навигатор", "无法打开导航")).toString()
        return JSONObject().put("ok", true).put("mode", "search")
            .put("note", localized(
                "открыта выдача в Навигаторе, пользователь выберет точку сам",
                "已打开导航搜索结果，由用户自行选择地点",
            )).toString()
    }

    private suspend fun showPointOnMap(args: JSONObject): String {
        val destination = args.optString("destination").trim()
        if (destination.isEmpty() && !(args.has("lat") && args.has("lon"))) return badArgsError()
        // Explicit coordinates take priority; otherwise resolve from saved places or geocode.
        val coords: Triple<Double, Double, String>? = if (args.has("lat") && args.has("lon")) {
            Triple(args.getDouble("lat"), args.getDouble("lon"), destination.ifEmpty { localized("точка", "该地点") })
        } else {
            val place = runCatchingCancellable { placeRepository.getAllSnapshot() }
                .getOrNull()?.firstOrNull { it.name.equals(destination, ignoreCase = true) }
            if (place != null) Triple(place.lat, place.lon, place.name)
            else runCatchingCancellable { weatherClient.geocode(destination, currentVoiceLanguage()) }
                .getOrNull()?.getOrNull()?.let { Triple(it.lat, it.lon, it.name) }
        }
        // No coordinates found (street-level address etc.): degrade to map search so the
        // user still sees the point in the Navigator's search results.
        if (coords == null) return searchOnMap(JSONObject().put("query", destination))
        val result = dispatchNavigate(localized("Точка на карте", "地图上的点"),
            JSONObject().put("show", true).put("lat", coords.first)
                .put("lon", coords.second).put("label", coords.third))
        if (!result.success) return JSONObject()
            .put("error", result.reason ?: localized("не получилось открыть Навигатор", "无法打开导航")).toString()
        return JSONObject().put("ok", true).put("mode", "show").put("point", coords.third).toString()
    }

    private data class HomeWork(val placeName: String, val shortcut: String)

    private fun homeWorkTarget(destination: String): HomeWork? =
        when (destination.lowercase(Locale.ROOT)) {
            in HOME_WORDS -> HomeWork("Дом", "home")
            in WORK_WORDS -> HomeWork("Работа", "work")
            else -> null
        }

    /**
     * «домой» / «на работу» routed. [error]: the navigate action's refusal, null when it reported
     * success; [viaPlace]: the DiKa Place [placeName] carried the route, not the navigator's
     * own saved point; [json]: the agent's tool answer.
     */
    class HomeWorkRoute(
        val error: String?, val viaPlace: Boolean, val placeName: String, val json: String,
        /** The navigator refused its saved point and named no reason of its own. */
        val addressMissing: Boolean = false,
    )

    private fun currentVoiceLanguage(): VoiceLanguage = runCatching {
        VoiceLanguage.fromCode(voiceSettings.read().language.value)
    }.getOrDefault(VoiceLanguage.DEFAULT)

    private fun isZh(): Boolean = currentVoiceLanguage() == VoiceLanguage.ZH

    /** Russian text for the non-Chinese builds, Chinese for the default China build. */
    private fun localized(ru: String, zh: String): String = if (isZh()) zh else ru

    private fun errorJson(ru: String, zh: String): String =
        JSONObject().put("error", localized(ru, zh)).toString()

    private fun periodError(): String = errorJson(
        "укажи period (day/week/month) или даты from и to в формате ГГГГ-ММ-ДД",
        "请指定 period（day/week/month）或 from 和 to 日期（格式 YYYY-MM-DD）",
    )

    private fun searchError(): String = errorJson("поиск недоступен", "搜索不可用")

    private fun badArgsError(): String = errorJson("некорректные аргументы", "参数不正确")

    private fun internalError(): String = errorJson("внутренняя ошибка инструмента", "工具内部错误")

    /** The offline phrases «поехали домой» ([go]) and «маршрут домой» (built, not started), and the
     *  same for «на работу» ([shortcut] "home" / "work"): the agent's own route. */
    suspend fun routeHomeWork(shortcut: String, go: Boolean): HomeWorkRoute =
        routeHomeWork(shortcut, go, currentVoiceLanguage())

    suspend fun routeHomeWork(shortcut: String, go: Boolean, language: VoiceLanguage): HomeWorkRoute =
        navigateHomeWork(
            requireNotNull(homeWorkTarget(shortcut)) { "unknown shortcut $shortcut" },
            NavOptions(go = go),
            language,
        )

    // "домой"/"на работу": the DiKa Place wins (exact coordinates, range assessment works),
    // then the Navigator's own saved Home/Work via its exported shortcut actions.
    private suspend fun navigateHomeWork(
        target: HomeWork,
        opts: NavOptions,
        language: VoiceLanguage = currentVoiceLanguage(),
    ): HomeWorkRoute {
        val preferredName = VoiceOverlayText.homeWorkPlaceName(language, target.shortcut)
        val placeLabel = preferredName ?: target.placeName
        val allPlaces = runCatchingCancellable { placeRepository.getAllSnapshot() }.getOrNull().orEmpty()
        val place = preferredName?.let { name ->
            allPlaces.firstOrNull { it.name.equals(name, ignoreCase = true) }
        } ?: allPlaces.firstOrNull { it.name.equals(target.placeName, ignoreCase = true) }
        if (place != null) {
            val json = dispatchRoute(place.lat, place.lon, "place", place.name, opts)
            val error = JSONObject(json).optString("error").takeIf(String::isNotEmpty)
            return HomeWorkRoute(error, viaPlace = true, placeLabel, json)
        }
        val result = dispatchNavigate(localized("Навигация", "导航"),
            JSONObject().put("shortcut", target.shortcut).put("go", opts.go))
        if (!result.success) {
            val error = result.reason ?: localized(
                "адрес не найден: добавь Место \"$placeLabel\" в DiKa " +
                    "или сохрани точку \"$placeLabel\" в Навигаторе",
                "未找到地址：请在 DiKa 中添加地点「$placeLabel」，" +
                    "或在导航中保存该点「$placeLabel」",
            )
            return HomeWorkRoute(error, viaPlace = false, placeLabel,
                JSONObject().put("error", error).toString(), addressMissing = result.reason == null)
        }
        // A new route to a point we do not know: the previous destination is no longer the route.
        routeDestination = null
        return HomeWorkRoute(null, viaPlace = false, placeLabel, JSONObject().put("ok", true)
            .put("mode", "route").put("target", placeLabel)
            .put("note", localized(
                "если адрес \"$placeLabel\" сохранён в Навигаторе, " +
                    "маршрут построится по нему; запас хода не оценивался, координаты неизвестны",
                "如果导航中已保存地址「$placeLabel」，" +
                    "将按该地址规划路线；未估算续航，坐标未知",
            )).toString())
    }

    private suspend fun dispatchRoute(
        lat: Double, lon: Double, labelKey: String, label: String, opts: NavOptions = NavOptions(),
    ): String {
        val result = dispatchNavigate(localized("Навигация", "导航"),
            JSONObject().put("lat", lat).put("lon", lon).put("go", opts.go))
        if (!result.success) return JSONObject()
            .put("error", result.reason ?: localized("не получилось открыть Навигатор", "无法打开导航")).toString()
        rememberRoute(lat, lon)
        val json = JSONObject().put("ok", true).put("mode", "route").put(labelKey, label)
        rangeAssessment(lat, lon)?.let { ra ->
            ra.keys().forEach { k -> json.put(k, ra.get(k)) }
        }
        return json.toString()
    }

    // Same distance-vs-range math as rangeToDestination, but advisory: returns null when
    // any input is missing so route dispatch is never blocked by a failed assessment.
    private suspend fun rangeAssessment(lat: Double, lon: Double): JSONObject? {
        val gps = locationProvider() ?: return null
        val d = gate.vehicleSnapshot() ?: return null
        val straightKm = PlaceGeometry.distanceMeters(gps.first, gps.second, lat, lon) / 1000.0
        val distanceKm = (straightKm * ROAD_FACTOR).roundToInt()
        if (isHybrid()) {
            val hybridRange = hybridDashboardRange(d) ?: return null
            val json = JSONObject().put("distance_km", distanceKm)
            hybridRange.evKm?.let { json.put("ev_range_km", it) }
            hybridRange.fuelKm?.let { json.put("fuel_range_km", it) }
            val total = hybridRange.totalKm ?: return json
            return appendRangeVerdict(json, total, distanceKm, hybrid = true)
        }
        val range = runCatchingCancellable {
            rangeCalculator.estimate(d.soc, d.totalElecConsumption, d.avgBatTemp, d.exteriorTemp)
        }.getOrNull()?.roundToInt() ?: return null
        return appendRangeVerdict(JSONObject().put("distance_km", distanceKm), range, distanceKm, hybrid = false)
    }

    private fun appendRangeVerdict(json: JSONObject, range: Int, distanceKm: Int, hybrid: Boolean): JSONObject {
        val reserve = range - distanceKm
        json.put("range_km", range)
            .put("enough", range >= distanceKm)
            .put("reserve_km", reserve)
            .put("note", localized(
                "distance_km примерное (по прямой с коэффициентом 1.25), не называй его " +
                    "точным остатком пути; точный километраж и время даёт get_route_info во время ведения",
                "distance_km 是估算值（直线距离乘系数 1.25），不要把它说成精确的剩余路程；" +
                    "行驶中的精确公里数和时间由 get_route_info 提供",
            ))
        if (range < distanceKm || reserve < distanceKm * 0.2) {
            json.put("charge_note",
                if (hybrid) localized("общего запаса хода впритык или не хватит, предупреди водителя",
                    "综合续航刚好或不够，请提醒驾驶员")
                else localized("заряда впритык или не хватит, предупреди и предложи найти зарядки по пути",
                    "电量刚好或不够，请提醒并建议沿途寻找充电站"))
        }
        return json
    }

    // --- find_chargers ---

    /** Where the agent's own navigate_to last built a route, for find_chargers ahead. In memory
     *  only: [session] ties it to the trip it was built in, [startKm] = straight km to it then. */
    private data class RouteDestination(val lat: Double, val lon: Double, val session: Long?, val startKm: Double?)

    @Volatile private var routeDestination: RouteDestination? = null

    /** Test seam - the GPS fixes of the last minutes, for the direction of travel. */
    internal var recentTrackProvider: () -> List<TrackPoint> =
        { TrackingService.recentTrack.snapshot(SystemClock.elapsedRealtime()) }

    /** Test seam - the ignition-on stamp of the current trip, null while the car is idle. */
    internal var sessionProvider: () -> Long? = { TrackingService.sessionStartedAt.value }

    private fun rememberRoute(lat: Double, lon: Double) {
        val startKm = locationProvider()?.let { PlaceGeometry.distanceMeters(it.first, it.second, lat, lon) / 1000.0 }
        routeDestination = RouteDestination(lat, lon, sessionProvider(), startKm)
    }

    /** What the car is doing, for find_chargers: course over the last kilometre, speed, the
     *  destination of the route built in this trip while still heading to it, range. */
    private data class TripContext(
        val course: Double? = null,
        val speedKmh: Int? = null,
        val destination: LatLon? = null,
        val rangeKm: Double? = null,
    )

    private suspend fun tripContext(car: LatLon): TripContext {
        val track = runCatchingCancellable { recentTrackProvider() }.getOrDefault(emptyList())
        val course = TravelCourse.of(track)
        val d = gate.vehicleSnapshot()
        val rangeKm = d?.let {
            if (isHybrid()) hybridDashboardRange(it)?.totalKm?.toDouble()
            else runCatchingCancellable {
                rangeCalculator.estimate(it.soc, it.totalElecConsumption, it.avgBatTemp, it.exteriorTemp)
            }.getOrNull()
        }
        val session = sessionProvider()
        val destination = routeDestination
            ?.takeIf { session != null && it.session == session }
            ?.let { LatLon(it.lat, it.lon) to it.startKm }
            ?.takeIf { (point, startKm) -> ChargerSelection.stillApproaching(car, point, startKm, course) }
            ?.first
        return TripContext(course, d?.speed ?: track.lastOrNull()?.speedKmh?.roundToInt(), destination, rangeKm)
    }

    private suspend fun findChargers(args: JSONObject): String {
        val city = args.optString("city").trim()
        val origin = if (city.isNotEmpty()) {
            runCatchingCancellable { weatherClient.geocode(city, currentVoiceLanguage()) }.getOrNull()?.getOrNull()
                ?.let { LatLon(it.lat, it.lon) }
                ?: return errorJson("не нашёл такую точку, уточни название", "未找到该地点，请确认名称")
        } else locationProvider()?.let { LatLon(it.first, it.second) }
            ?: return errorJson("нет GPS и не указан город", "没有 GPS 且未指定城市")
        val connector = ChargeConnector.parse(args.optString("connector"))
            ?: runCatchingCancellable { settingsRepository.getChargeConnector() }.getOrDefault(ChargeConnector.GBT)
        // The direction of travel belongs to the car, not to a city asked by name.
        val trip = if (city.isEmpty()) tripContext(origin) else TripContext()
        val (where, radiusKm) = chargerScope(args, city.isNotEmpty(), trip)
        val found = runCatchingCancellable {
            chargerSearchClient.find(origin.lat, origin.lon, radiusKm * 1000, connector)
        }.getOrNull()?.getOrNull()
            ?: return errorJson(
                "сервис поиска зарядок недоступен, попробуй позже",
                "充电站搜索服务不可用，请稍后再试",
            )
        val choice = ChargerSelection.choose(origin, found.stations, connector, where, trip.course, trip.destination)
        // Counts and modes only: no place, name or coordinate.
        Log.i(TAG, "find_chargers: source=${found.source.code} found=${found.stations.size} picks=${choice.picks.size} " +
            "where=${where.code} ahead=${choice.ahead} course=${trip.course != null} dest=${trip.destination != null} " +
            "radius=${radiusKm}km connector=${connector.key} missing=${choice.connectorMissing} range=${trip.rangeKm != null}")
        Trace.event(TraceArea.AGENT, "chargers", "source" to found.source.code, "found" to found.stations.size,
            "picks" to choice.picks.size, "where" to where.code, "ahead" to choice.ahead.name.lowercase(),
            "radius_km" to radiusKm, "connector" to connector.key, by = Trace.cause())
        return chargersJson(found, choice, connector, radiusKm, trip)
    }

    /** Direction and radius of the search: a city is searched around it; `ahead` looks 30-100 km
     *  out by speed when the course or the route's end is known; otherwise 30 km around. */
    private fun chargerScope(args: JSONObject, city: Boolean, trip: TripContext): Pair<ChargerWhere, Int> {
        val asked = ChargerWhere.entries.firstOrNull { it.code.equals(args.optString("where").trim(), ignoreCase = true) }
        val where = if (city) ChargerWhere.AROUND else asked ?: ChargerSelection.defaultWhere(trip.course, trip.speedKmh)
        val canLookAhead = where == ChargerWhere.AHEAD && (trip.course != null || trip.destination != null)
        val radiusKm = when {
            args.has("radius_km") -> args.optInt("radius_km", CHARGER_RADIUS_KM).coerceIn(1, MAX_CHARGER_RADIUS_KM)
            canLookAhead -> ChargerSelection.aheadRadiusKm(trip.speedKmh)
            else -> CHARGER_RADIUS_KM
        }
        return where to radiusKm
    }

    private fun chargersJson(
        found: ChargerSearchClient.Found,
        choice: ChargerChoice,
        connector: ChargeConnector,
        radiusKm: Int,
        trip: TripContext,
    ): String {
        // Known from the answer, never from the name of the server: Overpass lists stations without
        // reporting the car's connectors, so both flags stay false and the model says so.
        val connectorKnown = choice.picks.any { it.summary != null }
        // A source that reports the station as a whole but not the car's connector: the status is the
        // station's, not the connector's.
        val stationScope = !connectorKnown && choice.picks.any { it.station.status != null }
        val where = if (choice.ahead == AheadOutcome.NO_COURSE || choice.ahead == AheadOutcome.NOT_ASKED) {
            ChargerWhere.AROUND
        } else ChargerWhere.AHEAD
        return JSONObject()
            .put("status_source", found.source.code)
            .put("connector", connector.label)
            .put("connector_known", connectorKnown)
            .put("status_known", connectorKnown || stationScope)
            .putOpt("status_scope", if (connectorKnown) "connector" else "station".takeIf { stationScope })
            .put("where", where.code)
            .putOpt("course", trip.course?.let(::compassOf))
            .put("radius_km", radiusKm)
            .put("chargers", JSONArray().apply { choice.picks.forEach { put(chargerJson(it, trip.rangeKm)) } })
            .put("note", chargersNote(choice, connector, radiusKm, stationScope))
            .toString()
    }

    private fun chargerJson(pick: ChargerPick, rangeKm: Double?): JSONObject {
        val s = pick.station
        val json = JSONObject()
            .put("name", s.name)
            .putOpt("address", s.address)
            .putOpt("operator", s.operator)
            .put("distance_km", round1(pick.distanceKm))
            .put("direction_from_car", compassOf(pick.bearingDeg))
            .putOpt("position", pick.position?.code)
            .putOpt("detour_km", pick.detourKm?.let { round1(it.coerceAtLeast(0.0)) })
            .put("lat", s.lat)
            .put("lon", s.lon)
            // With the car's connectors known, a null status means unknown: no station-wide fallback.
            .putOpt("status", (if (pick.summary != null) pick.summary.status else s.status)?.code)
        pick.summary?.let { c ->
            json.put("connectors_total", c.total)
                .put("connectors_free", c.free)
                .putOpt("connectors_unknown", c.unknown.takeIf { it > 0 })
                .putOpt("max_power_kw", c.maxPowerKw)
                .putOpt("price_per_kwh", c.minPricePerKwh)
                .putOpt("price_max_per_kwh", c.maxPricePerKwh?.takeIf { it != c.minPricePerKwh })
                .putOpt("currency", c.currency)
        }
        // The car's type is missing here (listed only because no station has it): say what it has.
        if (pick.summary == null && s.connectors != null) {
            json.put("connector_types", JSONArray(s.connectors.map { c ->
                ChargeConnector.entries.firstOrNull { it.matches(c.standard) }?.label ?: c.standard
            }.distinct()))
        }
        s.statusAtMs?.let { at ->
            val ageMin = ((nowMs() - at) / 60_000L).coerceAtLeast(0L)
            json.put("status_age_min", ageMin)
            if (ageMin > STALE_STATUS_MIN) json.put("status_stale", true)
        }
        // Road distance is longer than the straight line: the same fudge as range_to_destination.
        if (rangeKm != null && pick.distanceKm * ROAD_FACTOR > rangeKm) json.put("beyond_range", true)
        return json
    }

    private fun chargersNote(choice: ChargerChoice, connector: ChargeConnector, radiusKm: Int, stationScope: Boolean): String {
        if (choice.picks.isEmpty()) {
            return localized(
                "в радиусе $radiusKm км зарядок не найдено",
                "在 $radiusKm 公里范围内未找到充电站",
            )
        }
        val parts = mutableListOf<String>()
        when (choice.ahead) {
            AheadOutcome.NOTHING_AHEAD ->
                parts += localized(
                    "впереди по ходу движения станций не найдено, показаны ближайшие вокруг: скажи об этом",
                    "行驶方向前方未找到充电站，已显示附近最近的站点：请告知用户",
                )
            AheadOutcome.NO_COURSE ->
                parts += localized(
                    "показаны станции вокруг: направление движения неизвестно, машина стоит или проехала мало",
                    "已显示周边充电站：行驶方向未知，车辆静止或行驶距离太短",
                )
            AheadOutcome.DESTINATION ->
                parts += localized(
                    "станции по пути к точке маршрута, detour_km - лишний крюк по прямой",
                    "前往路线目的地方向的充电站，detour_km 是额外的直线绕行距离",
                )
            AheadOutcome.CORRIDOR, AheadOutcome.NOT_ASKED -> Unit
        }
        if (choice.connectorMissing) {
            parts += localized(
                "станций с разъёмом ${connector.label} в радиусе нет, показаны станции с другими " +
                    "разъёмами (connector_types): скажи об этом",
                "该范围内没有 ${connector.label} 接口的充电站，已显示其他接口的充电站（connector_types）：请告知用户",
            )
        }
        if (stationScope) {
            parts += localized(
                "занятость по станции целиком, про разъём машины неизвестно",
                "占用情况为整站数据，车辆接口的占用情况未知",
            )
        }
        if (choice.picks.any { (it.summary?.unknown ?: 0) > 0 }) {
            parts += localized(
                "по части разъёмов (connectors_unknown) нет данных о занятости: так и скажи, не называй их занятыми",
                "部分接口（connectors_unknown）没有占用数据：请如实说明，不要把它们说成已占用",
            )
        }
        parts += localized(
            "distance_km по прямой, по дороге дальше: говори «по прямой»",
            "distance_km 是直线距离，实际道路更远：请说「直线距离」",
        )
        parts += localized(
            "когда водитель выберет станцию, вызови navigate_to с её lat и lon",
            "驾驶员选定充电站后，用它的 lat 和 lon 调用 navigate_to",
        )
        return parts.joinToString("; ")
    }

    // --- where_am_i ---

    private suspend fun whereAmI(): String {
        val fix = gpsFixProvider()
            ?: return errorJson(
                "нет GPS-позиции машины, не могу определить, где мы",
                "没有车辆 GPS 定位，无法确定我们在哪",
            )
        val lat = fix.lat
        val lon = fix.lon
        val client = settlementSearchClient
            ?: return errorJson("поиск населённых пунктов недоступен", "附近居民点搜索服务不可用")
        Log.i(TAG, "where_am_i: request, fix age=${fix.ageMs / 1000}s live=${fix.live}")
        val searchStartMs = nowMs()
        val answer = runCatchingCancellable {
            client.search(lat, lon, SETTLEMENT_RADIUS_M, TOWN_RADIUS_M, currentVoiceLanguage())
        }.getOrNull()?.getOrElse {
            Log.w(TAG, "where_am_i: search failed: ${it.message}")
            null
        } ?: return errorJson("сервис карт недоступен, не могу определить, где мы", "地图服务不可用，无法确定我们在哪")
        val latencyMs = nowMs() - searchStartMs
        return when (answer) {
            is SettlementSearchClient.Surroundings.Nearby -> nearbyJson(fix, answer.settlements, latencyMs, client.lastEndpoint)
            is SettlementSearchClient.Surroundings.Address -> addressJson(fix, answer, latencyMs, client.lastEndpoint)
        }
    }

    /** where_am_i from Overpass: settlement centres around the car, nearest first. */
    private fun nearbyJson(
        fix: GpsFix,
        found: List<SettlementSearchClient.Settlement>,
        latencyMs: Long,
        endpoint: String?,
    ): String {
        val lat = fix.lat
        val lon = fix.lon
        fun km(s: SettlementSearchClient.Settlement) = PlaceGeometry.distanceMeters(lat, lon, s.lat, s.lon) / 1000.0
        // A lone farmstead is a poor answer to "где я" while any real settlement is around.
        val regular = found.filter { it.place != "isolated_dwelling" }
        val nearest = (regular.ifEmpty { found }).sortedBy { km(it) }.take(MAX_SETTLEMENTS)
        val town = found.filter { it.place == "city" || it.place == "town" }.minByOrNull { km(it) }
        // No place names in this log: user logs land in public GitHub issues and a name+distance
        // pair would localize the car. Counts, the rounded nearest distance, fix age/origin,
        // latency and the answering endpoint are enough to diagnose a "wrong answer" report.
        val nearestKm = nearest.firstOrNull()?.let { round1(km(it)) }?.toString() ?: "-"
        Log.i(TAG, "where_am_i: found=${found.size} nearest_km=$nearestKm town=${town != null} " +
            "fix_age=${fix.ageMs / 1000}s live=${fix.live} latency=${latencyMs}ms endpoint=${endpoint ?: "-"}")
        val json = JSONObject().put("fix_age_min", fix.ageMs / 60_000L)
        staleFixNote(fix)?.let { json.put("fix_note", it) }
        if (nearest.isEmpty()) {
            return json.put("settlements", JSONArray())
                .put("note", localized(
                    "рядом населённых пунктов в OpenStreetMap не найдено; не называй место наугад",
                    "OpenStreetMap 附近没有找到居民点；不要猜测地点名称",
                ))
                .toString()
        }
        json.put("settlements", JSONArray().apply {
            nearest.forEach { put(settlementJson(lat, lon, it)) }
        })
        if (town != null) json.put("nearest_town", settlementJson(lat, lon, town))
        return json.put("note", localized(
            "distance_km - по прямой до центра населённого пункта, direction_from_car - " +
                "в какой стороне он от машины. Границ в данных нет: даже при малом расстоянии не говори, что машина " +
                "в нём, говори «примерно N км от X, X к северу от нас». Называй только эти места",
            "distance_km 是到居民点中心的直线距离，direction_from_car 是该居民点相对车辆的方位。" +
                "数据里没有边界：即使距离很近也不要说车辆就在该居民点内，要说「距离 X 大约 N 公里，X 在我们哪边」。" +
                "只说出这些地点",
        )).toString()
    }

    /** where_am_i when only Nominatim answered: the address of the point itself, no centres, so
     *  no distance or direction. The same no-place-names rule for the log line as above. */
    private fun addressJson(
        fix: GpsFix,
        address: SettlementSearchClient.Surroundings.Address,
        latencyMs: Long,
        endpoint: String?,
    ): String {
        Log.i(TAG, "where_am_i: address settlement=${address.settlement != null} street=${address.road != null} " +
            "fix_age=${fix.ageMs / 1000}s live=${fix.live} latency=${latencyMs}ms endpoint=${endpoint ?: "-"}")
        val json = JSONObject().put("fix_age_min", fix.ageMs / 60_000L)
        staleFixNote(fix)?.let { json.put("fix_note", it) }
        address.settlement?.let { name ->
            json.put("settlements", JSONArray().put(JSONObject().put("name", name)
                .putOpt("type", address.place?.let { settlementType(it) })))
        }
        JSONObject()
            .putOpt("street", address.road)
            .putOpt("district", address.district)
            .putOpt("region", address.region)
            .putOpt("country", address.country)
            .takeIf { it.length() > 0 }
            ?.let { json.put("address", it) }
        return json.put("note", localized(
            "в этом ответе нет расстояний: это адрес точки машины по OpenStreetMap. " +
                "settlements - населённый пункт из адреса, машина в нём или рядом с ним; address - улица, район, " +
                "область, страна. Говори «мы в X или рядом, улица Y». Называй только эти места",
            "这个回答里没有距离：这是 OpenStreetMap 给出的车辆位置地址。" +
                "settlements 是地址中的居民点，车辆在该居民点内或附近；address 包括街道、区、省、国家。" +
                "要说「我们在 X 或附近，Y 街」。只说出这些地点",
        )).toString()
    }

    /** Null for a fresh fix. A stale fix always gets a hedge, live or seed: the 8 m GPS filter
     *  explains why a live fix stops updating while genuinely parked, but the car's current
     *  speed proves nothing about whether it moved after the signal was lost - so the hedge
     *  cannot be made conditional on it. A start-time seed may predate the drive. */
    private fun staleFixNote(fix: GpsFix): String? {
        if (fix.ageMs <= FRESH_FIX_MS) return null
        val min = fix.ageMs / 60_000L
        return if (fix.live) {
            localized(
                "GPS-позиция не обновлялась $min мин: машина могла стоять, либо сигнал пропал - " +
                    "всегда говори «по последним данным»",
                "GPS 定位已有 $min 分钟没有更新：车辆可能停着，也可能信号中断——请始终说「根据最后的数据」",
            )
        } else {
            localized(
                "свежего GPS-сигнала после запуска не было, позиция сохранена $min мин назад - говори " +
                    "«по последним данным»",
                "启动后没有新的 GPS 信号，定位是 $min 分钟前保存的——请说「根据最后的数据」",
            )
        }
    }

    private fun settlementType(place: String): String =
        (if (isZh()) SETTLEMENT_TYPES_ZH else SETTLEMENT_TYPES)[place] ?: place

    private fun settlementJson(lat: Double, lon: Double, s: SettlementSearchClient.Settlement): JSONObject =
        JSONObject()
            .put("name", s.name)
            .put("type", settlementType(s.place))
            .put("distance_km", round1(PlaceGeometry.distanceMeters(lat, lon, s.lat, s.lon) / 1000.0))
            .put("direction_from_car", compassRu(lat, lon, s.lat, s.lon))

    /** Eight-point compass direction from the car to the point, in Russian. */
    private fun compassRu(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): String {
        val phi1 = Math.toRadians(fromLat)
        val phi2 = Math.toRadians(toLat)
        val dLon = Math.toRadians(toLon - fromLon)
        val y = Math.sin(dLon) * Math.cos(phi2)
        val x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLon)
        val bearing = (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
        return compassOf(bearing)
    }

    /** Eight-point compass name of a bearing in degrees from north, in Russian or Chinese. */
    private fun compassOf(bearing: Double): String {
        val idx = ((bearing + 22.5) / 45.0).toInt() % 8
        return (if (isZh()) COMPASS_ZH else COMPASS_RU)[idx]
    }

    // Same saved-place-then-geocode lookup as navigateTo, plus a straight-line distance
    // (with a road-factor fudge) against the current range estimate.
    @Suppress("LongMethod") // localized range verdict and hybrid branch
    private suspend fun rangeToDestination(args: JSONObject): String {
        val destination = args.optString("destination").trim()
        if (destination.isEmpty()) return badArgsError()
        val gps = locationProvider()
            ?: return errorJson("нет GPS-позиции машины", "没有车辆 GPS 定位")
        val place = runCatchingCancellable { placeRepository.getAllSnapshot() }
            .getOrNull()?.firstOrNull { it.name.equals(destination, ignoreCase = true) }
        val target = if (place != null) Triple(place.lat, place.lon, place.name)
            else runCatchingCancellable { weatherClient.geocode(destination, currentVoiceLanguage()) }
                .getOrNull()?.getOrNull()?.let { Triple(it.lat, it.lon, it.name) }
                ?: return errorJson("не нашёл такую точку, уточни название", "未找到该地点，请确认名称")
        val straightKm = PlaceGeometry.distanceMeters(
            gps.first, gps.second, target.first, target.second) / 1000.0
        val distanceKm = (straightKm * ROAD_FACTOR).roundToInt()
        val d = gate.vehicleSnapshot()
            ?: return errorJson("нет данных с машины (нет связи или машина спит)", "没有车辆数据（无连接或车辆休眠）")
        if (isHybrid()) {
            val hybridRange = hybridDashboardRange(d)
                ?: return errorJson("нет данных о запасе хода с приборной панели", "仪表盘没有续航数据")
            val json = JSONObject()
                .put("destination", target.third)
                .put("distance_km", distanceKm)
            hybridRange.evKm?.let { json.put("ev_range_km", it) }
            hybridRange.fuelKm?.let { json.put("fuel_range_km", it) }
            val total = hybridRange.totalKm
            if (total != null) {
                json.put("range_km", total)
                    .put("enough", total >= distanceKm)
                    .put("reserve_km", total - distanceKm)
                    .put("note", localized(
                        "расстояние по прямой с дорожным коэффициентом 1.25, оценка примерная",
                        "直线距离乘以道路系数 1.25，仅为估算",
                    ))
            } else {
                json.put("note", localized(
                    "данные о запасе хода неполные, общий запас оценить нельзя",
                    "续航数据不完整，无法估算综合续航",
                ))
            }
            return json.toString()
        }
        val range = runCatchingCancellable {
            rangeCalculator.estimate(d.soc, d.totalElecConsumption, d.avgBatTemp, d.exteriorTemp)
        }.getOrNull()?.roundToInt()
            ?: return errorJson(
                "не хватает данных для оценки запаса хода (нужен пробег с учётом расхода)",
                "估算续航所需数据不足（需要含能耗的行驶里程）",
            )
        return JSONObject()
            .put("destination", target.third)
            .put("distance_km", distanceKm)
            .put("range_km", range)
            .put("enough", range >= distanceKm)
            .put("reserve_km", range - distanceKm)
            .put("note", localized(
                "расстояние по прямой с дорожным коэффициентом 1.25, оценка примерная",
                "直线距离乘以道路系数 1.25，仅为估算",
            ))
            .toString()
    }

    /**
     * «导航还有多久»: the guidance the navigator reports.
     *
     * The hub is the ONLY source left. The two direct reads this tool used to merge — the
     * navigator's notification and its window (via [com.dika.app.navdata.NavigatorRegistry]
     * view ids) — parsed a foreign navigator and are gone; the hub keeps their shape, so an AMap
     * reader writing [NavGuidanceHub] revives this tool with no change here. Until
     * [NavPackages.GUIDANCE_SOURCES] names a package the hub has no writer, so the honest answer
     * is the error below rather than an invented route.
     */
    private suspend fun routeInfo(): String {
        val hub = NavGuidanceHub.snapshot(nowMs())
        if (!hub.active)
            return errorJson(
                "Навигатор не ведёт маршрут, или данных нет: свежих данных ведения (hub) нет",
                "导航未处于导航状态，或没有数据：缺少最新的导航数据（hub）",
            )
        return JSONObject().apply {
            NavManeuverCodes.gaodePhrase(hub.maneuverGaode)?.let { put("maneuver", it) }
            if (hub.distanceMeters > 0) put("maneuver_distance", formatMeters(hub.distanceMeters))
            if (hub.road.isNotEmpty()) put("street", hub.road)
            if (hub.speedLimit > 0) put("speed_limit", hub.speedLimit.toString())
            if (hub.totalDistMeters > 0) put("remaining_distance", formatMeters(hub.totalDistMeters))
            if (hub.etaSeconds > 0) put("remaining_time", formatEtaSeconds(hub.etaSeconds))
            put("hub_age_sec", (nowMs() - hub.lastUpdateMs) / 1000L)
            // Capture SOC, range, and detailed estimate for energy projection.
            // A DM-i hybrid reports dashboard EV + fuel ranges directly; SOC x capacity would
            // fabricate an EV-only soc_at_arrival_percent.
            val routeEst: RangeEstimate? = gate.vehicleSnapshot()?.let { d ->
                putRouteRange(this, d)
            }
            val remainingRouteKm: Double? =
                if (hub.totalDistMeters > 0) hub.totalDistMeters / 1000.0 else null
            // Guard capacityKwh > 0 so the division for soc_at_arrival never produces NaN.
            if (routeEst != null && routeEst.capacityKwh > 0 && routeEst.avgKwhPer100 > 0
                && remainingRouteKm != null && remainingRouteKm > 0) {
                val needed = remainingRouteKm * routeEst.avgKwhPer100 / 100.0
                val socAtArrival = (routeEst.remainingKwh - needed) / routeEst.capacityKwh * 100.0
                put("energy_estimate", org.json.JSONObject().apply {
                    put("remaining_km", (remainingRouteKm * 10).roundToInt() / 10.0)
                    put("avg_consumption_kwh_100km", (routeEst.avgKwhPer100 * 10).roundToInt() / 10.0)
                    put("energy_needed_kwh", (needed * 10).roundToInt() / 10.0)
                    put("battery_now_kwh", (routeEst.remainingKwh * 10).roundToInt() / 10.0)
                    put("soc_at_arrival_percent", socAtArrival.roundToInt().coerceIn(0, 100))
                    put("enough", routeEst.remainingKwh >= needed)
                    if (socAtArrival < 10.0) put("warning", localized(
                        "на финише останется меньше 10 процентов батареи, предупреди водителя",
                        "到达终点时电量将低于 10%，请提醒驾驶员",
                    ))
                    put("note", localized(
                        "расход средний по данным приложения, оценка примерная",
                        "能耗为应用数据的平均值，仅为估算",
                    ))
                })
            }
            put("age_min", (nowMs() - hub.lastUpdateMs) / 60_000L)
            put("note", localized(
                "данные из накопленного ведения (hub_age_sec = их возраст)",
                "数据来自累积的导航信息（hub_age_sec 为其时长）",
            ))
        }.toString()
    }

    private suspend fun putRouteRange(json: JSONObject, d: DiParsData): RangeEstimate? {
        json.put("soc", d.soc)
        if (isHybrid()) {
            hybridDashboardRange(d)?.let { hr ->
                hr.evKm?.let { json.put("ev_range_km", it) }
                hr.fuelKm?.let { json.put("fuel_range_km", it) }
                hr.totalKm?.let { json.put("range_km", it) }
            }
            return null
        }
        val est = runCatchingCancellable {
            rangeCalculator.estimateDetailed(d.soc, d.totalElecConsumption, d.avgBatTemp, d.exteriorTemp)
        }.getOrNull()
        est?.let { json.put("range_km", it.rangeKm.roundToInt()) }
        return est
    }

    private fun formatMeters(meters: Int): String {
        val zh = isZh()
        return if (meters >= 1000) {
            String.format(java.util.Locale.US, "%.1f ", meters / 1000.0) + (if (zh) "公里" else "км")
        } else {
            "$meters " + (if (zh) "米" else "м")
        }
    }

    // Strict full-string match: "124 км", "1,5 км", "800 м", "1 234 км" (thousands
    // separators: space or NBSP). Signs, latin units or extra text -> null.
    private fun parseDistanceKm(text: String?): Double? {
        if (text == null) return null
        val m = Regex("""^\s*(\d{1,3}(?:[  ]\d{3})+|\d+)(?:[.,](\d+))?\s*(км|м|公里|米)\.?\s*$""")
            .find(text) ?: return null
        val intPart = m.groupValues[1].replace(" ", "").replace(" ", "")
        val frac = m.groupValues[2]
        val v = (intPart + if (frac.isNotEmpty()) ".$frac" else "").toDoubleOrNull() ?: return null
        return if (m.groupValues[3] in setOf("м", "米")) v / 1000.0 else v
    }

    private fun formatEtaSeconds(seconds: Int): String {
        val min = seconds / 60
        val zh = isZh()
        return if (min >= 60) {
            if (zh) "${min / 60} 小时 ${min % 60} 分钟"
            else String.format(java.util.Locale.US, "%d ч %02d мин", min / 60, min % 60)
        } else {
            "$min " + (if (zh) "分钟" else "мин")
        }
    }

    private suspend fun headunitControl(args: JSONObject): String =
        when (val action = args.optString("action").trim().lowercase(Locale.ROOT)) {
            "home", "go_home" -> dispatchPlain("go_home", localized("Домой", "回家"))
            "back", "go_back" -> dispatchPlain("go_back", localized("Назад", "返回"))
            "sentry" -> setSentry(args)
            "hotspot" -> setHotspot(args)
            "screen" -> setScreen(args)
            "cluster_projection" -> setClusterProjection(args)
            "set_theme" -> setTheme(args)
            "" -> errorJson("не указано действие headunit_control", "未指定 headunit_control 的动作")
            else -> JSONObject().put("error", localized(
                "неизвестное действие headunit_control: $action",
                "未知的 headunit_control 动作：$action",
            )).toString()
        }

    private fun setTheme(args: JSONObject): String {
        val controller = themeController
            ?: return errorJson("управление темой недоступно", "主题控制不可用")
        val raw = args.optString("theme").trim().lowercase(Locale.ROOT)
        val parsed = when (raw) {
            ThemeMode.AUTO.key -> ThemeMode.AUTO
            ThemeMode.DARK.key -> ThemeMode.DARK
            ThemeMode.LIGHT.key -> ThemeMode.LIGHT
            else -> return JSONObject()
                .put("error", localized(
                    "неизвестная тема: ${raw.ifEmpty { "не указана" }} (допустимо: auto, dark, light)",
                    "未知主题：${raw.ifEmpty { "未指定" }}（可选：auto、dark、light）",
                ))
                .toString()
        }
        controller.setMode(parsed)
        return JSONObject().put("ok", true).put("theme", parsed.key).toString()
    }

    /** A payload-free action kind (go_home, go_back) run once. */
    private suspend fun dispatchPlain(kind: String, displayName: String): String {
        val result = actionDispatcher.dispatch(
            ActionDef(command = "", displayName = displayName, kind = kind), data = null)
        return if (result.success) """{"ok":true}"""
        else JSONObject().put("error", result.reason ?: localized("не получилось", "失败")).toString()
    }

    private suspend fun playMusic(args: JSONObject): String {
        val query = args.optString("query").trim()
        val mode = args.optString("mode").takeIf { it == "search" } ?: "play"
        val payload = if (query.isEmpty()) JSONObject().put("mode", "mybeat")
            else JSONObject().put("mode", mode).put("query", query)
        val zh = currentVoiceLanguage() == VoiceLanguage.ZH
        val result = actionDispatcher.dispatch(
            ActionDef(command = "", displayName = if (zh) "音乐" else "Музыка", kind = "yandex_music",
                payload = payload.toString()), data = null)
        return if (result.success) JSONObject().put("ok", true)
            .put("playing", if (query.isEmpty()) {
                if (zh) "音乐应用" else "Моя волна"
            } else query).toString()
        else JSONObject().put("error",
            result.reason ?: if (zh) "没能播放音乐" else "не получилось включить музыку").toString()
    }

    private suspend fun youtubeTool(args: JSONObject): String {
        val query = args.optString("query").trim()
        if (query.isEmpty()) return badArgsError()
        val mode = args.optString("mode").takeIf { it == "search" } ?: "play"
        val result = actionDispatcher.dispatch(
            ActionDef(command = "", displayName = "YouTube", kind = "youtube",
                payload = JSONObject().put("mode", mode).put("query", query).toString()), data = null)
        return if (result.success) JSONObject().put("ok", true).put(
            if (mode == "play") "playing" else "searching", query).toString()
        else JSONObject().put("error",
            result.reason ?: localized("не получилось открыть YouTube", "无法打开 YouTube")).toString()
    }

    /** Resolve a human app name to (label, packageName) via aliases + launcher labels. */
    private suspend fun resolveLauncherApp(name: String): Built<Pair<String, String>> {
        val apps = runCatchingCancellable { launcherAppsProvider() }.getOrNull()
            ?: return Built.Error(localized("список приложений недоступен", "无法获取应用列表"))
        val needle = name.lowercase()
        // Alias hit: resolve to the first candidate package present in the launcher list, so an
        // alias never launches an app this car does not have; miss falls through to label match.
        val candidates = if (needle == NAVIGATOR_ALIAS || needle == NAVIGATOR_ALIAS_ZH) {
            chosenNavigatorPackages()
        } else {
            APP_ALIASES[needle]
        }
        val aliasMatch = candidates?.firstNotNullOfOrNull { pkg ->
            apps.firstOrNull { it.second == pkg }
        }
        if (aliasMatch != null) return Built.Value(aliasMatch)
        val exact = apps.filter { it.first.lowercase() == needle }
        val matches = exact.ifEmpty { apps.filter { it.first.lowercase().contains(needle) } }
        return when {
            matches.isEmpty() -> Built.Error(localized("приложение не найдено: $name", "未找到应用：$name"))
            matches.size > 1 -> {
                val names = matches.take(5).joinToString(", ") { it.first }
                Built.Error(localized(
                    "несколько совпадений: $names. Уточни название",
                    "有多个匹配：$names。请说明具体名称",
                ))
            }
            else -> Built.Value(matches.single())
        }
    }

    /** "навигатор" = the AMap family, BYD's own map first; see [RouteNavigatorUris.launchPackages]. */
    internal fun chosenNavigatorPackages(): List<String> = RouteNavigatorUris.launchPackages()

    private suspend fun launchAppTool(args: JSONObject): String {
        val name = args.optString("name").trim()
        if (name.isEmpty()) return errorJson("не указано название приложения", "未指定应用名称")
        val (label, pkg) = when (val r = resolveLauncherApp(name)) {
            is Built.Error -> return JSONObject().put("error", r.message).toString()
            is Built.Value -> r.value
        }
        val result = actionDispatcher.dispatch(
            ActionDef(command = "", displayName = localized("Запуск $label", "启动 $label"), kind = "app_launch",
                payload = JSONObject().put("packageName", pkg).toString()), data = null)
        return if (result.success) JSONObject().put("ok", true).put("app", label).toString()
        else JSONObject().put("error",
            result.reason ?: localized("не получилось запустить $label", "无法启动 $label")).toString()
    }

    private suspend fun closeAppTool(args: JSONObject): String {
        val name = args.optString("name").trim()
        if (name.isEmpty()) return errorJson("не указано название приложения", "未指定应用名称")
        val (label, pkg) = when (val r = resolveLauncherApp(name)) {
            is Built.Error -> return JSONObject().put("error", r.message).toString()
            is Built.Value -> r.value
        }
        val result = actionDispatcher.dispatch(
            ActionDef(command = "", displayName = localized("Закрыть $label", "关闭 $label"), kind = "app_close",
                payload = JSONObject().put("packageName", pkg).put("appLabel", label).toString()), data = null)
        return if (result.success) JSONObject().put("ok", true).put("app", label).toString()
        else JSONObject().put("error",
            result.reason ?: localized("не получилось закрыть $label", "关闭 $label 失败")).toString()
    }

    // --- cluster projection ---

    // Drive the projection through the SAME ActionDispatcher path as a "cluster_projection"
    // automation action. The dispatcher already applies the mode and polls it back, so the
    // verdict in DispatchResult is the honest one and the voice turn waits for exactly one
    // poll (5 s budget) instead of a second 15 s poll of its own.
    private suspend fun setClusterProjection(args: JSONObject): String {
        if (!args.has("on")) return errorJson("не указано, включить или выключить проекцию", "未指定打开还是关闭投屏")
        val on = args.optBoolean("on")
        val want = if (on) ClusterMode.FULLSCREEN else ClusterMode.OFF
        // Treat an unreadable state as OFF: for on=true we then still actuate (worst case a
        // no-op inside the manager's mutex), never lie that the projection is already up.
        val before = runCatchingCancellable { clusterVoiceControl.projectionMode() }
            .getOrDefault(ClusterMode.OFF)
        val label = runCatchingCancellable { clusterVoiceControl.projectedAppLabel() }
            .getOrNull() ?: localized("Навигатор", "导航")
        if (before == want) return JSONObject().put("ok", true)
            .put("note", if (on) localized("$label уже на приборке", "$label 已在仪表盘上")
                else localized("проекции уже нет на приборке", "仪表盘上已无投屏"))
            .toString()
        val result = actionDispatcher.dispatch(
            ActionDef(command = "cluster_projection", displayName = localized("Вывод на приборку", "投屏到仪表盘"),
                kind = "cluster_projection", payload = if (on) "1" else "0"), data = null)
        return when {
            result.success -> JSONObject().put("ok", true).put("app", label).toString()
            // The daemon restart is a "try again in a minute", not a failed command.
            on && result.daemonRestarting -> JSONObject().put("ok", false)
                .put("note", localized(
                    "служебный процесс перезапускается, попробуй ещё раз через минуту",
                    "服务进程正在重启，请一分钟后再试",
                )).toString()
            on -> JSONObject().put("error", localized(
                "проекция не включилась. Попробуй повторить команду через несколько секунд",
                "投屏未开启。请几秒后重试该命令",
            )).toString()
            else -> JSONObject().put("error",
                localized("не получилось убрать проекцию с приборки", "无法从仪表盘移除投屏")).toString()
        }
    }

    // Immediate sentry toggle: routes through the SAME ActionDispatcher path as a "sentry"
    // automation action (dispatchSentry -> helper.putGlobalSetting), so the write is honest —
    // DispatchResult carries the real success/failure, unlike a fire-and-forget projection.
    private suspend fun setSentry(args: JSONObject): String {
        val on = requireBoolArg(args, "on")
            ?: return errorJson("не указано, включить или выключить охрану", "未指定开启还是关闭哨兵模式")
        val action = ActionDef(command = "sentry",
            displayName = if (on) localized("Включить охрану", "开启哨兵模式")
            else localized("Выключить охрану", "关闭哨兵模式"),
            kind = "sentry", payload = if (on) "1" else "0")
        if (ActionDispatcher.isDangerousAction(action)) {
            return confirmDangerous(action, action.displayName)
        }
        val result = actionDispatcher.dispatch(action, data = null)
        return dispatchJson(result)
    }

    // Immediate Wi-Fi hotspot toggle: same ActionDispatcher path as a "hotspot" automation
    // action, so the reported result is the real one.
    private suspend fun setHotspot(args: JSONObject): String {
        val on = requireBoolArg(args, "on")
            ?: return errorJson("не указано, включить или выключить точку доступа", "未指定开启还是关闭热点")
        val action = ActionDef(command = "hotspot",
            displayName = if (on) localized("Включить точку доступа", "开启热点")
            else localized("Выключить точку доступа", "关闭热点"),
            kind = "hotspot", payload = if (on) "1" else "0")
        val result = actionDispatcher.dispatch(action, data = null)
        return dispatchJson(result)
    }

    // Immediate screen backlight off/on (#275): same ActionDispatcher path as a "screen"
    // automation action, so the reported result is the real one. Turning the screen off while
    // moving or at unknown speed fails closed using a fresh daemon speed read.
    private suspend fun setScreen(args: JSONObject): String {
        val on = requireBoolArg(args, "on")
            ?: return errorJson("не указано, включить или выключить экран", "未指定打开还是关闭屏幕")
        if (!on) {
            val lang = currentVoiceLanguage()
            val speed = runCatchingCancellable { actionDispatcher.readFreshSpeed() }
                .getOrNull()?.takeIf { it >= 0 }
                ?: return JSONObject()
                    .put("ok", false)
                    .put("error", VoiceOverlayText.screenOffSpeedUnknown(lang))
                    .put("code", "speed_unknown")
                    .toString()
            if (speed > 0) {
                return JSONObject()
                    .put("ok", false)
                    .put("error", VoiceOverlayText.screenOffMovingBlocked(lang))
                    .put("code", "moving_blocked")
                    .toString()
            }
        }
        val action = ActionDef(command = "screen",
            displayName = if (on) localized("Включить экран", "打开屏幕")
            else localized("Выключить экран", "关闭屏幕"),
            kind = "screen", payload = if (on) "1" else "0")
        val result = actionDispatcher.dispatch(action, data = null)
        return dispatchJson(result)
    }

    // Accepts a JSON boolean or the strings "true"/"false" (some LLMs emit stringified
    // booleans); anything else (missing key, null, number) is treated as unspecified so a
    // malformed call can never silently disable a rule.
    private fun requireBoolArg(args: JSONObject, key: String): Boolean? {
        if (!args.has(key) || args.isNull(key)) return null
        return when (val raw = args.get(key)) {
            is Boolean -> raw
            is String -> when (raw.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }
    }

    // --- split_screen ---

    private suspend fun splitScreen(args: JSONObject): String {
        if (!splitPrefs.isFeatureEnabled()) {
            return errorJson("разделение экрана выключено в настройках", "分屏功能已在设置中关闭")
        }
        val mgr = splitMgr
            ?: return errorJson("разделение экрана недоступно", "分屏功能不可用")
        return when (val action = args.optString("action").trim()) {
            "start" -> {
                val narrowName = args.optString("narrow_app").trim().takeIf { it.isNotEmpty() }
                val wideName = args.optString("wide_app").trim().takeIf { it.isNotEmpty() }
                when {
                    narrowName == null && wideName == null -> {
                        // No apps specified — restore the last saved pair.
                        val result = mgr.startLastPair()
                            ?: return errorJson(
                                "нет сохранённой пары приложений для восстановления",
                                "没有可恢复的已保存应用组合",
                            )
                        splitStartResultJson(result)
                    }
                    narrowName != null && wideName != null -> {
                        val (_, narrowPkg) = when (val r = resolveLauncherApp(narrowName)) {
                            is Built.Error -> return JSONObject().put("error", r.message).toString()
                            is Built.Value -> r.value
                        }
                        val (_, widePkg) = when (val r = resolveLauncherApp(wideName)) {
                            is Built.Error -> return JSONObject().put("error", r.message).toString()
                            is Built.Value -> r.value
                        }
                        if (narrowPkg == widePkg) {
                            return errorJson("оба приложения одинаковые, выбери разные", "两个应用相同，请选择不同的应用")
                        }
                        val side = parseSplitSide(args.optString("side"))
                        splitStartResultJson(mgr.start(SplitPair(narrowPkg, widePkg, side)))
                    }
                    else -> errorJson(
                        "укажи оба приложения (narrow_app и wide_app) или ни одного",
                        "请同时指定两个应用（narrow_app 和 wide_app）或都不指定",
                    )
                }
            }
            "mirror" -> {
                if (mgr.state.value is SplitSessionState.Idle) {
                    return errorJson("сплит не запущен", "分屏未启动")
                }
                // mirror() is a silent no-op in half a dozen states (pane on the cluster,
                // move in progress): report the reason instead of an empty "готово".
                mgr.mirror()?.let { return JSONObject().put("error", it).toString() }
                OK
            }
            "swap" -> {
                if (mgr.state.value is SplitSessionState.Idle) {
                    return errorJson("сплит не запущен", "分屏未启动")
                }
                mgr.swapApps()
                OK
            }
            "change" -> {
                val active = mgr.state.value as? SplitSessionState.Active
                    ?: return errorJson("сплит не запущен", "分屏未启动")
                val sideStr = args.optString("side").trim()
                if (sideStr.isEmpty()) {
                    return errorJson(
                        "не указана сторона (поле side: left или right)",
                        "未指定方向（字段 side：left 或 right）",
                    )
                }
                val appName = args.optString("app").trim()
                if (appName.isEmpty()) {
                    return errorJson("не указано приложение (поле app)", "未指定应用（字段 app）")
                }
                val (_, newPkg) = when (val r = resolveLauncherApp(appName)) {
                    is Built.Error -> return JSONObject().put("error", r.message).toString()
                    is Built.Value -> r.value
                }
                val sideEnum = parseSplitSide(sideStr)
                // Determine which Pane corresponds to the requested screen side.
                val pane = if (sideEnum == active.pair.narrowSide) Pane.NARROW else Pane.WIDE
                // Reject if the replacement would make both panes show the same app.
                val otherPkg = if (pane == Pane.NARROW) active.pair.widePkg else active.pair.narrowPkg
                if (newPkg == otherPkg) {
                    return errorJson("оба приложения одинаковые, выбери разные", "两个应用相同，请选择不同的应用")
                }
                splitStartResultJson(mgr.changeApp(pane, newPkg))
            }
            "exit" -> {
                if (mgr.state.value is SplitSessionState.Idle) {
                    return errorJson("сплит не запущен", "分屏未启动")
                }
                mgr.exit()
                OK
            }
            else -> JSONObject().put("error", localized(
                "неизвестное действие split_screen: $action",
                "未知的 split_screen 动作：$action",
            )).toString()
        }
    }

    /** Converts a side string ("left" / anything else → right) to [SplitSide]. */
    private fun parseSplitSide(s: String): SplitSide =
        if (s.trim().lowercase() == "left") SplitSide.LEFT else SplitSide.RIGHT

    /** Maps [SplitStartResult] to a terse tool-result JSON string. */
    private fun splitStartResultJson(result: SplitStartResult): String = when (result) {
        SplitStartResult.OK -> OK
        // #139: a reboot never enables freeform on firmwares that ignore the flag.
        SplitStartResult.FREEFORM_UNAVAILABLE ->
            if (splitMgr?.freeformUnsupported() == true) {
                errorJson("разделение экрана недоступно на прошивке этой машины", "该车机固件不支持分屏")
            } else {
                errorJson("разделение экрана будет доступно после перезагрузки машины", "重启车机后即可使用分屏")
            }
        SplitStartResult.LAUNCH_FAILED ->
            errorJson("не удалось запустить приложение", "无法启动应用")
        SplitStartResult.DISABLED ->
            errorJson("разделение экрана выключено в настройках", "分屏功能已在设置中关闭")
    }

    private suspend fun setAutomationEnabled(args: JSONObject): String {
        val name = args.optString("name").trim()
        if (name.isEmpty()) return errorJson("не указано имя", "未指定名称")
        val enabled = requireBoolArg(args, "enabled")
            ?: return errorJson("не указано значение enabled", "未指定 enabled 的值")
        val matches = runCatchingCancellable { ruleDao.getAllList() }
            .getOrElse { return errorJson("не удалось изменить автоматизацию", "无法修改自动化") }
            .filter { it.name.trim().equals(name, ignoreCase = true) }
        return when {
            matches.isEmpty() -> JSONObject().put("error", localized(
                "автоматизация не найдена: $name",
                "未找到自动化：$name",
            )).toString()
            matches.size > 1 -> JSONObject().put("error", localized(
                "несколько автоматизаций с именем $name, переименуйте",
                "存在多个名为 $name 的自动化，请重命名",
            )).toString()
            else -> {
                runCatchingCancellable { ruleDao.setEnabled(matches.first().id, enabled) }
                    .getOrElse { return errorJson("не удалось изменить автоматизацию", "无法修改自动化") }
                JSONObject().put("ok", true).put("name", name).put("enabled", enabled).toString()
            }
        }
    }

    // --- create_automation ---

    /** Lazy reference payload for create_automation so every regular turn avoids shipping
     *  the 49-param trigger catalog, enum code table, and command id list. */
    private fun automationBuilderGuide(): String {
        val triggers = JSONArray().apply {
            TRIGGER_PARAMS.forEach { p ->
                put(JSONObject().put("param", p.param).apply {
                    runCatching { context.getString(p.nameRes) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }?.let { put("label", it) }
                    p.unitRes?.let { res ->
                        runCatching { context.getString(res) }.getOrNull()
                            ?.takeIf { it.isNotBlank() }?.let { put("unit", it) }
                    }
                })
            }
        }
        val zh = isZh()
        val actionKinds = if (zh) AUTOMATION_ACTION_KINDS.filterNot { it == "youtube" } else AUTOMATION_ACTION_KINDS
        val fields = if (zh) {
            "param: command_id(+value)；delay: ms(0..86400000)；media_volume: op；" +
                "notification: title+text；call: phone；navigate: lat+lon+go；url: url；yandex_music: mode；" +
                "sentry/hotspot/screen/cluster_projection: on；app_launch/app_close: app；" +
                "media_key: key(play|pause)；speak: text；agent_query: prompt；split_screen: narrow_app+wide_app+side"
        } else {
            "param: command_id(+value); delay: ms(0..86400000); media_volume: op; " +
                "notification: title+text; call: phone; navigate: lat+lon+go; url: url; yandex_music: mode; " +
                "youtube: query+mode; sentry/hotspot/screen/cluster_projection: on; app_launch/app_close: app; " +
                "media_key: key(play|pause); speak: text; agent_query: prompt; split_screen: narrow_app+wide_app+side"
        }
        val notes = if (zh) {
            "time_range: value=\"HH:MM-HH:MM\", weekdays=[1..7]；time_of_day: dawn/day/dusk/night；" +
                "place_enter/place_exit: place_name；voice: phrase；button_press: button(1..4)"
        } else {
            "time_range: value=\"HH:MM-HH:MM\", weekdays=[1..7]; time_of_day: dawn/day/dusk/night; " +
                "place_enter/place_exit: place_name; voice: phrase; button_press: button(1..4)"
        }
        val actions = JSONObject()
            .put("kinds", JSONArray(actionKinds))
            .put("command_ids", JSONArray(AgentCommandCatalog.ALL.map { it.id }))
            .put("fields", fields)
        return JSONObject()
            .put("trigger_kinds", JSONArray(AUTOMATION_TRIGGER_KINDS))
            .put("triggers", triggers)
            .put("operators", JSONArray(OPERATORS))
            .put("actions", actions)
            .put("enum_values", enumValueGuide())
            .put("notes", notes)
            .toString()
    }

    /** Result of parsing one trigger/action draft: either a built value, or a fixed Russian error. */
    private sealed class Built<out T> {
        data class Value<T>(val value: T) : Built<T>()
        data class Error(val message: String) : Built<Nothing>()
    }

    private suspend fun createAutomation(args: JSONObject): String {
        val name = args.optString("name").trim()
        if (name.isEmpty()) return errorJson("не указано имя", "未指定名称")
        val triggerArg = args.optJSONObject("trigger")
            ?: return errorJson("не указан триггер", "未指定触发器")
        val actionsArg = args.optJSONArray("actions")
        if (actionsArg == null || actionsArg.length() == 0) return errorJson("не указаны действия", "未指定动作")

        val existing = runCatchingCancellable { ruleDao.getAllList() }
            .getOrElse { return errorJson("не удалось создать автоматизацию", "无法创建自动化") }
        if (existing.size >= MAX_AUTOMATIONS) {
            return errorJson("достигнут предел в 50 автоматизаций", "已达到 50 个自动化的上限")
        }
        if (existing.any { it.name.trim().equals(name, ignoreCase = true) }) {
            return JSONObject().put("error", localized(
                "автоматизация с именем «$name» уже существует",
                "名为「$name」的自动化已存在",
            )).toString()
        }

        val trigger = when (val r = buildTrigger(triggerArg)) {
            is Built.Error -> return JSONObject().put("error", r.message).toString()
            is Built.Value -> r.value
        }

        // Validate voice-phrase collisions across existing rules. editingId=0L because this is a
        // new rule with no persisted id yet.
        RuleDraftValidator.validateTriggers(
            listOf(trigger), editingId = 0L, existingRules = existing,
        )?.let { return JSONObject().put("error", triggerErrorText(it)).toString() }

        val actions = mutableListOf<ActionDef>()
        for (i in 0 until actionsArg.length()) {
            val obj = actionsArg.optJSONObject(i)
                ?: return errorJson("некорректное описание действия", "动作描述不正确")
            when (val r = buildAction(obj)) {
                is Built.Error -> return JSONObject().put("error", r.message).toString()
                is Built.Value -> actions += r.value
            }
        }
        RuleDraftValidator.validateActions(actions)?.let { return actionErrorJson(it) }

        val cooldown = args.optInt("cooldown_seconds", 60).coerceAtLeast(1)
        val playSound = args.optBoolean("play_sound", false)
        val rule = RuleEntity(
            name = name,
            enabled = true,
            triggers = TriggerDef.listToJson(listOf(trigger)),
            actions = ActionDef.listToJson(actions),
            cooldownSeconds = cooldown,
            playSound = playSound,
            confirmBeforeExecute = actions.any { ActionDispatcher.isDangerousAction(it) },
        )
        runCatchingCancellable { RuleInserts.insertWithinLimit(ruleDao, rule, MAX_AUTOMATIONS) }
            .getOrElse { return errorJson("не удалось создать автоматизацию", "无法创建自动化") }
            ?: return errorJson("достигнут предел в 50 автоматизаций", "已达到 50 个自动化的上限")
        // One compact Russian line the model is told to read back: the driver hears exactly
        // what was created and catches a wrong threshold or action on the spot.
        return JSONObject()
            .put("ok", true)
            .put("name", name)
            .put("rule", ruleSummary(name, trigger, actions))
            .put("hint", localized(
                "скажи «выключи автоматизацию $name» чтобы отключить",
                "说「关闭自动化 $name」即可停用",
            ))
            .toString()
    }

    /** One spoken line describing the rule that was just created, so the model can repeat it
     *  back instead of an unverifiable "готово". Both display names are already localized. */
    private fun ruleSummary(name: String, trigger: TriggerDef, actions: List<ActionDef>): String =
        localized(
            "«$name»: если ${trigger.displayName}, то " + actions.joinToString(", ") { it.displayName },
            "「$name」：当 ${trigger.displayName} 时，执行 " + actions.joinToString("、") { it.displayName },
        )

    /** Enum trigger params persist a numeric code; the agent may pass the code ("4") or the
     *  human label it saw in get_vehicle_state ("D"/"d"). Returns the code, or null when the
     *  raw value matches neither (caller rejects with [enumValuesHint]). */
    private fun resolveEnumCode(option: TriggerParamOption, raw: String): String? {
        val enums = option.enumValues ?: return raw
        enums.firstOrNull { it.first == raw }?.let { return it.first }
        return enums.firstOrNull {
            option.localizedEnumLabel(it.first, context).equals(raw, ignoreCase = true)
        }?.first
    }

    /** "label (code)" list of one enum param's valid values, for the rejection message. */
    private fun enumValuesHint(option: TriggerParamOption): String =
        option.enumValues.orEmpty().joinToString(", ") {
            "${option.localizedEnumLabel(it.first, context)} (${it.first})"
        }

    /** Compact "Param:label(code)/..." guide across every enum trigger param, injected into
     *  the create_automation value-field description so the LLM emits codes, not raw labels. */
    private fun enumValueGuide(): String =
        TRIGGER_PARAMS.filter { it.enumValues != null }.joinToString("; ") { p ->
            p.param + ":" + p.enumValues!!.joinToString("/") {
                "${p.localizedEnumLabel(it.first, context)}(${it.first})"
            }
        }

    private suspend fun buildTrigger(t: JSONObject): Built<TriggerDef> {
        val kind = t.optString("kind")
        return when (kind) {
            "param" -> {
                val paramArg = t.optString("param").trim()
                if (paramArg.equals(PowerStateRuleMigration.PARAM, ignoreCase = true)) return powerStateTrigger(t)
                val option = TRIGGER_PARAMS.firstOrNull { it.param.equals(paramArg, ignoreCase = true) }
                    ?: return Built.Error(localized(
                        "неизвестный параметр триггера: $paramArg",
                        "未知的触发器参数：$paramArg",
                    ))
                val operator = t.optString("operator").trim()
                if (operator !in OPERATORS) return Built.Error(localized(
                    "недопустимый оператор: $operator",
                    "不支持的运算符：$operator",
                ))
                val rawValue = t.optString("value").trim()
                if (rawValue.isEmpty()) return Built.Error(localized(
                    "не указано значение триггера",
                    "未指定触发器的值",
                ))
                // Enum params persist a numeric code ("4"=Drive), but the LLM naturally writes
                // the human label it saw in get_vehicle_state ("D"). The engine parses
                // value.toDoubleOrNull(), so a raw label silently makes the predicate false
                // forever (visible + enabled rule that never fires). Normalize label -> code;
                // reject an unknown enum value loudly instead of persisting a dead rule.
                // Numeric params pass through unchanged.
                val value = if (option.enumValues != null) {
                    resolveEnumCode(option, rawValue)
                        ?: return Built.Error(localized(
                            "недопустимое значение «$rawValue» для «${option.param}»; допустимо: ${enumValuesHint(option)}",
                            "「${option.param}」的值「$rawValue」不支持；可选：${enumValuesHint(option)}",
                        ))
                } else rawValue
                val displayValue = option.localizedEnumLabel(value, context)
                Built.Value(TriggerDef(
                    param = option.param,
                    chineseName = option.chineseName,
                    operator = operator,
                    value = value,
                    displayName = "${option.param} $operator $displayValue",
                ))
            }
            "place_enter", "place_exit" -> {
                val placeName = t.optString("place_name").trim()
                if (placeName.isEmpty()) return Built.Error(localized("не указано имя места", "未指定地点名称"))
                val places = runCatchingCancellable { placeRepository.getAllSnapshot() }
                    .getOrElse { return Built.Error(localized("не удалось создать автоматизацию", "无法创建自动化")) }
                val matches = places.filter { it.name.trim().equals(placeName, ignoreCase = true) }
                when {
                    matches.isEmpty() -> Built.Error(localized(
                        "место не найдено: $placeName",
                        "未找到地点：$placeName",
                    ))
                    matches.size > 1 -> Built.Error(localized(
                        "несколько мест с именем $placeName, переименуйте",
                        "存在多个名为 $placeName 的地点，请重命名",
                    ))
                    else -> {
                        val place = matches.first()
                        val displayName = if (isZh()) {
                            "${if (kind == "place_enter") "驶入" else "驶离"}「${place.name}」"
                        } else {
                            "${if (kind == "place_enter") "Въезд в" else "Выезд из"} «${place.name}»"
                        }
                        Built.Value(TriggerDef(
                            param = "Place", chineseName = "位置", operator = "==", value = "enter",
                            displayName = displayName,
                            kind = kind, placeId = place.id, placeName = place.name,
                        ))
                    }
                }
            }
            "time_of_day" -> {
                val value = t.optString("value").trim().lowercase()
                if (value !in setOf("dawn", "day", "dusk", "night")) {
                    return Built.Error(localized(
                        "недопустимое время суток: $value",
                        "无效的时段：$value",
                    ))
                }
                Built.Value(TriggerDef(
                    param = "TimeOfDay", chineseName = "时间段", operator = "==",
                    value = value.uppercase(), displayName = value, kind = "time_of_day",
                ))
            }
            "time_range" -> {
                val raw = t.optString("value").trim()
                val parts = raw.split("-")
                val from = parts.getOrNull(0)?.let { hhmmToMinute(it.trim()) }
                val to = parts.getOrNull(1)?.let { hhmmToMinute(it.trim()) }
                if (parts.size != 2 || from == null || to == null) {
                    return Built.Error(localized(
                        "неверный формат времени, ожидается HH:MM-HH:MM",
                        "时间格式不正确，应为 HH:MM-HH:MM",
                    ))
                }
                val days = mutableSetOf<Int>()
                t.optJSONArray("weekdays")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val day = arr.optInt(i, -1)
                        if (day !in 1..7) {
                            return Built.Error(localized(
                                "день недели должен быть числом 1-7 (1=понедельник, 7=воскресенье)",
                                "星期几必须是 1-7 的数字（1=星期一，7=星期日）",
                            ))
                        }
                        days += day
                    }
                }
                val spec = ScheduleSpec(from, to, days)
                Built.Value(TriggerDef(
                    param = "Schedule", chineseName = "时间表", operator = "==",
                    value = spec.toJson(), displayName = raw, kind = "time_range",
                ))
            }
            "service_start" -> Built.Value(TriggerDef(
                param = "ServiceStart", chineseName = "服务启动", operator = "==", value = "true",
                displayName = localized("Запуск приложения", "应用启动"), kind = "service_start",
            ))
            "network_available" -> Built.Value(TriggerDef(
                param = "NetworkAvailable", chineseName = "网络可用", operator = "==", value = "true",
                displayName = localized("Есть сеть", "有网络"), kind = "network_available",
            ))
            // Mirrors newVoiceTrigger in AutomationScreen.kt: phrase is stored as both value
            // and displayName; collision validation (builtin / taken) runs in createAutomation.
            "voice" -> {
                val phrase = t.optString("phrase").trim()
                if (phrase.isEmpty()) {
                    return Built.Error(localized(
                        "не указана голосовая фраза (поле phrase)",
                        "未指定语音短语（字段 phrase）",
                    ))
                }
                Built.Value(TriggerDef(
                    param = "Voice", chineseName = "语音", operator = "==",
                    value = phrase, displayName = phrase, kind = "voice",
                ))
            }
            // Mirrors newButtonPressTrigger in AutomationViewModel.kt: value is button number
            // as string; displayName is "Кнопка N".
            "button_press" -> {
                val button = t.optInt("button", -1)
                if (button !in 1..4) {
                    return Built.Error(localized(
                        "номер кнопки виджета должен быть от 1 до 4 (поле button)",
                        "小组件按钮编号必须在 1 到 4 之间（字段 button）",
                    ))
                }
                Built.Value(TriggerDef(
                    param = "button", chineseName = "", operator = "==",
                    value = button.toString(), displayName = localized("Кнопка $button", "按钮 $button"),
                    kind = "button_press",
                ))
            }
            else -> Built.Error(localized("недопустимый тип триггера: $kind", "不支持的触发器类型：$kind"))
        }
    }

    /** The removed PowerState condition, converted the way a saved rule is: ON and DRIVE are the
     *  app start, anything else could fire only with the car off and is refused. */
    private fun powerStateTrigger(t: JSONObject): Built<TriggerDef> {
        val value = when (val raw = t.optString("value").trim().uppercase()) {
            "ON" -> "1"
            "DRIVE" -> "2"
            "OFF" -> "0"
            else -> raw
        }
        val legacy = TriggerDef(
            param = PowerStateRuleMigration.PARAM, chineseName = "", operator = t.optString("operator").trim(),
            value = value, displayName = "",
        )
        val converted = PowerStateRuleMigration.convert("AND", listOf(legacy), AGENT_POWER_LABELS, driveIsGear = false)
            ?: return Built.Error(localized(
                "условия PowerState нет: на выключенной машине правило не сработает. " +
                    "При включении машины: kind=service_start; при движении: param=Gear, value=4",
                "不支持 PowerState 条件：车辆关闭时规则不会触发。" +
                    "车辆启动时请用 kind=service_start；行驶时请用 param=Gear, value=4",
            ))
        return Built.Value(converted.single())
    }

    private suspend fun buildAction(a: JSONObject): Built<ActionDef> {
        val kind = a.optString("kind")
        return when (kind) {
            "param" -> {
                val id = a.optString("command_id").trim()
                val cmd = AgentCommandCatalog.ALL.firstOrNull { it.id == id }
                    ?: return Built.Error(localized("неизвестная команда: $id", "未知命令：$id"))
                val value = if (a.has("value") && !a.isNull("value")) a.optInt("value") else null
                val chinese = AgentCommandCatalog.resolve(id, value)
                    ?: return Built.Error(localized(
                        "неверное значение для команды $id",
                        "命令 $id 的值不正确",
                    ))
                Built.Value(ActionDef(command = chinese, displayName = localized(cmd.ru, chinese), kind = "param"))
            }
            "delay" -> {
                val hasMs = a.has("ms") && !a.isNull("ms")
                val ms = if (hasMs) a.optLong("ms", -1) else -1
                if (!hasMs || ms !in 0..ActionDispatcher.MAX_DELAY_MS) {
                    return Built.Error(localized(
                        "не указана длительность паузы (мс, 0..${ActionDispatcher.MAX_DELAY_MS})",
                        "未指定暂停时长（毫秒，0..${ActionDispatcher.MAX_DELAY_MS}）",
                    ))
                }
                Built.Value(ActionDef(command = "delay", displayName = localized("Пауза $ms мс", "暂停 $ms 毫秒"),
                    kind = "delay", payload = ms.toString()))
            }
            "media_volume" -> {
                val op = a.optString("op").trim()
                Built.Value(ActionDef(command = "media_volume", displayName = localized("Громкость $op", "音量 $op"),
                    kind = "media_volume", payload = op))
            }
            // Accept legacy kind names and normalize all three to the canonical "notification".
            "notification", "notification_sound", "notification_silent" -> {
                val title = a.optString("title").trim()
                val text = a.optString("text").trim()
                val payload = JSONObject().put("title", title).put("text", text).toString()
                Built.Value(ActionDef(command = "notification",
                    displayName = title.ifBlank { localized("Уведомление", "通知") },
                    kind = "notification", payload = payload))
            }
            "call" -> {
                val phone = a.optString("phone").trim()
                // displayName has no phone number: list_automations serializes it straight back
                // to the LLM (the payload, which does carry the phone for the dispatcher, never is).
                Built.Value(ActionDef(command = "call", displayName = localized("Звонок", "通话"), kind = "call",
                    payload = JSONObject().put("phone", phone).put("autoDial", true).toString()))
            }
            "navigate" -> {
                val hasLat = a.has("lat") && !a.isNull("lat")
                val hasLon = a.has("lon") && !a.isNull("lon")
                val lat = if (hasLat) a.optDouble("lat", Double.NaN) else Double.NaN
                val lon = if (hasLon) a.optDouble("lon", Double.NaN) else Double.NaN
                if (!hasLat || !hasLon || !lat.isFinite() || !lon.isFinite()) {
                    return Built.Error(localized("не указаны координаты lat/lon", "未指定坐标 lat/lon"))
                }
                Built.Value(ActionDef(command = "navigate", displayName = localized("Маршрут", "路线"), kind = "navigate",
                    payload = JSONObject().put("lat", lat).put("lon", lon)
                        .put("go", a.optBoolean("go", false)).toString()))
            }
            "url" -> {
                val url = a.optString("url").trim()
                Built.Value(ActionDef(command = "url",
                    displayName = url.ifBlank { localized("Ссылка", "链接") }, kind = "url",
                    payload = JSONObject().put("url", url).toString()))
            }
            "yandex_music" -> {
                val mode = a.optString("mode").trim()
                if (mode.isEmpty()) return Built.Error(localized("не указан режим Я.Музыки", "未指定 Yandex 音乐模式"))
                Built.Value(ActionDef(command = "yandex_music", displayName = localized("Я.Музыка", "Yandex 音乐"),
                    kind = "yandex_music", payload = JSONObject().put("mode", mode).toString()))
            }
            "youtube" -> {
                val query = a.optString("query").trim()
                if (query.isEmpty()) {
                    return Built.Error(localized(
                        "не указано, что включить на YouTube (поле query)",
                        "未指定要在 YouTube 播放的内容（字段 query）",
                    ))
                }
                val mode = a.optString("mode").trim().takeIf { it == "search" } ?: "play"
                Built.Value(ActionDef(command = "", displayName = "YouTube: $query", kind = "youtube",
                    payload = JSONObject().put("mode", mode).put("query", query).toString()))
            }
            "go_home" -> Built.Value(
                ActionDef(command = "", displayName = localized("Домой", "回家"), kind = "go_home"))
            "go_back" -> Built.Value(
                ActionDef(command = "", displayName = localized("Назад", "返回"), kind = "go_back"))
            "sentry" -> {
                val on = requireBoolArg(a, "on")
                    ?: return Built.Error(localized("не указано состояние охранного режима", "未指定哨兵模式状态"))
                Built.Value(ActionDef(command = "sentry",
                    displayName = if (on) localized("Включить охрану", "开启哨兵模式")
                    else localized("Выключить охрану", "关闭哨兵模式"),
                    kind = "sentry", payload = if (on) "1" else "0"))
            }
            "hotspot" -> {
                val on = requireBoolArg(a, "on")
                    ?: return Built.Error(localized("для hotspot укажи on: true или false", "hotspot 需要指定 on: true 或 false"))
                Built.Value(ActionDef(command = "hotspot",
                    displayName = if (on) localized("Включить точку доступа", "开启热点")
                    else localized("Выключить точку доступа", "关闭热点"),
                    kind = "hotspot", payload = if (on) "1" else "0"))
            }
            "screen" -> {
                val on = requireBoolArg(a, "on")
                    ?: return Built.Error(localized("для screen укажи on: true или false", "screen 需要指定 on: true 或 false"))
                Built.Value(ActionDef(command = "screen",
                    displayName = if (on) localized("Включить экран", "打开屏幕")
                    else localized("Выключить экран", "关闭屏幕"),
                    kind = "screen", payload = if (on) "1" else "0"))
            }
            "app_launch", "app_close" -> {
                val name = a.optString("app").trim()
                if (name.isEmpty()) return Built.Error(localized("не указано приложение (поле app)", "未指定应用（字段 app）"))
                val (label, pkg) = when (val r = resolveLauncherApp(name)) {
                    is Built.Error -> return r
                    is Built.Value -> r.value
                }
                val payload = JSONObject().put("packageName", pkg).put("appLabel", label)
                Built.Value(if (kind == "app_launch") ActionDef(
                    command = "", displayName = localized("Запуск $label", "启动 $label"), kind = "app_launch",
                    payload = payload.put("minimize", false).toString(),
                ) else ActionDef(command = "", displayName = localized("Закрыть $label", "关闭 $label"), kind = "app_close",
                    payload = payload.toString()))
            }
            "media_key" -> {
                val key = a.optString("key").trim()
                if (key != "play" && key != "pause") {
                    return Built.Error(localized(
                        "для media_key укажи key: play или pause",
                        "media_key 需要指定 key: play 或 pause",
                    ))
                }
                Built.Value(ActionDef(command = "",
                    displayName = if (key == "play") localized("Медиа: играть", "媒体：播放")
                    else localized("Медиа: пауза", "媒体：暂停"),
                    kind = "media_key", payload = key))
            }
            "cluster_projection" -> {
                val on = requireBoolArg(a, "on")
                    ?: return Built.Error(localized("не указано состояние проекции на приборку", "未指定仪表盘投屏状态"))
                Built.Value(ActionDef(command = "cluster_projection",
                    displayName = localized("Вывод на приборку", "投屏到仪表盘"),
                    kind = "cluster_projection", payload = if (on) "1" else "0"))
            }
            "speak" -> {
                val text = a.optString("text").trim()
                if (text.isEmpty()) return Built.Error(localized("не задан текст для озвучки", "未设置要播报的文本"))
                Built.Value(ActionDef(command = "", displayName = localized("Озвучить текст", "播报文本"), kind = "speak",
                    payload = JSONObject().put("text", text).toString()))
            }
            "agent_query" -> {
                val prompt = a.optString("prompt").trim()
                if (prompt.isEmpty()) {
                    return Built.Error(localized("не задан запрос агенту", "未设置要发送给助手的请求"))
                }
                Built.Value(ActionDef(command = "",
                    displayName = localized("Запрос агенту", "向助手提问"), kind = "agent_query",
                    payload = JSONObject().put("prompt", prompt).toString()))
            }
            "split_screen" -> {
                val narrowName = a.optString("narrow_app").trim()
                if (narrowName.isEmpty()) {
                    return Built.Error(localized(
                        "не указано приложение 1/3 (поле narrow_app)",
                        "未指定第 1/3 个应用（字段 narrow_app）",
                    ))
                }
                val wideName = a.optString("wide_app").trim()
                if (wideName.isEmpty()) {
                    return Built.Error(localized(
                        "не указано приложение 2/3 (поле wide_app)",
                        "未指定第 2/3 个应用（字段 wide_app）",
                    ))
                }
                val (narrowLabel, narrowPkg) = when (val r = resolveLauncherApp(narrowName)) {
                    is Built.Error -> return r
                    is Built.Value -> r.value
                }
                val (wideLabel, widePkg) = when (val r = resolveLauncherApp(wideName)) {
                    is Built.Error -> return r
                    is Built.Value -> r.value
                }
                val side = if (a.optString("side").trim().lowercase() == "left") "left" else "right"
                Built.Value(ActionDef(
                    command = "", displayName = localized(
                        "Сплит: $narrowLabel + $wideLabel",
                        "分屏：$narrowLabel + $wideLabel",
                    ),
                    kind = "split_screen",
                    payload = JSONObject().put("narrow", narrowPkg).put("wide", widePkg)
                        .put("side", side).toString(),
                ))
            }
            // Both target the running session, so they carry no payload (mirrors
            // newSplitScreenCloseAction/newSplitScreenToggleAction in AutomationViewModel).
            "split_screen_close" -> Built.Value(ActionDef(
                command = "", displayName = localized("Закрыть разделённый экран", "关闭分屏"),
                kind = "split_screen_close", payload = null,
            ))
            "split_screen_toggle" -> Built.Value(ActionDef(
                command = "", displayName = localized("Переключить разделённый экран", "切换分屏"),
                kind = "split_screen_toggle", payload = null,
            ))
            else -> Built.Error(localized("недопустимый тип действия: $kind", "不支持的动作类型：$kind"))
        }
    }

    private fun triggerErrorText(err: TriggerValidationError): String = when (err) {
        is TriggerValidationError.ValueNotNumber -> localized(
            "значение для «${err.param}» должно быть числом",
            "「${err.param}」的值必须是数字",
        )
        TriggerValidationError.SteeringKeyUnassigned -> localized("не назначена клавиша руля", "未分配方向盘按键")
        TriggerValidationError.BluetoothDeviceMissing -> localized("не выбрано Bluetooth-устройство", "未选择蓝牙设备")
        TriggerValidationError.OneShotInvalid,
        TriggerValidationError.OneShotWithOr,
        TriggerValidationError.OneShotWithEvent,
        TriggerValidationError.OneShotTwice -> localized(
            "разовое правило по дате этим инструментом не создаётся",
            "本工具不支持创建按日期的一次性规则",
        )
        TriggerValidationError.PowerOffWithOr,
        TriggerValidationError.PowerOffWithEvent -> localized(
            "правило «Машина выключается» этим инструментом не создаётся",
            "本工具不支持创建「车辆关闭」规则",
        )
        TriggerValidationError.VoicePhraseEmpty -> localized("не указана голосовая фраза", "未指定语音短语")
        is TriggerValidationError.VoicePhraseTaken -> localized(
            "эта фраза уже используется автоматизацией «${err.rule}»",
            "该短语已被自动化「${err.rule}」使用",
        )
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod") // one localized branch per validation error
    private fun actionErrorJson(err: ActionValidationError): String {
        val msg = when (err) {
            is ActionValidationError.CommandMissing -> localized(
                "не указана команда (действие ${err.index})",
                "未指定命令（动作 ${err.index}）",
            )
            is ActionValidationError.NotifTitleEmpty -> localized(
                "не указан заголовок уведомления (действие ${err.index})",
                "未指定通知标题（动作 ${err.index}）",
            )
            is ActionValidationError.AppNotSelected -> localized(
                "не указано приложение (действие ${err.index})",
                "未指定应用（动作 ${err.index}）",
            )
            is ActionValidationError.PhoneInvalid -> localized(
                "некорректный номер телефона (действие ${err.index})",
                "电话号码不正确（动作 ${err.index}）",
            )
            is ActionValidationError.NavDestMissing -> localized(
                "не указан пункт назначения (действие ${err.index})",
                "未指定目的地（动作 ${err.index}）",
            )
            is ActionValidationError.UrlEmpty -> localized(
                "не указана ссылка (действие ${err.index})",
                "未指定链接（动作 ${err.index}）",
            )
            is ActionValidationError.UrlNoScheme -> localized(
                "ссылка должна начинаться со схемы, например https:// (действие ${err.index})",
                "链接必须以协议开头，例如 https://（动作 ${err.index}）",
            )
            is ActionValidationError.YandexMusicModeMissing -> localized(
                "не указан режим Я.Музыки (действие ${err.index})",
                "未指定 Yandex 音乐模式（动作 ${err.index}）",
            )
            is ActionValidationError.MediaVolumeMissing -> localized(
                "не указан уровень громкости (действие ${err.index})",
                "未指定音量（动作 ${err.index}）",
            )
            is ActionValidationError.SentryInvalid -> localized(
                "некорректное состояние охранного режима (действие ${err.index})",
                "哨兵模式状态不正确（动作 ${err.index}）",
            )
            is ActionValidationError.HotspotInvalid -> localized(
                "некорректное состояние точки доступа (действие ${err.index})",
                "热点状态不正确（动作 ${err.index}）",
            )
            is ActionValidationError.ScreenInvalid -> localized(
                "некорректное состояние экрана (действие ${err.index})",
                "屏幕状态不正确（动作 ${err.index}）",
            )
            is ActionValidationError.MediaKeyInvalid -> localized(
                "для media_key нужен key: play или pause (действие ${err.index})",
                "media_key 需要 key: play 或 pause（动作 ${err.index}）",
            )
            is ActionValidationError.SpeakTextEmpty -> localized(
                "не задан текст для озвучки (действие ${err.index})",
                "未设置播报文本（动作 ${err.index}）",
            )
            is ActionValidationError.AgentQueryPromptEmpty -> localized(
                "не задан запрос агенту (действие ${err.index})",
                "未设置发给助手的请求（动作 ${err.index}）",
            )
            is ActionValidationError.SplitScreenNarrowEmpty -> localized(
                "не выбрано приложение 1/3 (действие ${err.index})",
                "未选择第 1/3 个应用（动作 ${err.index}）",
            )
            is ActionValidationError.SplitScreenWideEmpty -> localized(
                "не выбрано приложение 2/3 (действие ${err.index})",
                "未选择第 2/3 个应用（动作 ${err.index}）",
            )
            is ActionValidationError.SplitScreenSamePackage -> localized(
                "оба приложения должны быть разными (действие ${err.index})",
                "两个应用必须不同（动作 ${err.index}）",
            )
            is ActionValidationError.SplitScreenInvalidSide -> localized(
                "неверная сторона split_screen (действие ${err.index})",
                "split_screen 方向不正确（动作 ${err.index}）",
            )
            is ActionValidationError.DelayInvalid -> localized(
                "длительность паузы вне 0..${ActionDispatcher.MAX_DELAY_MS} мс (действие ${err.index})",
                "暂停时长超出 0..${ActionDispatcher.MAX_DELAY_MS} 毫秒（动作 ${err.index}）",
            )
        }
        return JSONObject().put("error", msg).toString()
    }

    // ActionDispatcher's reason is either a localized safety-gate/refusal message in any of the
    // app languages (including zh when backed by a trusted safety errorCode) or a raw CJK / Java /
    // Android technical error — pass through safe messages and localize fallbacks to VoiceLanguage.
    private fun dispatchJson(result: DispatchResult): String {
        if (result.success) return OK
        val trustedSafetyCode = result.errorCode?.takeIf { it in TRUSTED_SAFETY_ERROR_CODES }
        val safeReason = result.reason?.takeIf { isSafeDispatchReason(it, allowCjk = trustedSafetyCode != null) }
        val errorText = safeReason ?: VoiceOverlayText.actionFailedFallback(currentVoiceLanguage())
        val json = JSONObject().put("ok", false).put("error", errorText)
        val code = result.errorCode?.takeIf { it.isNotBlank() }
            ?: AgentToolErrorCode.of(json.toString())
                ?.takeUnless { it == AgentToolErrorCode.OTHER }
            ?: "failed"
        return json.put("code", code).toString()
    }

    private fun isSafeDispatchReason(reason: String, allowCjk: Boolean = false): Boolean {
        if (reason.isBlank()) return false
        if (!allowCjk && containsCjk(reason)) return false
        if (RAW_DISPATCH_ERROR_MARKERS.any { reason.contains(it) }) return false
        return !RAW_URI_SCHEME.containsMatchIn(reason)
    }

    private fun containsCjk(text: String): Boolean = text.any { it in '\u4E00'..'\u9FFF' }

    private fun containsCyrillic(text: String): Boolean = text.any { it in '\u0400'..'\u04FF' }

    // --- helpers ---

    private fun isHybrid(): Boolean = vehicleKindMonitor?.kind?.value == VehicleKind.HYBRID

    private data class HybridRange(val evKm: Int?, val fuelKm: Int?, val totalKm: Int?)

    private fun hybridDashboardRange(d: DiParsData): HybridRange? {
        val ev = d.evRangeKm?.takeIf { it >= 0 }
        val fuel = d.fuelRangeKm?.takeIf { it >= 0 }
        if (ev == null && fuel == null) return null
        val total = if (ev != null && fuel != null) ev + fuel else null
        return HybridRange(ev, fuel, total)
    }

    private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0

    companion object {
        /** Tools withheld from automation-origin sessions. run_automation reaches fireVoiceRule
         *  (which bypasses cooldown by design), so a rule whose agent_query action calls it could
         *  recurse into itself with no engine-level brake; the memory tools are withheld because
         *  such a session talks to a rule, not to the driver, and must not rewrite driver facts. */
        internal val AUTOMATION_TOOLS = setOf(
            "run_automation", "create_automation", "get_automation_builder_guide",
            "set_automation_enabled", "remember_fact", "forget_fact",
        )

        private const val DAY_MS = 24L * 3600_000
        private const val OK = """{"ok":true}"""
        private const val MAX_AUTOMATIONS = 50
        // The display names buildTrigger gives a service_start and a Gear == 4 trigger.
        private val AGENT_POWER_LABELS = PowerStateRuleMigration.Labels("Запуск приложения", "Gear == D")
        private const val MAX_PLACES = 50
        // Straight-line distance underestimates real road distance; this fudge factor
        // brings the estimate closer to typical highway/road routing.
        private const val ROAD_FACTOR = 1.25

        private const val TAG = "AgentTools"
        // where_am_i: villages within 15 km, towns within 50 km, at most five answers.
        private const val SETTLEMENT_RADIUS_M = 15_000
        private const val TOWN_RADIUS_M = 50_000
        private const val MAX_SETTLEMENTS = 5
        // where_am_i: a fix older than this gets fix_note so the model hedges.
        private const val FRESH_FIX_MS = 120_000L
        // find_chargers: the default radius around the car and the cap on the asked one.
        private const val CHARGER_RADIUS_KM = 30
        private const val MAX_CHARGER_RADIUS_KM = 100
        // find_chargers: occupancy imported longer ago than this is not "free now".
        private const val STALE_STATUS_MIN = 60L
        private val SETTLEMENT_TYPES = mapOf(
            "city" to "город", "town" to "город", "village" to "деревня или посёлок",
            "hamlet" to "деревня", "suburb" to "район города", "isolated_dwelling" to "хутор",
        )
        private val SETTLEMENT_TYPES_ZH = mapOf(
            "city" to "城市", "town" to "城镇", "village" to "村庄或乡镇",
            "hamlet" to "村庄", "suburb" to "城区", "isolated_dwelling" to "零散住户",
        )
        private val COMPASS_RU = listOf(
            "север", "северо-восток", "восток", "юго-восток", "юг", "юго-запад", "запад", "северо-запад",
        )
        private val COMPASS_ZH = listOf(
            "北", "东北", "东", "东南", "南", "西南", "西", "西北",
        )
        private val RAW_DISPATCH_ERROR_MARKERS = listOf(
            "java.", "kotlin.", "android.", "Exception", "Error:", "Activity not found",
        )
        private val TRUSTED_SAFETY_ERROR_CODES = setOf(
            "park_required",
            "speed_unknown",
            "speed_limit",
            "moving_blocked",
            "forbidden",
            "forbidden_command",
            "drive_mode_speed",
            "state_blocked",
            // "The window did not move": every not_confirmed reason is a curated resource
            // string (window_stuck_*, auto_err_not_done/_not_confirmed, drive_mode_not_changed).
            // Dropping it in a CJK locale left the LLM with a bare "未执行", and it invented a
            // nonexistent "confirm on screen" step (#17, car log 2026-12-19).
            "not_confirmed",
            // Same trap for not_equipped: the reasons are the curated "<function> not equipped"
            // strings (trunk/hud/spoiler/wiper/seat/steering), never raw data.
            "not_equipped",
        )
        private val CYRILLIC_VOICE_LANGUAGES = setOf(VoiceLanguage.RU, VoiceLanguage.UK, VoiceLanguage.KK)
        private val DANGEROUS_TOGGLE_KEYS = mapOf(
            ActionDispatcher.TOGGLE_LOCKS to "toggle_locks",
            ActionDispatcher.TOGGLE_TRUNK to "toggle_trunk",
            ActionDispatcher.TOGGLE_FRONT_TRUNK to "toggle_front_trunk",
            ActionDispatcher.TOGGLE_SENTRY to "toggle_sentry",
        )
        private val RAW_URI_SCHEME = Regex("""\b(?:tel|mailto|content|intent|https?):""", RegexOption.IGNORE_CASE)
        private val HOME_WORDS = setOf(
            "家", "回家", "我家", "家里",
            "дом", "домой", "до дома", "мой дом",
            "home", "my home",
            "casa", "a casa", "mi casa",
            "zuhause", "nach hause", "daheim",
            "dom", "do domu",
            "дім", "додому", "мій дім",
            "ev", "eve", "evim",
            "uy", "uyga", "uyim",
            "acasă", "acasa",
            "үй", "үйге",
            "البيت", "المنزل", "إلى البيت", "إلى المنزل",
        )
        private val WORK_WORDS = setOf(
            "公司", "上班", "单位", "去公司",
            "работа", "работу", "на работу", "моя работа",
            "work", "my work", "office",
            "trabajo", "al trabajo", "mi trabajo",
            "arbeit", "zur arbeit",
            "praca", "do pracy",
            "робота", "на роботу", "роботу",
            "iş", "işe", "iş yerim", "is",
            "ish", "ishga", "ishxona",
            "serviciu", "la serviciu", "muncă", "munca",
            "жұмыс", "жұмысқа",
            "العمل", "إلى العمل", "الشغل",
        )

        // Any wheel below this is clearly deflated (Leopard 3 cold placard ~250 kPa).
        private const val TIRE_WARN_MIN_KPA = 210

        // Bare "навигатор" is not in APP_ALIASES: it follows the AMap family, see
        // [chosenNavigatorPackages].
        private const val NAVIGATOR_ALIAS = "навигатор"
        private const val NAVIGATOR_ALIAS_ZH = "导航"

        // RU aliases for stock DiLink apps whose launcher labels are Chinese/English and thus
        // unreachable by label match. Values are candidate packages in priority order; an alias
        // fires only when one of them is actually installed on this car (fleet cars differ).
        // App store and fridge app are excluded deliberately (user decision, 2026-07-05).
        // "music" resolves to the first of these that is actually installed, so a car with Yandex keeps
        // the old behaviour while one with only NetEase / QQ Cloud now launches those (user request #16).
        internal val MUSIC_APP_PACKAGES: List<String> =
            listOf("ru.yandex.music", "com.netease.cloudmusic", "com.tencent.qqmusic")
        internal val APP_ALIASES: Map<String, List<String>> = mapOf(
            "музыка" to MUSIC_APP_PACKAGES,
            "яндекс музыка" to listOf("ru.yandex.music"),
            "音乐" to MUSIC_APP_PACKAGES,
            "网易云音乐" to listOf("com.netease.cloudmusic"),
            "网易云" to listOf("com.netease.cloudmusic"),
            "qq音乐" to listOf("com.tencent.qqmusic"),
            "酷狗音乐" to listOf("com.kugou.android"),
            "камера" to listOf("com.byd.avc"),
            "камеры" to listOf("com.byd.avc"),
            "相机" to listOf("com.byd.avc"),
            "行车记录仪" to listOf("com.byd.cdr"),
            "视频记录仪" to listOf("com.byd.cdr"),
            "видеорегистратор" to listOf("com.byd.cdr"),
            "регистратор" to listOf("com.byd.cdr"),
            "браузер" to listOf("com.android.chrome"),
            "хром" to listOf("com.android.chrome"),
            "浏览器" to listOf("com.android.chrome"),
            "ютуб" to listOf("anddea.youtube", "com.google.android.youtube"),
            "настройки машины" to listOf("com.byd.carsettings"),
            "настройки автомобиля" to listOf("com.byd.carsettings"),
            "设置" to listOf("com.byd.carsettings", "com.android.settings"),
            "车机设置" to listOf("com.byd.carsettings"),
            "файлы" to listOf("com.byd.filemanager"),
            "файловый менеджер" to listOf("com.byd.filemanager"),
            "文件" to listOf("com.byd.filemanager"),
            "文件管理" to listOf("com.byd.filemanager"),
            "режимы вождения" to listOf("com.byd.drivemode"),
            "режим вождения" to listOf("com.byd.drivemode"),
            "驾驶模式" to listOf("com.byd.drivemode"),
            "часовой" to listOf("com.byd.sentrymode"),
            "охрана" to listOf("com.byd.sentrymode"),
            "охранный режим" to listOf("com.byd.sentrymode"),
            "哨兵" to listOf("com.byd.sentrymode"),
            "哨兵模式" to listOf("com.byd.sentrymode"),
            "медиацентр" to listOf("com.byd.mediacenter"),
            "медиа центр" to listOf("com.byd.mediacenter"),
            "плеер" to listOf("com.byd.mediacenter"),
            "媒体中心" to listOf("com.byd.mediacenter"),
            "телефон" to listOf("com.byd.bluetoothcall"),
            "звонки" to listOf("com.byd.bluetoothcall"),
            "电话" to listOf("com.byd.bluetoothcall"),
            "拨号" to listOf("com.byd.bluetoothcall"),
        )
    }
}

internal fun <T> Result<T>.rethrowCancellation(): Result<T> =
    onFailure { if (it is CancellationException) throw it }
