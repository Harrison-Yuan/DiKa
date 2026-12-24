package com.dika.app.service

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dika.app.MainActivity
import com.dika.app.R
import com.dika.app.cluster.ClusterProjectionManager
import com.dika.app.data.automation.AutomationEngine
import com.dika.app.data.nativestack.FidCatalogManager
import com.dika.app.data.nativestack.ParsReader
import com.dika.app.data.remote.DiParsData
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.data.remote.WebhookTelemetryClient
import com.dika.app.data.repository.ChargeRepository
import com.dika.app.diagnostics.BootScribe
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.app.helper.HelperBinderHolder
import com.dika.app.domain.tracker.RecentTrack
import com.dika.app.domain.tracker.TrackPoint
import com.dika.app.domain.tracker.TripState
import com.dika.app.domain.tracker.TripTracker
import com.dika.app.domain.calculator.BigNumberCalculator
import com.dika.app.domain.calculator.ConsumptionAggregator
import com.dika.app.domain.calculator.LiveTripBuffer
import com.dika.app.domain.calculator.OdometerConsumptionBuffer
import com.dika.app.domain.calculator.RangeAvgSource
import com.dika.app.domain.calculator.SocInterpolator
import com.dika.app.domain.calculator.RangeCalculator
import com.dika.app.domain.calculator.RangeEstimate
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.dika.app.BuildConfig
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.File
import javax.inject.Inject
import javax.inject.Named
import org.json.JSONObject
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.asr.AsrModelSpec
import com.dika.voice.asr.asrGuardFiles
import com.dika.voice.asr.asrVadGuardFiles
import com.dika.voice.models.ModelGuardRecovery
import com.dika.voice.models.ModelLoadGuard
import com.dika.voice.asr.AsrModels
import com.dika.voice.asr.ContinuousAsr
import com.dika.voice.nlu.NluParser

@AndroidEntryPoint
class TrackingService : Service(), LocationListener {

    @Inject lateinit var parsReader: ParsReader
    @Inject lateinit var vehicleWriteLogDao: com.dika.app.data.local.dao.VehicleWriteLogDao
    @Inject lateinit var tripTracker: TripTracker
    @Inject lateinit var chargeRepository: ChargeRepository
    @Inject lateinit var tripRepository: com.dika.app.data.repository.TripRepository
    @Inject lateinit var historyImporter: com.dika.app.data.local.HistoryImporter
    @Inject lateinit var settingsRepository: com.dika.app.data.repository.SettingsRepository
    @Inject lateinit var insightsManager: com.dika.app.data.remote.InsightsManager
    @Inject lateinit var automationEngine: AutomationEngine
    @Inject lateinit var networkAvailableMonitor: com.dika.app.data.automation.NetworkAvailableMonitor
    @Inject lateinit var odometerBuffer: OdometerConsumptionBuffer
    @Inject lateinit var liveTripBuffer: LiveTripBuffer
    @Inject lateinit var socInterpolator: SocInterpolator
    @Inject lateinit var rangeCalculator: RangeCalculator
    @Inject lateinit var autoserviceDetector: com.dika.app.data.charging.AutoserviceChargingDetector
    @Inject lateinit var catchUpJournal: com.dika.app.data.charging.CatchUpJournal
    @Inject lateinit var autoserviceClient: com.dika.app.data.autoservice.AutoserviceClient
    @Inject lateinit var cameraStateMonitor: com.dika.app.data.camera.CameraStateMonitor
    @Inject lateinit var adbOnDeviceClient: com.dika.app.data.autoservice.AdbOnDeviceClient
    @Inject lateinit var adbRestoreManager: com.dika.app.data.autoservice.AdbRestoreManager
    @Inject lateinit var adbRestoreSystem: com.dika.app.data.autoservice.AdbRestoreSystem
    @Inject lateinit var adbVerdictMonitor: com.dika.app.data.autoservice.AdbVerdictMonitor
    @Inject lateinit var webhookTelemetryClient: WebhookTelemetryClient
    @Inject lateinit var lastSessionRepository: com.dika.app.data.repository.LastSessionRepository
    @Inject lateinit var odometerMarks: com.dika.app.data.repository.OdometerMarks
    @Inject lateinit var sharedAdaptiveLoop: com.dika.app.data.loop.SharedAdaptiveLoop
    @Inject lateinit var tripRecorder: com.dika.app.data.trips.TripRecorder
    @Inject lateinit var tripCounterResets: com.dika.app.data.trips.TripCounterResets
    @Inject lateinit var helperBootstrap: com.dika.app.data.vehicle.HelperBootstrap
    @Inject lateinit var fidCatalogManager: FidCatalogManager
    @Inject lateinit var carProfile: com.dika.app.car.AppCarProfileSource
    @Inject lateinit var helperClient: com.dika.app.data.vehicle.HelperClient
    @Inject lateinit var motorPresence: com.dika.app.data.nativestack.MotorPresence
    @Inject lateinit var continuousAsr: com.dika.voice.asr.ContinuousAsr
    @Inject lateinit var asrLoadGuard: com.dika.voice.models.ModelLoadGuard
    @Inject lateinit var asrModels: com.dika.voice.asr.AsrModels
    @Inject lateinit var voiceModelDownloads: com.dika.app.voice.VoiceModelDownloads
    @Inject lateinit var voiceGate: com.dika.app.voice.VoiceGate
    @Inject lateinit var voiceSettings: com.dika.voice.core.VoiceSettingsRepository
    @Named("ttsLoadGuard") @Inject lateinit var ttsLoadGuard: com.dika.voice.models.ModelLoadGuard
    @Inject lateinit var ttsModelManager: com.dika.voice.tts.TtsModelManager
    @Inject lateinit var ttsEngine: com.dika.voice.tts.TtsEngine
    @Inject lateinit var mediaDuck: com.dika.voice.input.MediaDuck
    @Inject lateinit var autoVoiceDuck: com.dika.voice.input.AutoVoiceDuck
    @Inject lateinit var hudController: com.dika.app.hud.HudController
    @Inject lateinit var fidPushChannel: com.dika.app.data.push.FidPushChannel
    @Inject lateinit var blindSpotController: com.dika.app.camera.BlindSpotController
    @Inject lateinit var clusterMusicBridge: com.dika.app.media.ClusterMusicBridge
    @Inject lateinit var logRecorder: com.dika.app.diagnostics.LogRecorder
    @Inject lateinit var logUploader: com.dika.app.diagnostics.LogUploader
    @Inject lateinit var splitPreferences: com.dika.app.split.SplitPreferences
    @Inject lateinit var autoBackupScheduler: com.dika.app.data.backup.AutoBackupScheduler
    @Inject lateinit var postRestoreCheck: com.dika.app.data.backup.PostRestoreCheck
    @Inject lateinit var appStrings: com.dika.app.util.AppStrings
    @Inject lateinit var powerOffWiperArmer: com.dika.app.data.automation.PowerOffWiperArmer
    @Inject lateinit var vehicleKindMonitor: com.dika.app.data.nativestack.VehicleKindMonitor
    @Inject lateinit var carAutoTypeReader: com.dika.app.data.dtc.CarAutoTypeReader
    @Inject lateinit var counterSnapshotWriter: com.dika.app.data.trips.CounterSnapshotWriter
    @Inject lateinit var lastStateDao: com.dika.app.data.local.dao.LastStateDao
    @Inject lateinit var dashboardBackgroundStore: com.dika.app.data.car.DashboardBackgroundStore
    /** The always-on wake word: owns the mic stream, the spotter and the stock-assistant takeover. */
    @Inject lateinit var wakeWord: com.dika.app.voice.WakeWordRuntime
    /** 550: the method-level side window channel — its state rides the wake snapshot. */
    @Inject lateinit var windowMethod: com.dika.app.data.vehicle.WindowMethodChannel

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollingJob: Job? = null
    // Trigger 2 for the ADB restore: Android refuses to enable wireless debugging without a
    // Wi-Fi connection, so a Wi-Fi network appearing is the moment a blocked attempt can run.
    private var wifiRestoreCallback: ConnectivityManager.NetworkCallback? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockRenewer: WakeLockRenewer? = null
    private var locationManager: LocationManager? = null
    // Location callbacks run on their own thread, never the main looper: a vendor LocationManager
    // that throws or stalls must not take the UI thread (or the process) with it.
    private var gpsThread: HandlerThread? = null
    private var droppedGpsFixLogged = false
    private val bluetoothTracker = com.dika.app.data.automation.BluetoothConnectionTracker()

    // Widget session (ignition-on → ignition-off) — decoupled from TripTracker GPS state.
    // Primary signal: DiPars powerState ≥ 1. Fallback when powerState is unreliable:
    // tripTracker.state == DRIVING. Session closes when both are inactive for 10 sec
    // so a short powerState glitch doesn't split one physical trip into two.
    private lateinit var sessionPersistence: SessionPersistence
    @Volatile private var sessionLastActiveTs: Long = 0L
    // Odometer reading captured at session-start. current mileage - this = trip distance.
    @Volatile private var sessionStartMileageKm: Double? = null
    // Lifetime-elec reading captured at session-start. current totalElec - this =
    // trip kWh consumed. Mirrors sessionStartMileageKm: in-memory only, lazy-init
    // on first non-null sample, reset to null on session end. Process restart
    // mid-trip drops baseline so big-number falls back to lastTripAvg until the
    // next 500 m of post-restart driving (acceptable plus-minus per v2.5.2 spec).
    @Volatile private var sessionStartTotalElecKwh: Double? = null

    // Cached lastTripAvg (kWh/100km) for BigNumberCalculator. Refreshed on
    // session end and on service start. Null when no eligible trip in DB.
    @Volatile private var cachedLastTripAvg: Double? = null

    private var lastSummaryLogTs: Long = 0L
    // Last range value logged (km, rounded) — avoids flooding logcat since
    // estimate() runs on every ~3s poll tick.
    private var lastLoggedRangeKm: Int? = null
    // Last odometer logged by the hybrid range diagnostic line (once per km on hybrids).
    private var lastHybridRangeLogOdoKm: Double? = null
    @Volatile private var lastGuidanceGrantRearmTs: Long = 0L
    // One listener rebind (#325) at a time: the guidance check may come while the startup one runs.
    private val notifRebindRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    // Live charging-end detector. We track gun-connect state across polls and
    // fire runCatchUp on the connected→disconnected edge. The gun signal is
    // sourced from autoservice (system SDK) — DiPlus' chargeGunState is
    // unreliable on Leopard 3 because DiPlus often runs in reduced-payload
    // mode and omits the field entirely (v2.5.10 regression). A separate
    // counter throttles autoservice reads to once every
    // GUN_STATE_POLL_EVERY_N_TICKS ticks (~15 s at the 3-s base interval).
    // observedChargingPowerKwAbs carries the peak |power| seen during the
    // session so AC/DC classification doesn't have to fall back to the
    // kwh/hours heuristic for short sessions.
    private val gunEdgeDetector = com.dika.app.data.charging.GunStateEdgeDetector()
    // Power accumulator + lock. We guard read/compare/write so that the main
    // poll loop (peak update) cannot interleave with the edge-coroutine's
    // read-and-reset; otherwise a peak written between read and reset would
    // be silently dropped, and AC/DC classification would fall back to the
    // kwh/hours heuristic. Lock is held for microseconds — main loop is not
    // meaningfully blocked.
    private val powerLock = Any()
    private var observedChargingPowerKwAbs: Double = 0.0
    private var pollTickCount: Long = 0
    // Gates buildNotification()/nm.notify() below to actual rendered-text
    // changes instead of firing on every poll tick (buildNotification()
    // allocates a fresh PendingIntent + Builder each call).
    private var lastNotificationText: String? = null
    // Cooldown bookkeeping for the helper-daemon watchdog respawn — see shouldAttemptRespawn().
    private var lastHelperRespawnAtMs: Long = 0L
    // Prevents two pollGunStateForEdge coroutines from running concurrently.
    // Without this guard a slow autoservice read could overlap with the next
    // tick's launch, and both copies might observe the same connected→NONE
    // transition (gunEdgeDetector.onSample is not synchronized — @Volatile
    // gives visibility, not atomicity).
    private val pollGunInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    // Catch-up resolution tracking. The startup retry loop only covers ~12 s,
    // which loses the cold-boot race when autoservice warms up slower (DiLink
    // 4.0 field reports). While the last outcome is unresolved (SENTINEL /
    // UNAVAILABLE / STILL_CHARGING) we keep re-running catch-up on poll ticks —
    // a missed sleep-charge then materializes as soon as the fids warm up,
    // instead of being discarded by the odometer gate on the next ignition.
    @Volatile private var catchUpResolved = false
    private val catchUpRetryInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    // One-shot re-arm: when a live tick shows SOC strictly above the persisted
    // anchor with the gun out AFTER catch-up already resolved, the resolution
    // was based on stale data (quickboot snapshot serves yesterday's SOC as a
    // valid number → terminal NO_DELTA). Re-arm catch-up once per service
    // lifetime so the real sleep-charge materializes; once-only so a gun-less
    // live charge (Song reports gun=null) can't split one session into many.
    @Volatile private var socRearmUsed = false

    // Live telemetry to the user's webhook. Lazy: built on the first sample, after
    // Hilt has injected the clients it takes.
    private val liveTelemetrySender by lazy {
        LiveTelemetrySender(
            settingsRepository, serviceScope, autoserviceClient, vehicleKindMonitor, webhookTelemetryClient,
        )
    }

    // onStartCommand calls since onCreate, main thread only: tells the start that created the
    // service apart from repeats on a running one in the trace.
    private var startCommands = 0

    // Main thread only: stops a service that a cold boot started on a parked car.
    private val coldBootGuard = ColdBootGuard()
    private var coldBootStopIssued = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // Self-heal engines for daemon-backed grants. Lazy so they capture the service context only
    // after onCreate, and are never instantiated for callers that short-circuit before use.
    private val starGrant by lazy {
        GrantSelfHeal(
            name = "star a11y",
            isGranted = ::starServiceRunning,
            reassert = {
                reassertStarA11y(
                    sdkInt = android.os.Build.VERSION.SDK_INT,
                    daemon = { helperBootstrap.ensureRunning() && helperClient.enableAccessibilityService() },
                    // The need is read again: the owner can switch the ADB restore off while the daemon is tried.
                    stillNeeded = { starServiceNeeded(getSharedPreferences(ClusterProjectionManager.PREFS_NAME, Context.MODE_PRIVATE)) },
                    inProcess = adbRestoreSystem::enableAccessibilityServiceInProcess,
                )
            },
            // Android 10 (DiLink 3.0/4.0): a re-assert never clears AOSP Q's stuck mBindingServices
            // (field logs: 0/12 successes), and a healthy bind lands by try 2; hand over to the
            // daemon force-stop recovery after ~10 s instead of ~35 s.
            attempts = if (android.os.Build.VERSION.SDK_INT <= 29) A11Y_ATTEMPTS_ANDROID10
            else GrantSelfHeal.ATTEMPTS,
        )
    }

    private val notificationListenerGrant by lazy {
        GrantSelfHeal(
            name = "notification listener",
            isGranted = ::notificationListenerGranted,
            reassert = {
                helperBootstrap.ensureRunning() &&
                    com.dika.app.media.MediaSessionGrant.ensureGranted(helperClient)
            },
        )
    }

    private val readLogsGrant by lazy {
        GrantSelfHeal(
            name = "read logs",
            isGranted = {
                checkSelfPermission(android.Manifest.permission.READ_LOGS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            },
            reassert = { helperBootstrap.ensureRunning() && helperClient.grantReadLogs() },
        )
    }

    /** [location] paired with whether the GPS listener delivered it in this service run (true)
     *  or it is only the getLastKnownLocation() seed from start, which may predate the whole
     *  drive (false). A live fix then stays put while parked (8 m filter), so its age alone does
     *  not mean the position is wrong. Bundled into one snapshot, written whole at both call
     *  sites below, so a reader can never pair a stale point with a live flag read separately. */
    internal data class LocationFix(val location: Location, val isLive: Boolean)

    companion object {
        private const val TAG = "TrackingService"
        private const val NOTIFICATION_ID = 1
        private const val A11Y_ATTEMPTS_ANDROID10 = 2
        private const val A11Y_RECOVERY_TRACE_FLUSH_MS = 500L
        private const val VEHICLE_WRITE_LOG_KEEP = 500
        private const val CHANNEL_ID = "dika_tracking"
        // Opt-in "quiet" channel (IMPORTANCE_MIN): the mandatory foreground notification collapses
        // into the shade's silent list with no status-bar icon. Off by default - existing users keep
        // the LOW channel untouched (#86). Pref lives in the cluster_projection file next to the other
        // car/system toggles the settings screen edits.
        private const val QUIET_CHANNEL_ID = "dika_tracking_quiet"
        const val KEY_QUIET_NOTIFICATION = "quiet_notification"
        // Throttle autoservice gun-state read so we don't hit Binder/ADB on every
        // poll tick. 5 ticks ≈ 15 s — fast enough that the user sees a row
        // appear within ~half a minute of unplugging, gentle enough not to
        // contend with battery / charging snapshot reads.
        private const val GUN_STATE_POLL_EVERY_N_TICKS = 5
        // Tolerance between last "session active" tick and the current tick before we
        // consider the session closed. 10 sec survives brief powerState blips; it stays
        // short because DiLink dies almost instantly at ignition-off (onSessionEnd rarely
        // fires), so reconcileStaleOpenSession promotes the stale pending after this idle.
        // HistoryImporter reconciles with the same value.
        internal const val SESSION_IDLE_CLOSE_MS = 10_000L
        // Throttle for the periodic INFO summary so logcat doesn't get flooded.
        private const val SUMMARY_LOG_INTERVAL_MS = 60_000L
        // Guidance-active re-arm of the notification-listener grant: one 6×5 s
        // self-heal run per 10 min at most, so a permanently-failing grant can't
        // hammer the daemon for a whole trip.
        private const val GUIDANCE_GRANT_REARM_MS = 600_000L
        // After a listener rebind (#325): when to look whether the framework bound it.
        private const val NOTIF_REBIND_RECHECK_MS = 5_000L
        // Wake-state auto-report beat: the wake loop's own flips (takeover landed, first frame,
        // coexistence verdict) are not flows the service subscribes to, so the snapshot re-fires on
        // this tick as well as on a profile publication or a switch. Uploads stay keyed on the state.
        private const val WAKE_STATE_TICK_MS = 60_000L

        /** Per process, not per service instance: MAX_ATTEMPTS counts this process's rebinds (#325). */
        @Volatile private var notifListenerRebinder: com.dika.app.media.NotificationListenerRebinder? = null
        // Resuming a log recording interrupted by ignition-off: a couple of retries
        // cover the storage mount lagging the service start, then we stop trying.
        private const val LOG_RESUME_ATTEMPTS = 3
        private const val LOG_RESUME_RETRY_DELAY_MS = 20_000L
        // Startup catch-up retries while the autoservice SOC fid is still
        // sentinel/unavailable during the cold-start window. 4 extra tries × 3 s
        // ≈ 12 s of grace before giving up — enough for the fid cache to warm so
        // a real sleep-charge isn't lost to a transient cold read.
        private const val AUTOSERVICE_CATCHUP_MAX_RETRIES = 4
        private const val AUTOSERVICE_CATCHUP_RETRY_DELAY_MS = 3_000L
        // Tick-driven catch-up retry while unresolved. 10 ticks ≈ 30 s at the
        // 3-s base interval — each retry costs ~8 Binder/ADB reads, so keep it
        // an order of magnitude rarer than the shared loop itself.
        private const val CATCHUP_RETRY_EVERY_N_TICKS = 10
        // Helper-daemon watchdog: how often (in poll ticks) to call helperBootstrap.isHealthy().
        // isHealthy() is a cheap binder ping, so this can run far more often than a respawn would
        // ever be attempted; at the ~1-2s adaptive tick this is roughly 30-60s.
        private const val HELPER_HEALTH_CHECK_EVERY_N_TICKS = 30L
        // Minimum gap between two ensureRunning() respawn attempts from the watchdog.
        // ensureRunning() is expensive (Mutex-serialized kill rounds + a 15x200ms poll against a
        // dead socket) — field incident 2026-07-05 saw 26 respawn bails in 2 minutes hammering a
        // stale ADB socket.
        private const val HELPER_RESPAWN_COOLDOWN_MS = 60_000L

        /** Pure cooldown gate for the watchdog respawn below — internal (not private) so
         *  WatchdogGateTest can exercise it directly without touching Android. */
        internal fun shouldAttemptRespawn(nowMs: Long, lastAttemptMs: Long): Boolean =
            nowMs - lastAttemptMs >= HELPER_RESPAWN_COOLDOWN_MS

        /**
         * The pushed fields [applyPushEvent] re-evaluates the automation rules on, straight
         * off the event. They are the discrete state a rule triggers on — gear, doors,
         * windows, lights, belts, occupancy — where waiting for the next poll tick means a
         * rule firing up to a whole PARKED tick (5 s) late: P→R happens standing still, so
         * the loop is at its slowest exactly when a reverse-gear rule must act now.
         *
         * Continuous readings (speed, power, soc, temps, currents, mileage) stay out: they
         * push constantly and their rules are threshold-based, so the poll tick is timely
         * enough for them. Every name here is a field FidPushApplier patches (pinned by
         * TrackingServicePushEvaluateTest, hence internal) and one a rule can trigger on —
         * a field AutomationEngine.getParamValue does not read would only cost an evaluate
         * that no rule can act on.
         */
        internal val PUSH_EVALUATE_FIELDS: Set<String> = setOf(
            "gear", "turnSignal", "powerState", "workMode", "driveModeTarget", "cruiseMode",
            "doorFL", "doorFR", "doorRL", "doorRR",
            "windowFL", "windowFR", "windowRL", "windowRR",
            "sunroof", "trunk", "hood", "lockFL",
            "seatbeltFL", "seatbeltFR", "seatbeltRL", "seatbeltRM", "seatbeltRR",
            "occupancyFL", "occupancyFR", "occupancyRL", "occupancyRM", "occupancyRR",
            "acStatus", "acCirc", "lightLow", "drl", "lightLevel",
            "keyBatteryStatus",
        )

        private val _lastData = MutableStateFlow<DiParsData?>(null)
        val lastData: StateFlow<DiParsData?> = _lastData

        /** Wall-clock of the last [lastData] update (0 = never). The snapshot itself carries no
         *  timestamp and is never cleared on transport loss, so consumers that voice it to the
         *  driver (agent get_vehicle_state) need this to tell fresh data from stale. */
        @Volatile var lastDataAtMs: Long = 0L
            private set

        /**
         * The last polled snapshot with its measurement time, as one object: what a speed gate
         * that needs to know the age of its data reads. Push patches do not touch it.
         */
        @Volatile var lastSample: com.dika.app.data.loop.TimedSnapshot? = null
            private set

        private val _lastRangeKm = MutableStateFlow<Double?>(null)
        val lastRangeKm: StateFlow<Double?> = _lastRangeKm

        /** Live trip distance (current odometer - session-start odometer). Null when idle or data unready. */
        private val _tripDistanceKm = MutableStateFlow<Double?>(null)
        val tripDistanceKm: StateFlow<Double?> = _tripDistanceKm

        /** Live trip energy (current totalElec minus session-start totalElec), kWh.
         *  Null when idle, data unready or during a BMS recalibration tick. */
        private val _tripKwhConsumed = MutableStateFlow<Double?>(null)
        val tripKwhConsumed: StateFlow<Double?> = _tripKwhConsumed

        private val _lastLocation = MutableStateFlow<Location?>(null)
        val lastLocation: StateFlow<Location?> = _lastLocation

        @Volatile internal var lastLocationFix: LocationFix? = null
            private set

        /** The fixes of the last minutes, for the voice agent's direction of travel. */
        internal val recentTrack = RecentTrack()

        // GPS fix older than this is not forwarded to the webhook: a stale coordinate would
        // pin the car marker to an old position, which is worse than sending none.
        private const val TELEMETRY_LOCATION_FRESH_MS = 60_000L

        /** Webhook GPS opt-in gate: toggle ON + fix no older than [TELEMETRY_LOCATION_FRESH_MS]. */
        internal fun locationForTelemetry(enabled: Boolean, location: Location?, nowMs: Long): Location? {
            if (!enabled) return null
            return location?.takeIf { it.time in (nowMs - TELEMETRY_LOCATION_FRESH_MS)..nowMs }
        }

        /**
         * Current widget-session anchor (epoch millis of ignition-on), or null when
         * the vehicle is idle. Consumers: widget duration, ConsumptionAggregator,
         * AutomationEngine.fireOncePerTrip.
         */
        private val _sessionStartedAt = MutableStateFlow<Long?>(null)
        val sessionStartedAt: StateFlow<Long?> = _sessionStartedAt

        /** True when the live odometer/energy baseline covers the entire current session:
         *  set to true on fresh session start and on restart when both baselines are
         *  recovered from SessionPersistence; false when the baselines could not be
         *  restored (process killed before the first persist tick). When false, the trip
         *  counter suppresses km/kWh live contribution to avoid an unknown-window gap. */
        private val _liveWholeSession = MutableStateFlow(true)
        val liveWholeSession: StateFlow<Boolean> = _liveWholeSession

        /** Initial live-coverage decision at service (re)start.
         *  @param restoredBaselinesOk null when there was no valid persisted session,
         *  otherwise whether BOTH odometer/energy baselines were restored with it.
         *  @param retainedAnchor true when a session anchor survived in the companion
         *  from a previous service instance of the same process. Such a session has
         *  empty instance baselines, so its coverage is degraded unless proven whole. */
        internal fun computeInitialCoverage(
            restoredBaselinesOk: Boolean?,
            retainedAnchor: Boolean,
        ): Boolean = when {
            restoredBaselinesOk != null -> restoredBaselinesOk
            retainedAnchor -> false
            else -> true
        }

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning

        private val _vehicleDataConnected = MutableStateFlow(true)
        val vehicleDataConnected: StateFlow<Boolean> = _vehicleDataConnected

        /**
         * True while the BYD built-in camera surface (`com.byd.avc`) is in
         * foreground — covers reverse, slow-forward auto-pop, 360° button and
         * the parking app. Widget hides itself while this is true so the camera
         * UI is never occluded.
         */
        private val _cameraActive = MutableStateFlow(false)
        val cameraActive: StateFlow<Boolean> = _cameraActive

        /** Raw foreground package — widget hides itself in the user-picked apps. */
        private val _foregroundPackage = MutableStateFlow<String?>(null)
        val foregroundPackage: StateFlow<String?> = _foregroundPackage

        // Live reference to the running service so the floating widget can reach
        // the singleton AutomationEngine without binding. Mirrors how widget data
        // flows out through this companion. Set in onCreate, cleared in onDestroy.
        @Volatile private var instance: TrackingService? = null

        /**
         * Widget → engine bridge. Runs button N's rules through the live engine on
         * the service scope and reports the matched-rule count (0 ⇒ caller shows the
         * "no rules for button N" toast). No running service ⇒ onResult(0), fail-soft.
         * onResult may be invoked off the main thread; callers marshal UI work.
         */
        fun fireAutomationButton(buttonId: Int, onResult: (matched: Int) -> Unit) {
            val svc = instance
            if (svc == null) {
                onResult(0)
                return
            }
            svc.serviceScope.launch {
                val matched = try {
                    svc.automationEngine.onButtonPress(buttonId)
                } catch (e: Exception) {
                    Log.w(TAG, "fireAutomationButton failed: ${e.message}")
                    0
                }
                onResult(matched)
            }
        }

        /**
         * A11y key filter → engine bridge for a steering-wheel key bound to a rule.
         * Same shape as [fireAutomationButton]; matched count is diagnostics only
         * (the key was already consumed by the time the rules run).
         */
        fun fireSteeringKey(
            keyCode: Int,
            cause: Long,
            double: Boolean = false,
            onResult: (matched: Int) -> Unit,
        ) {
            val svc = instance
            if (svc == null) {
                onResult(0)
                return
            }
            // The key press is the cause of every rule line the engine traces for it.
            svc.serviceScope.launch(Trace.causedBy(cause)) {
                val matched = try {
                    svc.automationEngine.onSteeringKeyPress(keyCode, double = double)
                } catch (e: Exception) {
                    Log.w(TAG, "fireSteeringKey failed: ${e.message}")
                    0
                }
                onResult(matched)
            }
        }

        /**
         * Synchronous "is this steering-wheel key bound to an enabled rule?" — answered
         * off the engine's cached keycode set, so it is safe on the key-event path. No
         * running service ⇒ false, and the key passes through to its native function.
         */
        fun steeringKeyAssigned(keyCode: Int): Boolean =
            instance?.automationEngine?.steeringKeyCodes?.value?.contains(keyCode) == true

        /**
         * Synchronous "is this steering-wheel key bound to an enabled double-press rule?"
         * Answered off the engine's cached double-press keycode set on the key-event path (#451).
         */
        fun steeringKeyHasDouble(keyCode: Int): Boolean =
            instance?.automationEngine?.steeringKeyDoubleCodes?.value?.contains(keyCode) == true

        /** [trigger] names the entry point for the trace (see [AutostartTrace]). */
        fun start(context: Context, trigger: String, coldBoot: Boolean = false) {
            val intent = Intent(context, TrackingService::class.java)
                .putExtra(AutostartTrace.EXTRA_TRIGGER, trigger)
            if (coldBoot) intent.putExtra(AutostartTrace.KEY_COLD_BOOT, true)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TrackingService::class.java))
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "onCreate: starting TrackingService")
        Trace.event(TraceArea.APP, "service-start")
        com.dika.app.platform.LegacyHeadUnit.noteServiceStart()
        ChainLog.append(this, "TrackingService onCreate")
        createNotificationChannel()
        startForeground(
            NOTIFICATION_ID,
            buildNotification(appStrings.get(R.string.service_foreground_content_starting)),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
        )
        ChainLog.append(this, "startForeground OK")
        acquireWakeLock()
        // 554: the watchdog protects the SERVICE, and only service deaths may strike — the daemon
        // announce keeps spawning service-less processes whose idle-out is not a crash.
        com.dika.app.diagnostics.BootScribe.onServiceStart(this)
        // BootScribe crash-loop insurance: surviving this long clears the strike, so voice comes
        // back on the next start; dying earlier arms the skip once it repeats.
        serviceScope.launch {
            while (isActive) {
                delay(10_000L)
                com.dika.app.diagnostics.BootScribe.noteAlive(this@TrackingService)
            }
        }
        serviceScope.launch {
            kotlinx.coroutines.delay(com.dika.app.diagnostics.BootScribe.stableDelayMs())
            com.dika.app.diagnostics.BootScribe.markStable(this@TrackingService)
            postWakeSnapshot()
        }
        // Auto wake-state report (owner ask 2026-12-20): "迪卡听不见" must be diagnosable without the
        // UI or a stick. One snapshot at stability was not enough (RAGJ76, 2026-12-21): the car
        // profile publishes LATER than the 120 s mark — autoType and the powertrain verdict arrive
        // with the fid catalog — so the only report on the site read `profile=-
        // windows=FID_POSITION` next to a block that had already applied, and a switch the driver
        // flips after boot never reached us at all. The same snapshot now re-fires on a state change.
        serviceScope.launch { reportWakeState() }
        startLocationUpdates()
        registerWifiRestoreCallback()
        // HUD output resumes with the service on cars where the user enabled it.
        hudController.startIfEnabled()
        // Rule journal retention: 30 days, 2000 rows.
        serviceScope.launch { automationEngine.pruneJournal() }
        // Vehicle write audit rows: the newest 500 (the dump shows 40), nothing else bounds them.
        serviceScope.launch {
            runCatching { vehicleWriteLogDao.trimTo(VEHICLE_WRITE_LOG_KEEP) }
                .onSuccess { if (it > 0) Log.i(TAG, "vehicle_write_log trimmed: $it rows") }
                .onFailure { Log.w(TAG, "vehicle_write_log trim failed: ${it.javaClass.simpleName}") }
        }

        // A daemon can be spawned by any ensureRunning() caller (GrantSelfHeal reassert, Settings,
        // cluster) after the startup resolve already failed with "daemon unreachable" — crazyhack's
        // Song Plus, build 456. The binder arrival is the one signal every spawn path shares.
        // installOnAccepted, not a plain assignment: a re-announce may have started this very
        // process and been accepted before the service existed, and every later broadcast is
        // rejected as already_held — the daemon would never learn we hold it.
        HelperBinderHolder.installOnAccepted {
            // A binder that lands while a spawn failure is on record is a late arrival: the
            // poll window gave up on this daemon, the token stayed armed and the broadcast
            // was adopted anyway. Drop the failure so the dump stops naming DAEMON_SILENT
            // next to a healthy daemon.
            if (helperBootstrap.lastSpawnFailure() != null) {
                Log.i(TAG, "helper binder arrived after spawn window; adopted")
                helperBootstrap.clearLastSpawnFailure()
            }
            if (fidCatalogManager.resolvePending) {
                Log.i(TAG, "fid resolve: daemon binder arrived, retrying")
                resolveFidCatalog()
            }
            // A binder that just arrived carries no subscription yet: the daemon clears its
            // listener table when it dies, and a fresh one starts empty.
            serviceScope.launch { fidPushChannel.resubscribe("binder accepted") { fidCatalogManager.catalog } }
            // An off call of the firmware voice duck that found no daemon lands now (#353).
            runCatching { autoVoiceDuck.recoverStuck() }
            // A daemon that just arrived can also apply the background-run allow for our package.
            serviceScope.launch { runCatching { ensureBackgroundExecutionGrant() } }
            // targetSdk 34: shared-storage File paths and the Android 12 Bluetooth permission are
            // self-granted the same way once the daemon is up.
            serviceScope.launch { runCatching { ensureAllFilesAccessGrant() } }
            serviceScope.launch { runCatching { ensureBluetoothConnectGrant() } }
            // Tell the daemon we hold its binder so it stops re-announcing it (#64/#148).
            // Must not block the receiver thread — registerClient is a binder transact.
            serviceScope.launch { helperClient.registerClient() }
            // The daemon arrived after the startup reconcile (or after a reboot re-enabled the
            // stock assistant): assert the stored native-assistant choice now that we can talk.
            serviceScope.launch { runCatching { reconcileNativeAssistant() } }
            // A fresh daemon carries no assistant guard: its death callback is what brings the stock
            // voice back if DiKa dies mid-listen, and that flag lives in daemon memory only.
            wakeWord.rearm()
            // Refresh the ADB verdict immediately on late broadcast binder arrival (DiLink 3.0 /
            // trinket after DAEMON_SILENT) instead of waiting for the 30-tick watchdog.
            serviceScope.launch { runCatching { adbVerdictMonitor.recompute() } }
        }
        fidCatalogManager.onAddressesUpdated = {
            serviceScope.launch {
                fidPushChannel.resubscribe("tyre fallback") { fidCatalogManager.catalog }
            }
        }
        startFidResolveRetryTimer()

        // Reset the live trip-distance companion flow — stale value from a prior
        // service instance in the same process must not leak to the widget before
        // the first polling tick overwrites it.
        _tripDistanceKm.value = null
        _tripKwhConsumed.value = null

        // Restore widget session anchor if the process was killed mid-trip.
        // Aggregator will resume cumulative mode on its first post-restart tick
        // as long as the session is still live (powerState >= 1 within grace window).
        var restoredBaselinesOk: Boolean? = null
        sessionPersistence = SessionPersistence(this)
        val restored = sessionPersistence.load()
        if (restored != null) {
            val nowMs = System.currentTimeMillis()
            if (restored.isStale(nowMs, SESSION_IDLE_CLOSE_MS)) {
                // Process was killed inside the SESSION_IDLE_CLOSE_MS window before idle-close
                // could fire. Without this guard the next start would render
                // (now - old sessionStartedAt) as "11 ч 43 мин" trip time.
                val idleFor = (nowMs - restored.lastActiveTs) / 1000
                Log.i(TAG, "Discarded stale session: startedAt=${restored.sessionStartedAt}, " +
                    "idleFor=${idleFor}s (>= ${SESSION_IDLE_CLOSE_MS / 1000}s)")
                sessionPersistence.clear()
                // Also clear the companion anchor: it is just as stale as the persisted one.
                _sessionStartedAt.value = null
            } else {
                _sessionStartedAt.value = restored.sessionStartedAt
                sessionLastActiveTs = restored.lastActiveTs
                // Restore live-trip baselines so the delta still covers the whole session.
                // If both are available the baseline window is intact (liveWholeSession=true).
                // If either is missing (process killed before the first baseline persist)
                // the window has a gap and km/kWh live contribution is suppressed.
                sessionStartMileageKm = restored.mileageStartKm
                sessionStartTotalElecKwh = restored.elecStartKwh
                val baselinesOk = restored.mileageStartKm != null && restored.elecStartKwh != null
                restoredBaselinesOk = baselinesOk
                Log.i(TAG, "Restored session: startedAt=${restored.sessionStartedAt}, " +
                    "lastActiveTs=${restored.lastActiveTs}, baselinesOk=$baselinesOk")
            }
        }
        // Compute the coverage flag deterministically across all three paths:
        //   valid restore   -> baselinesOk
        //   stale/null restore with retained companion anchor -> false (degraded)
        //   no restore, no retained anchor -> true (fresh session on next ignition-on)
        _liveWholeSession.value = computeInitialCoverage(
            restoredBaselinesOk,
            retainedAnchor = _sessionStartedAt.value != null && restoredBaselinesOk == null,
        )

        // Finalize a driving session left open by a hard power-cut at ignition-off
        // (the head unit dies before the 10-sec idle-close can fire onSessionEnd),
        // so its last live SOC still becomes a trip bookmark. No-op when there is
        // no open session, or when it is still live (brief mid-drive restart).
        lastSessionRepository.reconcileStaleOpenSession(
            System.currentTimeMillis(), SESSION_IDLE_CLOSE_MS)

        // v2.4.8: clear odometer buffers poisoned by the startup-race that
        // shipped in v2.4.5–v2.4.7 (DiPars returned Mileage:0 on first poll
        // and the zero row stuck around, blocking every later real reading
        // as a "jump > 100 km"). Safe no-op once buffer is healthy.
        serviceScope.launch {
            val cleared = odometerBuffer.cleanupCorruptStartupRows()
            if (cleared > 0) {
                Log.i(TAG, "Cleared $cleared corrupt odometer-buffer row(s) (legacy startup-race)")
            }
        }

        // Recover media volume left stuck at the duck level by a process death mid
        // voice session (restore state used to live only in process memory).
        runCatching { mediaDuck.restoreStuckDuck() }

        // Refresh cached last-trip-avg so the widget's parking-mode big-number is
        // ready before the first DiPars tick lands.
        serviceScope.launch {
            cachedLastTripAvg = tripRepository.getLastTripAvgConsumption()
            Log.d(TAG, "Initial cachedLastTripAvg on service start: $cachedLastTripAvg")
        }

        // Bootstrap the native helper daemon BEFORE polling so the first write
        // (automation rule, remote command) reaches a live dika_helper binder service.
        // Fire-and-forget — reads via autoservice don't depend on the daemon, so
        // a slow / failed bootstrap must not block trip recording or dashboard.
        // Writes that race the bootstrap fail-soft via VehicleApi.HelperUnreachable.
        serviceScope.launch {
            try {
                val ok = helperBootstrap.ensureRunning()
                Log.i(TAG, "HelperBootstrap.ensureRunning → $ok")
                // Time zone lock (#379): re-assert auto_time_zone=0 if the user turned it on.
                if (ok) {
                    runCatching {
                        com.dika.app.data.settings.TimezoneLock.create(this@TrackingService, helperClient).onServiceStart()
                    }.onFailure { Log.w(TAG, "TimezoneLock: service start failed: ${it.message}") }
                }
                // First start after a backup restore: re-grant the overlay through the daemon
                // that is now up, report the rest to the dialog in MainActivity.
                serviceScope.launch {
                    try {
                        postRestoreCheck.runIfPending()
                    } catch (e: Exception) {
                        Log.w(TAG, "PostRestore: check failed: ${e.message}")
                    }
                }
                adbVerdictMonitor.recompute()
                if (ok) runCatching { ensureBackgroundExecutionGrant() }
                if (ok) runCatching { ensureAllFilesAccessGrant() }
                if (ok) runCatching { ensureBluetoothConnectGrant() }
                ChainLog.append(this@TrackingService, "Helper daemon: ${if (ok) "alive" else "unreachable"}")
                // Companion of restoreStuckDuck() above (#353): turn the firmware voice duck off
                // if a process died with it on. Needs the daemon, hence here; without an answer
                // the duck retries, and so does every later daemon arrival.
                runCatching { autoVoiceDuck.recoverStuck() }
                // Not gated on ok: a cached catalog resolves over the ADB read path without the
                // daemon, and without one the call just returns and the respawn path retries.
                resolveFidCatalog()
                // Reconcile the native-assistant package state with the toggle in BOTH
                // directions once the daemon is live, so a drift self-heals. An earlier
                // enable/disable can silently miss the daemon (bootstrap race, or the daemon
                // wasn't up yet when the toggle was flipped in Settings), leaving the pm
                // enabled-state disagreeing with the stored choice. The old code only ever
                // re-applied the *disable*, so a stuck-disabled state (toggle OFF but packages
                // DISABLED_USER) never recovered. Now we assert the stored choice both ways.
                // Only touch packages the user explicitly chose for (pref written at least
                // once) — a fresh install that never toggled leaves the BYD default alone.
                // The effect is visible after the next boot: the assistant is a boot-bound
                // system service, so runtime enable/disable only takes hold on reload (this is
                // why the Settings toggle warns about a required head-unit restart).
                // Chained after ensureRunning() (not a separate coroutine) so it cannot race
                // an unregistered binder on cold start.
                if (ok) {
                    reconcileNativeAssistant()
                }
                // Power down a cluster compositor left "on" by a car shutdown mid-projection —
                // otherwise the cluster boots black (projection mode, nobody drawing). Runs even
                // when the bootstrap above failed: it retries ensureRunning itself, and on failure
                // keeps the marker so the next service start tries again.
                com.dika.app.cluster.ClusterProjectionManager.recoverStaleCompositor(
                    this@TrackingService, helperClient, helperBootstrap)
                com.dika.app.cluster.ClusterProjectionManager.recoverStaleDirectTask(
                    this@TrackingService, helperClient, helperBootstrap)
                // Factory-restore self-heal: with the VD transport pref, re-assert the freeform
                // flag to 0 at service start - covers a flip whose write failed (daemon down)
                // and cars where project() never reaches its own write (no cluster display).
                com.dika.app.cluster.ClusterProjectionManager.realignFreeformFlag(
                    this@TrackingService, helperClient, helperBootstrap)
            } catch (e: Exception) {
                Log.w(TAG, "HelperBootstrap.ensureRunning failed: ${e.message}")
                ChainLog.append(this@TrackingService, "Helper bootstrap failed: ${e.message}")
            } finally {
                powerOffWiperArmer.bootstrapAttempted()
            }
        }

        // Pre-warm the GigaAM recognizer (Task 5): building it now, off the main thread, means
        // the first PTT's transcribe() doesn't pay the ~1 s cold model-load cost before the mic
        // starts recording (historically ~1.3 s for v3; field defect: first words swallowed).
        // Fire-and-forget, gated on the voice toggle so we don't load the model for drivers who
        // never enabled voice.
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                val voiceLang = com.dika.voice.core.VoiceLanguage.fromCode(voiceSettings.current().language.value)
                val spec = asrModels.runnableSpec(voiceLang)
                val selectedManager = asrModels.manager(spec)
                val vadManager = asrModels.vadManager()
                // The assistant is on from the first launch, so the files that make it able to hear
                // have to arrive without the owner asking for them. Gated on Wi-Fi: 74 MB is not a
                // transfer to start on the head unit's cellular link, where it hits their data plan.
                voiceModelDownloads.autoProvision(voiceLang, onWifi())
                // A tripped guard means the last ASR model loads did not finish: a corrupt .onnx
                // aborting the process from native code (SIGABRT, no Java exception), or just a
                // process kill mid-load. The files are checked against their known-good hashes
                // and deleted only when that check says they are bad (ModelGuardRecovery).
                var outcome = ModelGuardRecovery.Outcome.NOT_TRIPPED
                if (asrLoadGuard.isTripped()) {
                    val journal = getSharedPreferences(
                        ModelGuardRecovery.PREFS_NAME, Context.MODE_PRIVATE,
                    )
                    val recoverySpec = if (asrLoadGuard.isRecognizerTripped()) {
                        asrLoadGuard.lastRecognizerSpecId()
                            ?.let(com.dika.voice.asr.AsrModelSpec::byId) ?: spec
                    } else {
                        null
                    }
                    val recoveryManager = recoverySpec?.let { asrModels.manager(it) }
                    val recovery = if (recoveryManager != null) {
                        ModelGuardRecovery(asrLoadGuard, asrGuardFiles(recoveryManager), journal)
                    } else {
                        ModelGuardRecovery(asrLoadGuard, asrVadGuardFiles(vadManager), journal)
                    }
                    outcome = recovery.run()
                    Log.w(TAG, "ASR load guard tripped: $outcome (spec=${recoverySpec?.id ?: "vad"})")
                    Trace.event(TraceArea.VOICE, "asr-guard", "outcome" to outcome.name.lowercase())
                }
                val keptMark = (selectedManager?.unverifiedKeptBefore() == true) || vadManager.vadUnverifiedKeptBefore()
                if (!ModelGuardRecovery.warmUpAtStart(outcome, keptMark)) {
                    Log.i(TAG, "ASR pre-warm skipped: outcome=$outcome kept_mark=$keptMark, loads on the first voice press")
                    return@runCatching
                }
                // 555 (owner instruction after the Dec-19 155 MB warm-up deaths): a guard that never
                // tripped proves nothing about the files — the first native abort of a bad .onnx is
                // exactly what killed those boots. Pre-warm only after the model hashes say INTACT;
                // unverified models then load on the first voice press, where a failure is a
                // reported empty answer instead of a dead app. A recovery run already verified.
                //
                // The check is what the driver used to pay for with the first press: reading every
                // SHA-256 on this path cost `warm-wait ms=3939..6298` on the Song Pro (2026-12-23) while
                // the recognition itself runs in 93 ms. A stamp still matching the bytes it was written
                // from means the hashes cannot have started to disagree, so the read runs only when a
                // stamp says otherwise — and a recovery run has just done it, so it is skipped there.
                val stamps = if (outcome == ModelGuardRecovery.Outcome.NOT_TRIPPED) {
                    listOfNotNull(selectedManager?.preflightRecognizer(), vadManager.preflightVad())
                } else {
                    emptyList()
                }
                if (voiceGate.isEnabled() &&
                    !com.dika.app.diagnostics.BootScribe.voiceSkipped(this@TrackingService)
                ) {
                    val read = com.dika.voice.asr.prewarmAsr(
                        verdicts = stamps,
                        verify = {
                            val recognizerIntact = selectedManager == null ||
                                selectedManager.verifyIntegrity() == com.dika.voice.models.ModelIntegrity.INTACT
                            val vadIntact = vadManager.verifyVadIntegrity() ==
                                com.dika.voice.models.ModelIntegrity.INTACT
                            if (!recognizerIntact || !vadIntact) {
                                Log.i(TAG, "ASR pre-warm deferred: integrity unverified " +
                                    "(recognizer=$recognizerIntact vad=$vadIntact), loads on the first voice press")
                            }
                            recognizerIntact && vadIntact
                        },
                        load = {
                            // 555: the stage brackets the native model load, so a silent death here is
                            // still recognised as a voice-startup crash by BootScribe's next start.
                            BootScribe.noteStage(this@TrackingService, BootScribe.Stage.ASR_WARM)
                            try {
                                continuousAsr.warmUp()
                                com.dika.voice.nlu.NluParser.warmUp(voiceLang)
                            } finally {
                                BootScribe.noteStage(this@TrackingService, BootScribe.Stage.ASR_READY)
                            }
                        },
                    )
                    // Attribution the single warm-wait number never gave: whether the wait was the disk
                    // read or the native load, and what the stamps said about it.
                    Trace.event(
                        TraceArea.VOICE, "asr-prewarm",
                        "stamp" to stamps.joinToString("-") { it.name.lowercase() }.ifEmpty { "recovered" },
                        "verify_ms" to read.verifyMs,
                        "load_ms" to read.loadMs,
                    )
                }
            }
            // TTS guard: symmetric check in its own runCatching so ASR path is unaffected.
            runCatching {
                if (ttsLoadGuard.isTripped()) {
                    // 556: never wipe a good voice just because the car killed the process mid-load.
                    // Same hashes-before-delete recovery as the recognizer; only a real mismatch
                    // deletes the archive, an unverifiable install is kept once and then judged.
                    val config = voiceSettings.current()
                    val voiceId = config.offlineVoiceId
                        ?: com.dika.voice.tts.TtsVoiceCatalog.defaultFor(
                            com.dika.voice.core.VoiceLanguage.fromCode(config.language.value),
                        ).id
                    val voice = com.dika.voice.tts.TtsVoiceCatalog.byId(voiceId)
                    val outcome = ModelGuardRecovery(
                        ttsLoadGuard,
                        ttsModelManager.guardFiles(voice),
                        getSharedPreferences(ModelGuardRecovery.TTS_PREFS_NAME, Context.MODE_PRIVATE),
                    ).run()
                    Log.w(TAG, "TTS load guard tripped: $outcome (voice=${voice.id})")
                    Trace.event(TraceArea.VOICE, "tts-guard", "outcome" to outcome.name.lowercase())
                } else if (voiceGate.isEnabled() && voiceGate.ttsEnabled() &&
                    !com.dika.app.diagnostics.BootScribe.voiceSkipped(this@TrackingService)
                ) {
                    // Same pre-warm reasoning as the recognizer above: creating the synthesis
                    // engine now, off the main thread, keeps the first reply from waiting on the
                    // model load. Gated on both toggles so a driver who never speaks (or muted
                    // the replies) does not pay the memory.
                    BootScribe.noteStage(this@TrackingService, BootScribe.Stage.TTS_WARM)
                    try {
                        ttsEngine.warmUp()
                    } finally {
                        BootScribe.noteStage(this@TrackingService, BootScribe.Stage.TTS_READY)
                    }
                }
            }
        }

        // Keep steering-wheel star control bound across boot and every wake. The bind can lose the
        // boot-time race, so we verify-and-retry here (in its own coroutine, independent of the
        // helper bootstrap above) and re-run on every SCREEN_ON / USER_PRESENT.
        serviceScope.launch { ensureStarServiceRunning("startup") }
        serviceScope.launch { notificationListenerGrant.ensure("startup") }
        // READ_LOGS lands in this process' gids only on the NEXT app start, so granting early
        // (service start, not first recorder use) minimizes the window where the log recorder
        // still cannot see the helper daemon's lines.
        serviceScope.launch { readLogsGrant.ensure("startup") }
        // A recording the user started before ignition-off continues into the same
        // file, so the startup itself (launch automations, steering-wheel keys) is
        // in the log the user sends us.
        serviceScope.launch {
            // Retried while nothing is recording: this early the storage holding the
            // log may still be unmounted, and a resumed logcat can die right away
            // when the READ_LOGS grant above has not landed yet.
            repeat(LOG_RESUME_ATTEMPTS) { attempt ->
                if (attempt > 0) delay(LOG_RESUME_RETRY_DELAY_MS)
                if (!logRecorder.state.value.isRecording && logRecorder.resumeIfPending()) {
                    Log.i(TAG, "log recording resumed: ${logRecorder.state.value.filePath}")
                }
            }
        }
        registerScreenWakeReceiver()

        // Start the network monitor BEFORE polling so the first evaluate() tick
        // already has access to the latest VALIDATED edge state.
        networkAvailableMonitor.start()
        bluetoothTracker.start(this)
        automationEngine.connectedBtAddresses = { bluetoothTracker.addresses() }
        // The power-off wiper raise: keeps the helper daemon armed while the car is on (it raises
        // the wipers itself at the power-off, when this process is already killed).
        serviceScope.launch { powerOffWiperArmer.run() }
        // A log recording that ends for good goes to debug.cosvast.com when auto-upload is on.
        serviceScope.launch { logUploader.run() }
        // Car type (EV / DM-i hybrid): cache first, then a read round; the poll tick continues it.
        serviceScope.launch { vehicleKindMonitor.onServiceStart(System.currentTimeMillis()) }
        // Car model code (AutoType): read once per process, logged for the DTC descriptions
        // and cached for the dashboard car visual.
        serviceScope.launch {
            carAutoTypeReader.read()?.let { code ->
                dashboardBackgroundStore.onAutoTypeDetected(code)
            }
        }
        // Retry AutoType once the ADB helper channel reports OK if the startup read ran before
        // the daemon was ready; DashboardBackgroundStore observes the profile identity directly.
        serviceScope.launch {
            adbVerdictMonitor.verdict.collect { verdict ->
                if (verdict == com.dika.app.data.autoservice.AdbVerdict.OK &&
                    carProfile.profile.identity.autoType == null
                ) {
                    carAutoTypeReader.read()
                }
            }
        }
        // A configuration block matched after the catalog was already resolved (autoType or
        // powertrain arrive later) may change the TPMS source; let the resolver apply it.
        serviceScope.launch {
            carProfile.updates
                .map { it.strategies.tpms }
                .distinctUntilChanged()
                .collect { fidCatalogManager.reapplyTpmsStrategyIfNeeded() }
        }
        startPolling()
        startCameraMonitor()
        // Pushed fid values are laid into the live snapshot as they arrive; the poll above is
        // untouched and stays the source of truth.
        serviceScope.launch { fidPushChannel.events.collect { applyPushEvent(it) } }
        // Blind-spot pipeline: idle until the poll below reports the car near the speed
        // threshold, and only when the feature is switched on (default off).
        blindSpotController.start(serviceScope)
        // Cluster music card: mirrors Yandex music the stock controller leaves blank.
        clusterMusicBridge.start(serviceScope) { reason -> notificationListenerGrant.ensure(reason) }
        // The wake word listens for the service's whole life, holding the stock assistant down while it
        // does; its own gates (switch, model, ignition, takeover) decide whether that is actually on.
        // Adopt a leftover system-disabled assistant first, so the loop's handback does not re-enable it.
        serviceScope.launch { runCatching { adoptNativeAssistantIfDisabled() } }
        BootScribe.noteStage(this, BootScribe.Stage.WAKE_START)
        wakeWord.start(serviceScope)
        // #325: an approved listener the framework never bound after a car start. Healthy starts
        // bind within ~10 s, so this one check does nothing on them.
        serviceScope.launch {
            delay(com.dika.app.media.NotificationListenerHealth.GRACE_MS)
            checkNotificationListenerBinding("startup")
        }
        instance = this
        _isRunning.value = true
        adbVerdictMonitor.onServiceStarted()
        ChainLog.append(this, "TrackingService fully started")

        // v2.0: event-based sync on service start
        serviceScope.launch {
            try {
                val result = historyImporter.runSync()
                // v2.4.16: одноразово вычищаем "пустые" зарядки, оставшиеся от
                // detector-багов v2.4.15 (catch-up при неправильных tx-кодах писал
                // ChargeEntity с большинством полей null). Защита `if (delta<0.05)` в
                // детекторе предотвращает повторение, но историю надо подмести.
                try {
                    val deleted = chargeRepository.deleteEmpty()
                    if (deleted > 0) Log.i(TAG, "Cleaned $deleted empty charge row(s)")
                } catch (e: Exception) {
                    Log.w(TAG, "deleteEmpty failed: ${e.message}")
                }
                Log.i(TAG, "Sync: ${result.details ?: result.error ?: "ok"}")
                // AI insights (once per day)
                insightsManager.refreshIfNeeded()
            } catch (e: Exception) {
                Log.w(TAG, "Sync failed: ${e.message}")
            }
        }

        // Automatic backup (#237): due check at ignition, the export itself runs in a worker.
        serviceScope.launch {
            try {
                autoBackupScheduler.enqueueIfDue(this@TrackingService)
            } catch (e: Exception) {
                Log.w(TAG, "Auto backup check failed: ${e.message}")
            }
        }

        // Autoservice catch-up: synthesizes COMPLETED ChargeEntity records for
        // charging that happened while DiLink was asleep. Runs in its OWN
        // coroutine, not chained after runSync(): a slow or throwing import
        // must not delay the catch-up read past the moment the car starts
        // moving (odometer gate) — audit 2026-06-11, lost sleep-charge on Song.
        // The autoservice SOC fid can sentinel-out during the cold-start
        // window before its cache warms; retry a few times so a real
        // sleep-charge isn't lost to a transient sentinel/unavailable read.
        serviceScope.launch {
            try {
                var attempt = 0
                while (true) {
                    val result = autoserviceDetector.runCatchUp()
                    Log.i(TAG, "Autoservice catch-up: ${result.outcome} (attempt ${attempt + 1})")
                    catchUpResolved = result.outcome.isResolved()
                    applyTripAutoReset(result, wholeSession = true)
                    val retryable =
                        result.outcome == com.dika.app.data.charging.CatchUpOutcome.SENTINEL ||
                            result.outcome == com.dika.app.data.charging.CatchUpOutcome.AUTOSERVICE_UNAVAILABLE
                    if (!retryable || attempt >= AUTOSERVICE_CATCHUP_MAX_RETRIES) break
                    attempt++
                    delay(AUTOSERVICE_CATCHUP_RETRY_DELAY_MS)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Autoservice catch-up failed: ${e.message}")
            }
        }

        // Vosk ASR was removed (AC-05): silently reclaim the orphaned model dir
        // (up to ~85 MB on early-adopter installs). No-op once deleted.
        serviceScope.launch(Dispatchers.IO) {
            runCatching { File(filesDir, "vosk").deleteRecursively() }
        }
    }

    /**
     * Re-posts the wake-state snapshot on every fact it contains: a car profile publication (the
     * configuration block, autoType, the powertrain verdict — all of which can land after the
     * 120-second stability mark), the driver flipping the wake switch, and a slow beat for the wake
     * loop's own flips (a takeover that finally landed, the first microphone frame). [postWakeSnapshot]
     * is idempotent per state — BootScribe keys the upload on the stable half of the snapshot, so a
     * burst of profile revisions stays one report.
     */
    private suspend fun reportWakeState() {
        val profile = carProfile.updates.map { Unit }
        val wakeSwitch = voiceSettings.config.map { it.wakeWordEnabled }
        val beat = kotlinx.coroutines.flow.flow {
            while (true) {
                delay(WAKE_STATE_TICK_MS)
                emit(Unit)
            }
        }
        merge(profile, wakeSwitch, beat).collect { postWakeSnapshot() }
    }

    /** The wake-state auto-report body: the loop line, the stock assistant's effective state, the
     *  method window channel and the coexistence microphone verdict. */
    private suspend fun postWakeSnapshot() {
        val assistant = runCatching {
            packageManager.getApplicationEnabledSetting(
                com.dika.app.data.vehicle.NativeAssistant.AUTOVOICE,
            ).toString()
        }.getOrDefault("?")
        val choice = runCatching {
            settingsRepository.getString(SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT, "")
        }.getOrDefault("?")
        val wakePref = voiceSettings.current().wakeWordEnabled
        val windowLine = runCatching { windowMethod.statusLine() }.getOrDefault("?")
        val micLine = runCatching { wakeWord.micProbeLine() }.getOrDefault("mic_probe ?")
        val profileLine = com.dika.app.car.CarProfileFormat.summary(carProfile.profile)
        com.dika.app.diagnostics.BootScribe.wakeSnapshot(
            this,
            "${wakeWord.debugLine()}\nassistant: system_setting=$assistant stored_choice=$choice " +
                "wake_pref=$wakePref\nwindow_method: $windowLine\n$micLine",
            // The dedupe key: everything the report is a verdict ABOUT, with the counters — hit
            // counts, frame energies — left out, or every tick would read as a new state.
            "${wakeWord.stateKey()}|pref=$wakePref|assistant=$assistant|choice=$choice|" +
                "window=$windowLine|mic=${wakeWord.micProbeStateKey()}|$profileLine",
        )
    }

    /**
     * Reads the firmware's fid catalog and re-registers the subscriptions if it moved any of
     * their addresses. On its own IO coroutine, because it ends in a probe round on the car
     * and must not hold up the caller. Until it lands every reader uses the compiled
     * constants. Called from the startup chain, from the watchdog respawn (so a daemon that
     * was absent at startup still gets read once it comes back), from the binder-arrival
     * callback and from [startFidResolveRetryTimer].
     */
    /**
     * Lays a pushed fid value into the live snapshot between two poll ticks. Nothing happens
     * before the first poll landed (no snapshot to patch) or when the value did not survive its
     * decoder — the poll stays the source of truth either way.
     */
    private fun applyPushEvent(event: com.dika.app.helper.push.FidPushEvent) {
        val field = fidPushChannel.fieldFor(event.fid) ?: return
        val applied = com.dika.app.data.push.FidPushApplier.patch(
            _lastData, carProfile.profile, field, event.intValue, event.doubleValue,
        )
        if (applied && pushLogThrottleFor(field).shouldLog(field)) {
            Log.i("FidPush", "push fid=${event.fid} $field=${event.intValue}/${event.doubleValue} applied")
        }
        if (applied) _lastData.value?.let(beltProbeLog::onSnapshot)
        // A rule that watches this field must not wait for the next poll tick (up to 5 s
        // while parked). Same snapshot and same session id the poll subscriber passes, on
        // serviceScope so the binder callback thread is free the moment the patch lands.
        if (applied && field in PUSH_EVALUATE_FIELDS) {
            // Throttled on its own key: a window travelling end to end pushes its percent
            // ~100 times, and every one of them does evaluate — only the line is rationed.
            if (pushLogThrottleFor(field).shouldLog("eval:$field")) Log.i("FidPush", "push $field -> evaluate")
            // Snapshot and session are captured HERE, on the thread that just patched them:
            // the coroutine may start after further pushes landed, and the rule must see the
            // state of its own event, not whatever the snapshot holds by the time it runs.
            val data = _lastData.value ?: return
            val sessionId = _sessionStartedAt.value
            serviceScope.launch {
                try {
                    automationEngine.evaluateMutex.withLock { automationEngine.evaluate(data, sessionId) }
                } catch (e: Exception) {
                    Log.e(TAG, "Automation evaluate threw on push $field: ${e.message}", e)
                }
            }
        }
    }

    /**
     * One push line per field per second, per minute for a continuous reading (FidPushLogPolicy).
     * With every FidMap field subscribed the busy ones (current, rpm, speed, a window travelling
     * end to end) would otherwise bury the rest of the log. Only the logging is throttled — every
     * event still patches the snapshot.
     */
    private val pushLogThrottle =
        com.dika.app.data.autoservice.LogThrottle(com.dika.app.data.push.FidPushLogPolicy.DISCRETE_WINDOW_MS)
    private val analogPushLogThrottle =
        com.dika.app.data.autoservice.LogThrottle(com.dika.app.data.push.FidPushLogPolicy.ANALOG_WINDOW_MS)

    private fun pushLogThrottleFor(field: String) =
        if (com.dika.app.data.push.FidPushLogPolicy.isAnalog(field)) analogPushLogThrottle else pushLogThrottle
    private val beltProbeLog = BeltProbeLog()
    private val batteryCurrentProbe = com.dika.app.data.nativestack.BatteryCurrentProbe()

    /** #429: the battery current candidates, read only while «Запись логов» records. */
    private fun probeBatteryCurrent(data: DiParsData) {
        if (!logRecorder.state.value.isRecording) return
        if (!batteryCurrentProbe.shouldRead(SystemClock.elapsedRealtime())) return
        serviceScope.launch {
            val items = batteryCurrentProbe.items(
                fidCatalogManager.catalog,
                carProfile.profile.read("hvCurrent").address,
            )
            Log.i("TechPanel", batteryCurrentProbe.line(data, helperClient.readBatch(items)))
        }
    }

    /**
     * Re-asserts the saved "disable built-in voice assistant" choice whenever the helper daemon
     * becomes reachable. A reboot kills the daemon, and the firmware can bring the stock assistant
     * back while the daemon is still down — the startup reconcile alone would miss it. Skips the
     * daemon call when PackageManager already matches, so running this on health ticks is cheap.
     */
    private suspend fun reconcileNativeAssistant() {
        val pref = settingsRepository.getString(
            com.dika.app.data.repository.SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT, "")
        if (pref.isEmpty()) return
        val disabled = pref == "true"
        if (com.dika.app.data.vehicle.NativeAssistant.matchesSystemState(packageManager, disabled)) return
        Log.i(TAG, "native assistant: state drifted from the stored choice (disabled=$disabled), re-applying")
        Trace.event(TraceArea.APP, "native-assistant-reassert", "disabled" to disabled.toString())
        com.dika.app.data.vehicle.NativeAssistant.setDisabled(helperClient, packageManager, disabled)
    }

    /**
     * Records the system's already-disabled stock assistant as the driver's stored choice, when DiKa
     * has no recorded choice of its own. [com.dika.app.data.vehicle.NativeAssistant.shouldAdopt] keeps
     * this to the leftover case (a `pm disable-user` from an earlier DiKa that outlived its
     * preferences); an explicit choice is never touched.
     *
     * This runs before the wake word starts: without it the loop reads an empty choice, concludes the
     * driver never asked for the assistant off, and hands it back on every exit — which is why the
     * stock voice still woke after a reboot even though PackageManager showed it disabled. The mirror
     * is written synchronously (the handback reads it in this process), the Room choice async, so the
     * Settings toggle and [reconcileNativeAssistant] agree with what the screen already shows.
     */
    private suspend fun adoptNativeAssistantIfDisabled() {
        val key = com.dika.app.data.repository.SettingsRepository.KEY_DISABLE_NATIVE_ASSISTANT
        val pref = settingsRepository.getString(key, "")
        if (!com.dika.app.data.vehicle.NativeAssistant.shouldAdopt(
                pref, com.dika.app.data.vehicle.NativeAssistant.disabledInSystem(packageManager)
            )
        ) {
            return
        }
        voiceSettings.setNativeAssistantDisabled(true)
        settingsRepository.setString(key, "true")
        Log.i(TAG, "native assistant: adopted the system DISABLED_USER state as the driver's choice")
        Trace.event(TraceArea.APP, "native-assistant-adopted", "packages" to "com.byd.autovoice")
    }

    private fun resolveFidCatalog() {
        serviceScope.launch {
            fidCatalogManager.ensureResolved()
            // The one point every daemon path passes through once the daemon is live, on both
            // transports: startup chain, watchdog respawn, binder arrival and the retry timer.
            fidPushChannel.resubscribe("fid catalog resolved") { fidCatalogManager.catalog }
        }
    }

    /**
     * Retry timer for the fid catalog. Lives OUTSIDE the poll flow on purpose: the flow only
     * emits when the autoservice probe passes, and on a car whose probe fids the catalog would
     * move the probe cannot pass until the catalog is resolved — a retry on the poll tick could
     * never fire there (crazyhack, Song Plus, build 456). Bounded by MAX_RESOLVE_ATTEMPTS in
     * FidCatalogManager; the respawn path keeps its own attempt beyond that budget.
     */
    private fun startFidResolveRetryTimer() {
        serviceScope.launch {
            while (fidCatalogManager.resolveOpen) {
                delay(FidCatalogManager.RETRY_INTERVAL_MS)
                // Only after the startup attempt has run: an attempt spent while ensureRunning() is
                // still spawning the daemon would be a wasted one.
                if (fidCatalogManager.resolvePending) {
                    fidCatalogManager.ensureResolved()
                    fidPushChannel.resubscribe("fid catalog resolved") { fidCatalogManager.catalog }
                }
            }
            Log.i(TAG, "fid resolve: retry timer done (${fidCatalogManager.resolveStatus})")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // n=1 is the command that follows onCreate; later ones hit an already running service.
        val n = ++startCommands
        val coldBoot = AutostartTrace.serviceColdBoot(
            android.os.Build.VERSION.SDK_INT, intent != null, intent?.getBooleanExtra(AutostartTrace.KEY_COLD_BOOT, false) == true)
        val quickBootOff = AutostartTrace.isQuickBootOffNow()
        Trace.event(TraceArea.APP, "service-trigger",
            "trigger" to AutostartTrace.startTrigger(intent != null, intent?.getStringExtra(AutostartTrace.EXTRA_TRIGGER)),
            "n" to n, "cold_boot" to coldBoot, "quickboot_off" to quickBootOff)
        val wasArmed = coldBootGuard.armed
        val interactive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        if (coldBootGuard.onStart(coldBoot, first = n == 1, interactive = interactive, quickBootOff = quickBootOff)) {
            stopForColdBoot(if (quickBootOff) "quickboot_off_at_start" else "screen_off_at_start")
            return START_NOT_STICKY
        }
        if (coldBootGuard.armed != wasArmed) Trace.event(TraceArea.APP, "cold-boot guard", "armed" to coldBootGuard.armed)
        maybeAttachWidget()
        return START_STICKY
    }

    /** The head unit rebooted itself on a parked car: give back the wake lock and GPS. */
    private fun stopForColdBoot(reason: String) {
        if (coldBootStopIssued) return
        coldBootStopIssued = true
        Log.i(TAG, "cold-boot guard: $reason, stopping")
        ChainLog.append(this, "cold-boot guard stop: $reason")
        Trace.event(TraceArea.APP, "service-stop", "reason" to "cold_boot", "at" to reason)
        BootScribe.noteCleanStop(this, "cold_boot")
        stopSelf()
    }

    private fun maybeAttachWidget() {
        val prefs = com.dika.app.ui.widget.WidgetPreferences(this)
        if (prefs.isEnabled() && android.provider.Settings.canDrawOverlays(this)) {
            // ActivityLifecycleCallbacks detaches the widget when an Activity is resumed,
            // so calling attach unconditionally here is safe.
            com.dika.app.ui.widget.WidgetController.attach(this, "service_start")
        }
    }

    /**
     * Widget-session state machine — decoupled from TripTracker's GPS segmentation.
     *
     * Active = powerState ≥ 1 OR tripTracker currently driving. The OR guards against
     * DiPars returning null/0 for powerState on some firmwares — if the fallback
     * detects motion, we still open/keep the session.
     *
     * Session closes when both signals are silent for [SESSION_IDLE_CLOSE_MS],
     * absorbing short powerState blips so one physical trip stays one session.
     */
    private fun updateSessionState(now: Long, data: DiParsData): Long? {
        val powerOn = (data.powerState ?: 0) >= 1
        val driving = tripTracker.state.value == com.dika.app.domain.tracker.TripState.DRIVING
        val active = powerOn || driving

        val currentSession = _sessionStartedAt.value

        if (active) {
            sessionLastActiveTs = now
            if (currentSession == null) {
                // Fresh session start: baselines are set immediately, so the window is intact.
                _sessionStartedAt.value = now
                sessionStartMileageKm = data.mileage
                sessionStartTotalElecKwh = data.totalElecConsumption
                _liveWholeSession.value = true
                lastSessionRepository.onSessionStart(
                    soc = data.soc, ts = now, exteriorTemp = data.exteriorTemp)
                Log.i(TAG, "Widget session START at $now " +
                    "(powerOn=$powerOn, driving=$driving, mileageStart=${data.mileage}, " +
                    "totalElecStart=${data.totalElecConsumption}, extTemp=${data.exteriorTemp})")
            } else {
                // Lazy-init both baselines if DiPars was unready at the exact session-start tick.
                // For a restored session whose baselines were missing, _liveWholeSession is already
                // false and must NOT be lifted here: the gap in coverage persists until session end.
                // For a fresh session, _liveWholeSession is already true; no change needed.
                if (sessionStartMileageKm == null && data.mileage != null) {
                    sessionStartMileageKm = data.mileage
                }
                if (sessionStartTotalElecKwh == null && data.totalElecConsumption != null) {
                    sessionStartTotalElecKwh = data.totalElecConsumption
                }
            }
            // Persist the live SOC (the same value already read for the webhook and the
            // widget) as the running session end on every active tick, so a hard
            // power-cut at ignition-off can't drop it. Also lazily fills the start
            // SOC if it sentinelled-out at the start tick. Single source: data.soc.
            // The outside temperature goes first: energydata carries none, so the session
            // bookmark is the only way an imported trip gets its start/end temperature, and
            // the gated SOC write below is what puts this tick's reading on disk.
            data.exteriorTemp?.let { lastSessionRepository.updateLiveExteriorTemp(it) }
            data.soc?.let { lastSessionRepository.updateLiveSoc(it, now) }
        } else if (currentSession != null) {
            val idleFor = now - sessionLastActiveTs
            if (idleFor >= SESSION_IDLE_CLOSE_MS) {
                Log.i(TAG, "Widget session END (idle ${idleFor / 1000}s, powerOn=$powerOn, " +
                    "driving=$driving, extTemp=${data.exteriorTemp})")
                lastSessionRepository.onSessionEnd(
                    soc = data.soc, ts = now, exteriorTemp = data.exteriorTemp)
                _sessionStartedAt.value = null
                sessionStartMileageKm = null
                sessionStartTotalElecKwh = null
                _liveWholeSession.value = true   // reset for next fresh session
                _tripDistanceKm.value = null
                _tripKwhConsumed.value = null
                sessionPersistence.clear()
                // Refresh cached last-trip-avg so the post-end widget shows the trip we just closed.
                serviceScope.launch {
                    cachedLastTripAvg = tripRepository.getLastTripAvgConsumption()
                    Log.d(TAG, "Refreshed cachedLastTripAvg after session end: $cachedLastTripAvg")
                }
            }
            // else: grace period — keep session alive through brief blip
        }

        return _sessionStartedAt.value
    }

    /**
     * Once per minute emit a compact INFO line with session summary — helps field
     * diagnosis (logcat) without flooding on every 3-sec tick.
     */
    private suspend fun maybeLogSessionSummary(now: Long, data: DiParsData, sessionId: Long?) {
        if (now - lastSummaryLogTs < SUMMARY_LOG_INTERVAL_MS) return
        lastSummaryLogTs = now
        val status = odometerBuffer.status()
        val state = ConsumptionAggregator.state.value
        val carry = socInterpolator.carryOver(data.totalElecConsumption, data.soc)
        Log.i(TAG, "Widget session: id=$sessionId, " +
            "bufferRows=${status.rowCount}, " +
            "newestKm=${status.newestMileageKm?.let { "%.1f".format(it) } ?: "—"}, " +
            "recentAvg=${"%.2f".format(status.recentAvg)} kWh/100, " +
            "shortAvg=${status.shortAvg?.let { "%.2f".format(it) } ?: "—"}, " +
            "display=${state.displayValue?.let { "%.1f".format(it) } ?: "—"}, " +
            "trend=${state.trend}, " +
            "socCarry=${"%.3f".format(carry)} kWh, " +
            "powerState=${data.powerState}")

        val liveAvg = liveTripBuffer.avgOverLastKm(RangeAvgSource.LIVE_WINDOW_KM)
        val liveSessionKm = liveTripBuffer.sessionKm()
        Log.i(TAG, "Range live: sessionKm=${"%.1f".format(liveSessionKm)}, " +
            "liveAvg=${liveAvg?.let { "%.1f".format(it) } ?: "—"} kWh/100, " +
            "samples=${liveTripBuffer.sampleCount()}")

        maybeRearmNotificationListenerGrant(now)
    }

    /**
     * Logs the range estimate breakdown, but only when the rounded rangeKm
     * actually changed — estimate() runs on every ~3s poll tick, so logging
     * unconditionally would flood logcat without adding diagnostic value.
     */
    private fun logRangeIfChanged(estimate: RangeEstimate?, soc: Int?, totalElecKwh: Double?) {
        val roundedKm = estimate?.rangeKm?.let { Math.round(it).toInt() }
        if (roundedKm == lastLoggedRangeKm) return
        lastLoggedRangeKm = roundedKm
        if (estimate == null) {
            Log.d(TAG, "range: unavailable, soc=$soc")
            return
        }
        val carry = socInterpolator.carryOver(totalElecKwh, soc)
        Log.d(TAG, "range: avg=${"%.1f".format(estimate.avgKwhPer100)} " +
            "cap=${"%.1f".format(estimate.capacityKwh)} " +
            "carry=${"%.3f".format(carry)} remainingKwh=${"%.2f".format(estimate.remainingKwh)} " +
            "rangeKm=${"%.1f".format(estimate.rangeKm)} soc=$soc")
    }

    /**
     * Last-chance re-arm of the notification-listener grant while guidance is running. The
     * startup/SCREEN_ON attempts can all fire before the helper daemon is up (field reports from
     * Sea Lion 07/06), and by the time it matters — Navigator minimized, HUD fed from the
     * notification — nothing retries. Guidance-active is exactly that moment.
     */
    private fun maybeRearmNotificationListenerGrant(now: Long) {
        // Without the gateway (#301) a11y stays off, so the hub needs the listener to activate at all.
        if (!com.dika.app.navdata.NavGuidanceHub.snapshot(now).active &&
            hudController.status.value != com.dika.app.hud.HudController.Status.CLUSTER_ONLY) return
        checkNotificationListenerBinding("guidance-active")
        if (now - lastGuidanceGrantRearmTs < GUIDANCE_GRANT_REARM_MS) return
        if (runCatching { notificationListenerGranted() }.getOrDefault(false)) return
        lastGuidanceGrantRearmTs = now
        serviceScope.launch { notificationListenerGrant.ensure("guidance-active") }
    }

    /**
     * #325: approved but never bound by the framework → disallow/allow through the daemon, at most
     * NotificationListenerRebinder.MAX_ATTEMPTS per process. A missing approval stays on the grant
     * path above; a connected listener is never touched.
     */
    private fun checkNotificationListenerBinding(reason: String) {
        val approved = runCatching { notificationListenerGranted() }.getOrDefault(false)
        val connected = com.dika.app.media.MediaSessionListenerService.isConnected
        val ageMs = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
        val needs = com.dika.app.media.NotificationListenerHealth.needsRebind(approved, connected, ageMs)
        val attempts = notifListenerRebinder?.attempts ?: 0
        val exhausted = attempts >= com.dika.app.media.NotificationListenerRebinder.MAX_ATTEMPTS
        // The guidance check runs every minute while driving: only a startup or a rebind decision is logged.
        if (reason == "startup" || (needs && !exhausted)) {
            Log.i(TAG, "notif-listener check reason=$reason approved=$approved connected=$connected " +
                "age=${ageMs / 1000}s attempts=$attempts rebind=${needs && !exhausted}")
        }
        if (!needs || exhausted) return
        if (!notifRebindRunning.compareAndSet(false, true)) return
        serviceScope.launch {
            try {
                val rebinder = notificationListenerRebinder()
                val ok = rebinder.rebind(reason)
                Trace.event(TraceArea.HUD, "notif-listener rebind", "reason" to reason, "ok" to ok,
                    "attempt" to rebinder.attempts)
                delay(NOTIF_REBIND_RECHECK_MS)
                val after = com.dika.app.media.MediaSessionListenerService.isConnected
                Log.i(TAG, "notif-listener after-rebind reason=$reason ok=$ok connected=$after")
                Trace.event(TraceArea.HUD, "notif-listener after-rebind", "connected" to after)
            } finally {
                notifRebindRunning.set(false)
            }
        }
    }

    private fun notificationListenerRebinder(): com.dika.app.media.NotificationListenerRebinder =
        synchronized(TrackingService) {
            notifListenerRebinder ?: com.dika.app.media.NotificationListenerRebinder(
                disallow = {
                    kotlinx.coroutines.runBlocking {
                        helperBootstrap.ensureRunning() && helperClient.disallowNotificationListener()
                    }
                },
                allow = {
                    kotlinx.coroutines.runBlocking {
                        com.dika.app.media.MediaSessionGrant.ensureGranted(helperClient)
                    }
                },
                sleep = { Thread.sleep(it) },
                hooks = listOf(clusterMusicBridge),
            ).also { notifListenerRebinder = it }
        }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy: stopping TrackingService")
        // 555: the system stops this service routinely on DiLink (`Stopping service due to app
        // idle`); the next start must not count a deliberate stop as a crash-loop strike.
        BootScribe.noteCleanStop(this, "service_destroy")
        // 556: a graceful stop is not evidence of a corrupt model either: take back the in-flight
        // load marks (a native abort never reaches onDestroy, so those stay counted).
        runCatching { asrLoadGuard.withdrawInFlight() }
        runCatching { ttsLoadGuard.withdrawInFlight() }
        wakeWord.withdrawLoadMarks()
        Trace.event(TraceArea.APP, "service-stop")
        com.dika.app.ui.widget.WidgetController.detach("service_destroy")
        ChainLog.append(this, "TrackingService onDestroy")
        pollingJob?.cancel()
        hudController.stop()
        ConsumptionAggregator.reset()
        // NOTE: do NOT null out _sessionStartedAt or clear SessionPersistence here.
        // onDestroy can fire on sys-kill mid-trip; persistence must survive so the
        // next process can resume the session. The ignition-off branch in
        // updateSessionState is the only place that clears prefs.

        // Force-end active trip/charge sessions asynchronously
        // Android gives ~5 seconds after onDestroy before killing process
        val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        shutdownScope.launch {
            try {
                withTimeout(4000L) {
                    tripTracker.forceEnd()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Graceful shutdown: ${e.message}")
            }
        }

        blindSpotController.stop()
        clusterMusicBridge.stop()
        // Before the scope below dies: the wake loop hands the stock assistant back on its own way out.
        wakeWord.stop()
        cameraStateMonitor.stop()
        _cameraActive.value = false
        _foregroundPackage.value = null
        networkAvailableMonitor.stop()
        bluetoothTracker.stop(this)
        automationEngine.connectedBtAddresses = { emptySet() }
        unregisterWifiRestoreCallback()
        unregisterWakeReceivers()
        // AutomationEngine is @Singleton — its scope must outlive the service
        // (WorkManager restarts the service into the same process, reusing the
        // singleton). Cancelling here left confirm-action callbacks dead until
        // process death.
        fidCatalogManager.onAddressesUpdated = null
        HelperBinderHolder.installOnAccepted(null)
        serviceScope.cancel()

        // Remove GPS listener to prevent leak, then let its callback thread finish.
        try {
            locationManager?.removeUpdates(this)
            Log.d(TAG, "Location updates removed")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to remove location updates: ${e.message}")
        }
        gpsThread?.quitSafely()
        gpsThread = null

        wakeLockRenewer?.stop()
        instance = null
        _isRunning.value = false
        adbVerdictMonitor.onServiceStopped()

        scheduleDestroyRestart()

        Trace.flush()
        super.onDestroy()
    }

    /** Auto-restart via WorkManager unless the cold-boot guard stopped the service on a parked car. */
    private fun scheduleDestroyRestart() {
        if (!coldBootGuard.restartOnDestroy()) {
            Log.i(TAG, "Restart skipped on destroy (cold-boot guard stop)")
            return
        }
        try {
            val request = OneTimeWorkRequestBuilder<ServiceStartWorker>()
                .setInputData(workDataOf(AutostartTrace.KEY_WORKER_SOURCE to AutostartTrace.SOURCE_SERVICE_DESTROYED))
                .build()
            WorkManager.getInstance(this).enqueueUniqueWork(
                ServiceStartWorker.WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
            Log.i(TAG, "Restart scheduled via WorkManager")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule restart: ${e.message}")
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.i(TAG, "onTaskRemoved: scheduling restart via WorkManager")
        ChainLog.append(this, "onTaskRemoved → restart")
        try {
            val request = OneTimeWorkRequestBuilder<ServiceStartWorker>()
                .setInputData(workDataOf(AutostartTrace.KEY_WORKER_SOURCE to AutostartTrace.SOURCE_TASK_REMOVED))
                .build()
            WorkManager.getInstance(this).enqueueUniqueWork(
                ServiceStartWorker.WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule restart on task removed: ${e.message}")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Main thread. A speed from GPS or from the car's own poll (works in a tunnel) disarms the guard. */
    private fun disarmColdBootIfMoving(kmh: Double?, source: String) {
        val wasArmed = coldBootGuard.armed
        coldBootGuard.onSpeed(kmh)
        if (wasArmed && !coldBootGuard.armed) {
            Trace.event(TraceArea.APP, "cold-boot guard", "armed" to false, "reason" to "moving", "by" to source)
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!isUsableGpsFix(location)) {
            // AC-06: counts/quality only, never the coordinates. Logged once so a field log can
            // say whether the unit delivered nothing or delivered fixes this gate rejected.
            if (!droppedGpsFixLogged) {
                droppedGpsFixLogged = true
                val ageMs = if (location.elapsedRealtimeNanos > 0L) {
                    (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L
                } else {
                    -1L
                }
                Log.w(TAG, "GPS fix dropped: zero=${location.latitude == 0.0 && location.longitude == 0.0} " +
                    "accuracy=${if (location.hasAccuracy()) location.accuracy else -1f} ageMs=$ageMs")
            }
            return
        }
        val firstLive = lastLocationFix?.isLive != true
        lastLocationFix = LocationFix(location, isLive = true)
        _lastLocation.value = location
        val speedKmh = if (location.hasSpeed()) location.speed * 3.6 else null
        recentTrack.add(TrackPoint(android.os.SystemClock.elapsedRealtime(), location.latitude, location.longitude,
            speedKmh))
        disarmColdBootIfMoving(speedKmh, "gps")
        if (firstLive) {
            val acc = if (location.hasAccuracy()) "%.1f".format(location.accuracy) + "m" else "-"
            Log.i(TAG, "GPS first live fix: provider=${location.provider} acc=$acc " +
                "speed=${"%.1f".format(speedKmh ?: 0.0)}km/h")
        }
        // AC-06: never log raw coordinates in release — logcat is readable on DiLink
        // and ends up in user-shared diagnostic dumps.
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "GPS fix: lat=${location.latitude} lon=${location.longitude} " +
                "acc=${"%.1f".format(location.accuracy)}m speed=${"%.1f".format(location.speed * 3.6f)}km/h " +
                "provider=${location.provider}")
        }
    }

    // Declared explicitly: default interface methods on compileSdk 34, but ABSTRACT on API 29 -
    // without them Android 10 (DiLink 3.0/4.0) throws AbstractMethodError from LocationManager's
    // ListenerTransport whenever the GPS provider toggles (ignition off/on), killing the process.
    // The toggles are logged: on a car whose GNSS follows the ignition they are the only proof of
    // why a parked session produced no fix at all.
    override fun onProviderEnabled(provider: String) {
        Log.i(TAG, "GPS provider enabled: $provider")
    }

    override fun onProviderDisabled(provider: String) {
        Log.w(TAG, "GPS provider disabled: $provider")
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) { /* no-op */ }

    private fun startPolling() {
        Log.i(TAG, "Starting polling via SharedAdaptiveLoop")
        pollingJob = serviceScope.launch {
            // The cold-start reconciliation decides by the car type whether the open trip gets
            // litres; onServiceStart loads the cached type concurrently.
            runCatching { vehicleKindMonitor.awaitCache() }
                .onFailure { Log.w(TAG, "vehicle kind cache load failed", it) }
            // DM-i: the last ON tick of the previous process becomes the cold_start counter row
            // before the first tick of this one can rewrite it. HistoryImporter.runSync() makes
            // the same call; the ±90 s check keeps it to one row.
            runCatching { counterSnapshotWriter.onColdStart(lastStateDao.getCurrent(), vehicleKindMonitor.kind.value) }
                .onFailure { Log.w(TAG, "CounterSnapshotWriter.onColdStart failed", it) }
            // Cold-start reconciliation BEFORE subscribing — so we never receive
            // a tick into a stale open trip from a previous session.
            runCatching { tripRecorder.reconcileColdStart() }
                .onFailure { Log.w(TAG, "Cold-start reconciliation failed", it) }

            sharedAdaptiveLoop.start(serviceScope)

            launch {
                sharedAdaptiveLoop.connected.collect { connected ->
                    _vehicleDataConnected.value = connected
                }
            }

            sharedAdaptiveLoop.samples.collect { sample ->
                val data = sample.data
                try {
                    // Before the snapshot goes out: the Tech panel maps temperatures by the
                    // verdict when it receives this very snapshot.
                    motorPresence.onSnapshot(data, SystemClock.elapsedRealtime())
                    if (coldBootGuard.armed) {
                        val carKmh = data.speed?.toDouble()
                        if (carKmh != null && carKmh >= ColdBootGuard.DRIVING_KMH) {
                            mainHandler.post { disarmColdBootIfMoving(carKmh, "car") }
                        } else if (AutostartTrace.isQuickBootOffNow()) {
                            // Decided again on the main thread: a car start may disarm the guard first.
                            mainHandler.post {
                                if (coldBootGuard.onPoll(AutostartTrace.isQuickBootOffNow())) stopForColdBoot("quickboot_off")
                            }
                        }
                    }
                    _lastData.value = data
                    lastDataAtMs = System.currentTimeMillis()
                    lastSample = sample
                    blindSpotController.onPollSnapshot(data)
                    beltProbeLog.onSnapshot(data)
                    probeBatteryCurrent(data)
                    // Cache for AutoserviceChargingDetector — avoids extra parsReader.fetch() inside runCatchUp.
                    autoserviceDetector.onSample(data)
                    // Roll the charge-start anchor forward while driving/parked so a
                    // sleep-charge (app dead the whole time) can be reconstructed from
                    // the last pre-shutdown SOC. No-op (cheap read) on most ticks.
                    // Returns true when the live SOC sits ABOVE the anchor with the
                    // gun out — an un-reconstructed charge (stale read at wake).
                    val socAboveAnchor = autoserviceDetector.recordParkedAnchor(data, catchUpSettled = catchUpResolved)
                    if (socAboveAnchor && catchUpResolved && !socRearmUsed) {
                        socRearmUsed = true
                        catchUpResolved = false
                        Log.i(TAG, "Catch-up re-arm: live SOC above anchor with gun out")
                        serviceScope.launch {
                            runCatching { catchUpJournal.append("REARM soc=${data.soc} above anchor") }
                            retryUnresolvedCatchUp()
                        }
                    }

                    // Power accumulator for AC/DC classification. Power is
                    // negative while energy flows IN; we keep the peak |power| seen
                    // during the session and hand it to runCatchUp on the disconnect
                    // edge so short sessions don't fall back to the kwh/hours
                    // heuristic.
                    if ((data.power ?: 0.0) < 0.0) {
                        val abs = -(data.power ?: 0.0)
                        synchronized(powerLock) {
                            if (abs > observedChargingPowerKwAbs) observedChargingPowerKwAbs = abs
                        }
                    }

                    // Live end-of-charging via autoservice gun state. Throttled to
                    // every Nth tick because each Binder/ADB round-trip is heavy.
                    // We launch the read in its own coroutine so a slow autoservice
                    // call cannot delay the flow subscriber. Edge detection state
                    // lives in gunEdgeDetector; runCatchUp's mutex serializes us
                    // against the cold-start path.
                    pollTickCount++
                    // Car type read round: one batch read at most every 10 s until confirmed,
                    // then once a day. claimProbe is a cheap check, the read runs off-tick.
                    val kindProbeAt = System.currentTimeMillis()
                    if (vehicleKindMonitor.claimProbe(kindProbeAt)) {
                        serviceScope.launch { vehicleKindMonitor.probe(kindProbeAt) }
                    }
                    if (pollTickCount % GUN_STATE_POLL_EVERY_N_TICKS == 0L) {
                        serviceScope.launch {
                            pollGunStateForEdge(data)
                        }
                    }

                    // Re-run an unresolved catch-up until it lands on a terminal
                    // outcome. Covers the cold-boot race the 12-s startup loop
                    // loses, and finalizes a session if the gun edge was missed.
                    if (!catchUpResolved && pollTickCount % CATCHUP_RETRY_EVERY_N_TICKS == 0L) {
                        serviceScope.launch {
                            retryUnresolvedCatchUp()
                        }
                    }

                    // Helper daemon watchdog: detects a mid-session daemon death (OOM-killed,
                    // crashed, or manually killed) that would otherwise leave the write channel
                    // dead for the rest of the trip. isHealthy() is a cheap binder ping, safe to
                    // call inline on the tick — it only detects the failure, it does not reconnect.
                    // ensureRunning() does the actual respawn and is expensive, so it always runs
                    // off-tick via launch (wrapped in runCatching — serviceScope has no
                    // CoroutineExceptionHandler), cooldown-gated against HELPER_RESPAWN_COOLDOWN_MS.
                    if (pollTickCount % HELPER_HEALTH_CHECK_EVERY_N_TICKS == 0L) {
                        // Pinged once: the verdict reads a healthy tick, a dead one goes to respawn.
                        // The verdict recompute is launched off-tick: it reads the ADB socket state,
                        // which shares a lock with a connect that can wait up to 60 s for auth.
                        val healthy = helperBootstrap.isHealthy()
                        if (healthy) {
                            serviceScope.launch { runCatching { adbVerdictMonitor.recompute() } }
                            // The stock assistant can be re-enabled by the firmware at boot after
                            // the startup reconcile already ran; keep the stored choice applied.
                            serviceScope.launch { runCatching { reconcileNativeAssistant() } }
                        } else {
                            val now = System.currentTimeMillis()
                            if (!shouldAttemptRespawn(now, lastHelperRespawnAtMs)) {
                                // No respawn in flight here, so no HELPER_DOWN flicker: refresh a stale OK.
                                serviceScope.launch { runCatching { adbVerdictMonitor.recompute() } }
                            } else {
                                lastHelperRespawnAtMs = now
                                Log.w(TAG, "Helper daemon unhealthy, attempting respawn")
                                serviceScope.launch {
                                    val respawned = runCatching { helperBootstrap.ensureRunning() }
                                        .onFailure { Log.w(TAG, "Helper respawn failed: ${it.message}") }
                                        .getOrDefault(false)
                                    // Trigger 3: either verdict is a reason to check the restore state.
                                    // A daemon that just came back means the classic port is alive right
                                    // now — the one window a self-grant of WRITE_SECURE_SETTINGS can use
                                    // (see AdbRestoreManager.attemptLocked). A daemon that will not come
                                    // back usually means the ADB channel under it is gone (port closed by
                                    // a reboot).
                                    adbRestoreManager.attemptIfNeeded(if (respawned) "helper_respawned" else "watchdog")
                                    // A daemon that just came back is also the first chance to read
                                    // the fid catalog when it was unreachable at startup.
                                    if (respawned) resolveFidCatalog()
                                    if (respawned) runCatching { reconcileNativeAssistant() }
                                    adbVerdictMonitor.recompute()
                                }
                            }
                        }
                    }

                    val loc = _lastLocation.value
                    tripTracker.onData(data, loc)

                    val nowMs = System.currentTimeMillis()
                    val sessionId = updateSessionState(nowMs, data)

                    odometerBuffer.onSample(
                        mileage = data.mileage,
                        totalElec = data.totalElecConsumption,
                        socPercent = data.soc,
                        sessionId = sessionId,
                    )
                    if (vehicleKindMonitor.kind.value == com.dika.app.data.nativestack.VehicleKind.HYBRID &&
                        HybridRangeTrace.due(lastHybridRangeLogOdoKm, data.mileage)
                    ) {
                        Log.i(
                            TAG,
                            "hybrid range sample odo=${data.mileage} elec=${data.totalElecConsumption} " +
                                "soc=${data.soc} fuel=${data.fuelTotalL} ev=${data.mileageEvKm} " +
                                "hev=${data.mileageHevKm} rpm=${data.engineRpm}",
                        )
                        lastHybridRangeLogOdoKm = data.mileage
                    }
                    // Odometer at the finish of energydata trips (HistoryImporter matches them).
                    odometerMarks.onReading(data.mileage, nowMs)
                    liveTripBuffer.onSample(
                        mileage = data.mileage,
                        totalElec = data.totalElecConsumption,
                        sessionId = sessionId,
                    )
                    socInterpolator.onSample(
                        soc = data.soc,
                        totalElecKwh = data.totalElecConsumption,
                        sessionId = sessionId,
                    )

                    val recentAvg = odometerBuffer.recentAvgConsumption()
                    val shortAvg = odometerBuffer.shortAvgConsumption()

                    // Live trip distance (current odometer minus session-start odometer).
                    // Odometer regression (rare DiPars glitch) leaves delta negative,
                    // surface "—" on the widget instead of silent 0 so field diagnosis
                    // still sees the anomaly. OdometerConsumptionBuffer blocks the same
                    // regression at insert, so consumption math is unaffected.
                    val tripDistance = sessionStartMileageKm?.let { start ->
                        data.mileage?.let { cur -> (cur - start).takeIf { it >= 0.0 } }
                    }
                    // Live trip energy (current totalElec minus session-start totalElec).
                    // BMS recalibration can briefly push totalElec lower than baseline.
                    // Pass null on negative delta so BigNumberCalculator falls back to
                    // lastTripAvg instead of computing 0.0 / km and showing "0.0" on the
                    // widget for the recal tick.
                    val tripKwhConsumed = sessionStartTotalElecKwh?.let { base ->
                        data.totalElecConsumption?.let { cur -> (cur - base).takeIf { it >= 0.0 } }
                    }

                    val displayValue = BigNumberCalculator.computeDisplay(
                        tripKm = tripDistance,
                        tripKwh = tripKwhConsumed,
                        lastTripAvg = cachedLastTripAvg,
                        recentAvg25km = recentAvg,
                        sessionActive = sessionId != null,
                    )

                    ConsumptionAggregator.onSample(
                        now = nowMs,
                        displayValue = displayValue,
                        recentAvg = recentAvg,
                        shortAvg = shortAvg,
                    )

                    _lastRangeKm.value = liveRangeKm(vehicleKindMonitor.kind.value, data) {
                        val rangeEstimate = rangeCalculator.estimateDetailed(
                            soc = data.soc,
                            totalElecKwh = data.totalElecConsumption,
                            batteryTempC = data.avgBatTemp,
                            exteriorTempC = data.exteriorTemp,
                        )
                        logRangeIfChanged(rangeEstimate, data.soc, data.totalElecConsumption)
                        rangeEstimate?.rangeKm
                    }

                    _tripDistanceKm.value = tripDistance
                    _tripKwhConsumed.value = tripKwhConsumed

                    sessionId?.let {
                        sessionPersistence.save(
                            it,
                            sessionLastActiveTs,
                            sessionStartMileageKm,
                            sessionStartTotalElecKwh,
                        )
                    }

                    // Idle drain tracked via energydata zero-km records only (HistoryImporter).
                    // Live power integration removed — motor power ≠ total battery drain.
                    automationEngine.evaluateMutex.withLock { automationEngine.evaluate(data, sessionId) }
                    updateNotification(data)
                    maybeLogSessionSummary(nowMs, data, sessionId)
                    liveTelemetrySender.maybeSendTelemetry(data, nowMs)

                    // Native trip recorder (writes only when energydata absent — i.e. Song/Atto/non-Leopard3)
                    runCatching { tripRecorder.consume(data) }
                        .onFailure { Log.w(TAG, "TripRecorder.consume failed", it) }
                    // DM-i counter snapshots for the energydata trips; no-op unless HYBRID.
                    runCatching { counterSnapshotWriter.onTick(data, vehicleKindMonitor.kind.value, nowMs) }
                        .onFailure { Log.w(TAG, "CounterSnapshotWriter.onTick failed", it) }
                } catch (e: Exception) {
                    Log.e(TAG, "Downstream consumer threw on tick: ${e.message}", e)
                }
            }
        }
    }

    /**
     * Feed the autoservice gun-connect-state from this tick's already-fetched
     * snapshot (FidMap "chargeGunState" = dev 1009 / fid 876609586; null passes
     * straight through, GunStateEdgeDetector.onSample no-ops on it) into the edge detector and, when it
     * crosses connected→disconnected, fire a runCatchUp so the just-finished
     * session is written as a row. Runs on Dispatchers.IO via serviceScope.
     *
     * autoservice availability is checked by the detector itself; we still
     * gate on the user setting so that turning autoservice off in Settings
     * also stops the live polling.
     */
    private suspend fun pollGunStateForEdge(data: DiParsData) {
        if (!pollGunInFlight.compareAndSet(false, true)) return
        try {
            val gun = data.chargeGunState
            val edge = gunEdgeDetector.onSample(gun)
            if (!edge) return
            val powerForClassify = synchronized(powerLock) {
                val v = observedChargingPowerKwAbs.takeIf { it > 0.0 }
                observedChargingPowerKwAbs = 0.0
                v
            }
            try {
                val outcome = autoserviceDetector.runCatchUp(observedKwAbs = powerForClassify)
                catchUpResolved = outcome.outcome.isResolved()
                applyTripAutoReset(outcome, wholeSession = false)
                Log.i(TAG, "Live end-of-charging (autoservice gun edge): ${outcome.outcome}")
            } catch (e: Exception) {
                Log.w(TAG, "Live end-of-charging failed: ${e.message}")
            }
        } finally {
            pollGunInFlight.set(false)
        }
    }

    /** Terminal catch-up outcomes — no point re-running until new data arrives. */
    private fun com.dika.app.data.charging.CatchUpOutcome.isResolved(): Boolean =
        this == com.dika.app.data.charging.CatchUpOutcome.SESSION_CREATED ||
            this == com.dika.app.data.charging.CatchUpOutcome.NO_DELTA ||
            this == com.dika.app.data.charging.CatchUpOutcome.BASELINE_INITIALIZED

    /** Resets TRIP 1 / TRIP 2 per their auto-reset mode once a charging session lands (#235).
     *  [wholeSession] = found by catch-up at service start or tick retry (see
     *  TripCounterResets.resetWholeSession); false on the live gun edge.
     *  Never throws: a failure here must not disturb catch-up handling. */
    private suspend fun applyTripAutoReset(
        result: com.dika.app.data.charging.CatchUpResult,
        wholeSession: Boolean,
    ) {
        if (result.outcome != com.dika.app.data.charging.CatchUpOutcome.SESSION_CREATED) return
        val chargeId = result.chargeId ?: return
        try {
            val charge = chargeRepository.getChargeById(chargeId)
            if (charge == null) {
                Log.w(TAG, "TripAutoReset: charge#$chargeId not found")
                return
            }
            // Odometer at the charge's anchor minus the session's start odometer: what this
            // session drove before the charge began.
            val kmBeforeCharge = result.anchorMileageKm?.let { anchor ->
                sessionStartMileageKm?.let { start -> anchor - start }
            }
            tripCounterResets.applyAfterCharge(charge, wholeSession, kmBeforeCharge)
        } catch (e: Exception) {
            Log.w(TAG, "TripAutoReset failed: ${e.message}")
        }
    }

    private suspend fun retryUnresolvedCatchUp() {
        if (!catchUpRetryInFlight.compareAndSet(false, true)) return
        try {
            val result = autoserviceDetector.runCatchUp()
            catchUpResolved = result.outcome.isResolved()
            applyTripAutoReset(result, wholeSession = true)
            Log.i(TAG, "Catch-up tick retry: ${result.outcome}")
        } catch (e: Exception) {
            Log.w(TAG, "Catch-up tick retry failed: ${e.message}")
        } finally {
            catchUpRetryInFlight.set(false)
        }
    }

    /**
     * Grants GET_USAGE_STATS appop via the on-device ADB shell uid (no-op if
     * already granted) and starts the camera-foreground poller. Mirrors monitor
     * state into the [cameraActive] companion flow so the widget can react.
     */
    private fun startCameraMonitor() {
        serviceScope.launch {
            try {
                if (adbOnDeviceClient.connect().isSuccess) {
                    val granted = adbOnDeviceClient.grantUsageStatsAppop("com.dika.app")
                    Log.i(TAG, "GET_USAGE_STATS appop grant: $granted")
                    // Self-grant while the classic port still answers, regardless of the restore
                    // toggle: on firmwares that close the port at every reboot this is the last
                    // moment a shell command can reach us, and the permission is what lets the
                    // app turn wireless debugging on later. Skipped once held: the extra `pm grant`
                    // on every service start is the only new traffic on the classic socket since
                    // v3.13.1, and on a trinket unit the daemon spawn stopped being dispatched (#64).
                    val alreadyHeld = checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                        PackageManager.PERMISSION_GRANTED
                    if (alreadyHeld) {
                        Log.i(TAG, "WRITE_SECURE_SETTINGS grant: skipped, already held")
                    } else {
                        val secureSettings = adbOnDeviceClient.grantWriteSecureSettings("com.dika.app")
                        val held = checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
                            PackageManager.PERMISSION_GRANTED
                        Log.i(TAG, "WRITE_SECURE_SETTINGS grant: $secureSettings held=$held")
                    }
                } else {
                    Log.w(TAG, "ADB connect refused — camera detection may be inactive until appop is granted manually")
                    // Trigger 1: the port is dead on service start — try to bring it back.
                    adbRestoreManager.attemptIfNeeded("service_start")
                }
            } catch (e: Exception) {
                Log.w(TAG, "ADB appop grant failed: ${e.message}")
            }
        }
        cameraStateMonitor.start()
        serviceScope.launch {
            cameraStateMonitor.active.collect { _cameraActive.value = it }
        }
        serviceScope.launch {
            cameraStateMonitor.foregroundPackage.collect { _foregroundPackage.value = it }
        }
    }

    /**
     * Re-runs the ADB restore when Wi-Fi appears. Registered unconditionally — the manager
     * itself checks the toggle and the classic port, so a car that never needs the feature
     * pays one callback and nothing else.
     */
    private fun registerWifiRestoreCallback() {
        if (wifiRestoreCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            // The network that last reported itself validated / IPv4-linked. Callbacks fire many
            // times per connection, so only the first transition triggers an attempt.
            private var validated: Network? = null
            private var linked: Network? = null

            override fun onAvailable(network: Network) {
                serviceScope.launch {
                    runCatching { adbRestoreManager.attemptIfNeeded("wifi") }
                        .onFailure { Log.w(TAG, "ADB restore on wifi failed: ${it.message}") }
                }
            }

            // Offline Wi-Fi (local router / modem with no internet) never gets VALIDATED, so an
            // IPv4 link address is the reliable signal that WifiManager connectionInfo is ready.
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val hasIpv4 = linkProperties.linkAddresses.any { it.address is java.net.Inet4Address }
                if (!hasIpv4) {
                    if (linked == network) linked = null
                    return
                }
                if (linked == network) return
                linked = network
                serviceScope.launch {
                    runCatching { adbRestoreManager.attemptIfNeeded("wifi_link") }
                        .onFailure { Log.w(TAG, "ADB restore on wifi link failed: ${it.message}") }
                }
            }

            // onAvailable fires before the link actually carries traffic; wireless debugging needs
            // a usable network, so the validated capability is the moment worth writing on.
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val usable = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (!usable) {
                    if (validated == network) validated = null
                    return
                }
                if (validated == network) return
                validated = network
                serviceScope.launch {
                    runCatching { adbRestoreManager.attemptIfNeeded("wifi_validated") }
                        .onFailure { Log.w(TAG, "ADB restore on validated wifi failed: ${it.message}") }
                }
            }

            override fun onLost(network: Network) {
                if (validated == network) validated = null
                if (linked == network) linked = null
            }
        }
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(request, callback)
            wifiRestoreCallback = callback
        } catch (e: Exception) {
            Log.w(TAG, "Wi-Fi callback registration failed: ${e.message}")
        }
    }

    /**
     * True when any attached or configured network is a Wi-Fi one. Deliberately not "the default
     * network is Wi-Fi": a head unit often keeps a cellular default while the owner's hotspot is
     * what carries the big transfers, and it is the transfer, not the route, that costs them.
     */
    private fun onWifi(): Boolean = runCatching {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }.getOrDefault(false)

    private fun unregisterWifiRestoreCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        wifiRestoreCallback?.let { callback ->
            try {
                cm?.unregisterNetworkCallback(callback)
            } catch (e: Exception) {
                Log.w(TAG, "Wi-Fi callback unregister failed: ${e.message}")
            }
        }
        wifiRestoreCallback = null
    }

    private fun startLocationUpdates() {
        // Whatever this run manages below (no permission, GPS off, a throwing provider), a fix
        // kept from a previous run of this service in the same process is not this run's data.
        lastLocationFix = nextSnapshotOnRestart(lastLocationFix, lastKnown = null)
        // BISECT 542 (Song Pro DM-i, Android 10): the vendor LocationManager's listener family
        // throws AbstractMethodError on a provider toggle unless the deprecated methods are
        // declared and the callback runs off the main thread. Both are handled (the three
        // no-op overrides below, registerGpsUpdates on a HandlerThread, all calls wrapped), so
        // GPS is on at start again.
        if (hasLocationPermission()) {
            openGpsChannel()
            return
        }
        if (hasApproximateLocationOnly()) {
            // Android 12+ user picked "approximate location": GNSS needs precise location, and
            // silently escalating would override the user's choice.
            Log.w(TAG, "only approximate location granted; GNSS tracking requires precise location")
            return
        }
        // DiLink shows no runtime-permission dialog: a fresh install has to be granted by the
        // daemon, or where_am_i/find_chargers answer "нет GPS" while the car's own navigator
        // routes normally (field record 2026-12-19, ATTO3).
        Log.w(TAG, "ACCESS_FINE_LOCATION not granted, self-granting via the daemon")
        serviceScope.launch {
            // onCreate runs before the daemon binder is usually up — pull it first, same pair the
            // READ_LOGS reassert uses.
            val granted = runCatching { helperBootstrap.ensureRunning() && helperClient.grantLocation() }
                .getOrDefault(false)
            if (!granted || !hasLocationPermission()) {
                Log.w(TAG, "location self-grant failed (daemon answered granted=$granted), skipping updates")
                return@launch
            }
            Log.i(TAG, "location self-granted via daemon, registering updates")
            // serviceScope carries no exception handler: a vendor LocationManager that throws would
            // take the whole process down. The GPS channel must never be able to crash the app.
            runCatching { openGpsChannel() }
                .onFailure {
                    Log.w(TAG, "GPS channel after self-grant failed: ${it.javaClass.simpleName}: ${it.message}")
                }
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasApproximateLocationOnly(): Boolean =
        !hasLocationPermission() &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun openGpsChannel() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "openGpsChannel skipped: ACCESS_FINE_LOCATION not granted")
            return
        }
        if (gpsThread != null) {
            Log.i(TAG, "GPS channel already open")
            return
        }
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        locationManager = lm

        val gpsEnabled = try { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) } catch (_: Exception) { false }
        Log.i(TAG, "Location provider: gps=$gpsEnabled")

        // GPS only. NETWORK_PROVIDER was removed: its cell/WiFi fixes are off by
        // kilometers yet report an optimistic accuracy, and they teleported the
        // track — while parked the GPS provider goes quiet (8 m filter) and only
        // network kept firing far-away points that got recorded into the route.
        // Same params as TripInfo (2000ms, 8m), delivered on a dedicated HandlerThread.
        val thread = HandlerThread("dika-gps").apply { start() }
        gpsThread = thread
        registerGpsUpdates(lm, this, thread.looper)

        // A live fix has to be fresh, but a *seed* is the platform's stored last-known position:
        // a car parked in a garage since the last drive still knows where it was left, and that is
        // what answers «where am I» until the chip gets a sky view again. Any enabled provider may
        // hold it — the stock navigator feeds passive/network while our own GPS listener stays quiet.
        val seed = try {
            pickSeedLocation(
                providers = runCatching { lm.allProviders?.toList() ?: emptyList() }.getOrDefault(emptyList()),
                lastKnown = { provider -> runCatching { lm.getLastKnownLocation(provider) }.getOrNull() },
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "getLastKnownLocation permission denied: ${e.message}")
            null
        } catch (e: Exception) {
            Log.w(TAG, "location seed probe failed: ${e.message}")
            null
        }
        lastLocationFix = nextSnapshotOnRestart(lastLocationFix, seed)
        if (seed != null) {
            val seedAgeMs = System.currentTimeMillis() - seed.time
            Log.i(TAG, "location seed: provider=${seed.provider} age=${seedAgeMs / 1000}s")
            // The trip recorder reads [_lastLocation] for its start point: it may only take that
            // point from a position the platform is still confident about, so an old garage seed
            // answers «where am I» without ever becoming the first vertex of a route.
            if (seedAgeMs in 0L..GPS_SEED_TRACK_MAX_AGE_MS) _lastLocation.value = seed
        } else {
            Log.w(TAG, "lastKnownLocation is null")
        }
        watchGpsSilence(lm)

        if (!gpsEnabled) {
            Log.e(TAG, "GPS provider not enabled! Listener registered, waiting for the provider.")
        }
    }

    /**
     * One line when the registration produced nothing: «agent 查不到定位» on a unit whose own map
     * routes normally is either an unbuilt vendor provider (no callback ever) or a car that simply
     * has no sky view (callbacks with a bad fix, which [onLocationChanged] logs). This distinguishes
     * the two without a coordinate in the log (AC-06).
     */
    private fun watchGpsSilence(lm: LocationManager) {
        serviceScope.launch {
            kotlinx.coroutines.delay(GPS_SILENCE_WARN_MS)
            if (lastLocationFix?.isLive == true) return@launch
            Log.w(TAG, "GPS silence: no live fix ${GPS_SILENCE_WARN_MS / 1000}s after register " +
                "enabled=${runCatching { lm.getProviders(true).toList() }.getOrDefault(emptyList())} " +
                "seed=${lastLocationFix?.location?.provider ?: "none"}")
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dika:tracking").apply {
            // Non-reference-counted: each acquire() below just resets the timeout.
            setReferenceCounted(false)
        }
        wakeLockRenewer = WakeLockRenewer(
            scope = serviceScope,
            acquire = { wakeLock?.acquire(WakeLockRenewer.TIMEOUT_MS) },
            release = { wakeLock?.let { if (it.isHeld) it.release() } },
        ).also { it.start() }
    }

    // Re-assert star control on every wake. OpenBYD re-checks on each proxy reconnect; SCREEN_ON /
    // USER_PRESENT is our equivalent wake signal. The work is gated inside ensureStarServiceRunning,
    // so a healthy service is never disturbed.
    private val screenWakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            serviceScope.launch { ensureStarServiceRunning("wake:${intent?.action}") }
            serviceScope.launch { notificationListenerGrant.ensure("wake:${intent?.action}") }
            // Trigger 4: the wireless-debugging dialog can only be confirmed on an awake screen,
            // so a wake is the cheapest moment to re-check whether it was. The manager gates itself.
            val trigger = if (intent?.action == Intent.ACTION_USER_PRESENT) "user_present" else "screen_on"
            serviceScope.launch {
                runCatching { adbRestoreManager.attemptIfNeeded(trigger) }
                    .onFailure { Log.w(TAG, "ADB restore on $trigger failed: ${it.message}") }
            }
        }
    }

    // A no-op unless the cold-boot guard is armed: a normal drive with a dark screen is not touched.
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!coldBootGuard.armed) return
            val interactive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
            val quickBootOff = AutostartTrace.isQuickBootOffNow()
            if (coldBootGuard.onScreenOff(interactive, quickBootOff)) {
                stopForColdBoot(if (quickBootOff) "quickboot_off" else "screen_off")
            }
        }
    }

    private fun registerScreenWakeReceiver() {
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply {
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            ContextCompat.registerReceiver(
                this, screenWakeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            ContextCompat.registerReceiver(
                this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } catch (e: Exception) {
            Log.w(TAG, "screen-wake receiver register failed: ${e.message}")
        }
    }

    private fun unregisterWakeReceivers() {
        try {
            unregisterReceiver(screenWakeReceiver)
            unregisterReceiver(screenOffReceiver)
        } catch (e: Exception) {
            Log.w(TAG, "screen-wake receiver unregister failed: ${e.message}")
        }
    }

    /**
     * Keep the steering-wheel a11y key filter alive when cluster projection OR voice push-to-talk
     * is enabled (both are served by the same SteeringWheelKeyService). The system binds a11y
     * services very early at boot — before our process is ready — so our bind can lose the
     * race and the framework parks the service without retrying. A single early re-assert (the old
     * behaviour) often fired before the race settled. OpenBYD survives the same environment by re-
     * checking until the service is actually RUNNING and re-asserting on every wake, not once. We copy
     * that: verify-and-retry, gated on the TRUE liveness signal (SteeringWheelKeyService.isConnected)
     * plus the framework's running list, so a healthy service is never disturbed.
     */
    // Diagnostic (DiLink 4 / Android 10): once the stuck state is named, poll the service state
    // for ten minutes so a field log shows WHEN it clears (e.g. after the user taps a third-party
    // launcher's privilege button) and whether our process survived (pid). Read-only, one at a time.
    @Volatile private var a11yStuckWatch: kotlinx.coroutines.Job? = null
    private fun startA11yStuckWatch() {
        if (a11yStuckWatch?.isActive == true) return
        a11yStuckWatch = serviceScope.launch {
            val t0 = System.currentTimeMillis()
            var wasRunning = false
            repeat(60) { i ->
                val running = starServiceRunning()
                val listHasUs = runCatching {
                    android.provider.Settings.Secure.getString(contentResolver, "enabled_accessibility_services")
                        ?.contains(packageName) == true
                }.getOrDefault(false)
                Log.i(TAG, "a11y stuck watch +${(System.currentTimeMillis() - t0) / 1000}s: running=$running " +
                    "enabledListHasUs=$listHasUs pid=${android.os.Process.myPid()}")
                if (running && !wasRunning && i > 0) Log.w(TAG, "a11y stuck watch: service came back without our re-assert")
                wasRunning = running
                if (running) return@launch
                kotlinx.coroutines.delay(10_000L)
            }
        }
    }

    /**
     * 555: DiLink's background-apps restriction (`Stopping service due to app idle`) kills
     * TrackingService ~2.5-3 min after the app leaves the screen, and the system then restarts
     * the service into short-lived processes that BootScribe used to misread as a crash loop.
     * Ask the daemon once for the two `RUN_IN_BACKGROUND` appops on our own package (the same
     * allow the owner would set in DiLink settings). The helper command is idempotent and the
     * local check keeps a healthy grant from spawning `appops` on every service start.
     */
    private suspend fun ensureBackgroundExecutionGrant() {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager ?: return
        val allowed = runCatching {
            ops.checkOpNoThrow(
                "android:run_in_background", android.os.Process.myUid(), packageName,
            ) == android.app.AppOpsManager.MODE_ALLOWED
        }.getOrDefault(false)
        if (allowed) return
        val ok = runCatching { helperClient.grantBackgroundExecution() }.getOrDefault(false)
        Log.i(TAG, "background execution grant via daemon: ok=$ok")
        if (ok) Trace.event(TraceArea.APP, "background-grant", "ok" to true)
    }

    /**
     * targetSdk 34: All files access unlocks the same shared-storage File paths the app has always
     * used (Download exports, /storage/emulated/0/energydata, USB logs) on Android 11+. Android 10
     * keeps legacy storage from the manifest and needs no grant.
     */
    private suspend fun ensureAllFilesAccessGrant() {
        if (com.dika.app.util.AllFilesAccess.isGranted()) return
        val ok = runCatching { helperClient.grantAllFilesAccess() }.getOrDefault(false)
        val granted = com.dika.app.util.AllFilesAccess.isGranted()
        Log.i(TAG, "all files access grant via daemon: ok=$ok granted=$granted")
        if (granted) Trace.event(TraceArea.APP, "all-files-grant", "ok" to true)
    }

    /** Android 12+ gates bonded-device reads behind BLUETOOTH_CONNECT; self-grant it like location. */
    private suspend fun ensureBluetoothConnectGrant() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) return
        val ok = runCatching { helperClient.grantBluetoothConnect() }.getOrDefault(false)
        Log.i(TAG, "bluetooth connect grant via daemon: ok=$ok")
    }

    private suspend fun ensureStarServiceRunning(reason: String) {
        val prefs = getSharedPreferences(ClusterProjectionManager.PREFS_NAME, Context.MODE_PRIVATE)
        if (!starServiceNeeded(prefs)) return
        starGrant.ensure(reason)
        // Android 10 (DiLink 3.0/4.0): once our process died while bound, AccessibilityManagerService
        // parks the component in mBindingServices and skips it on every settings rewrite until a
        // package update, force-stop or reboot (AOSP Q updateServicesLocked, "wait for the binding").
        // The daemon's remove+re-add then reports success while the framework never binds. Name the
        // state only when every re-assert succeeded (daemon path healthy) and the service still is
        // not running - all-false re-asserts mean a broken daemon, not a stuck framework.
        val last = GrantSelfHeal.history().lastOrNull { it.name == "star a11y" }
        last?.let {
            Trace.event(TraceArea.APP, "a11y-grant", "reason" to it.reason, "granted" to it.granted,
                "tries" to it.tries, "reasserts" to AutostartTrace.reasserts(it.reasserts))
        }
        val daemonOkButUnbound = last != null && !last.granted &&
            last.reasserts.isNotEmpty() && last.reasserts.all { it }
        if (android.os.Build.VERSION.SDK_INT <= 29 && daemonOkButUnbound && !starServiceRunning()) {
            Log.w(TAG, "star a11y stuck in binding state ($reason): daemon re-asserted the setting " +
                "${last.reasserts.size}x OK but the framework did not bind (AOSP Q mBindingServices)")
            startA11yStuckWatch()
            // Only in-framework way out: IActivityManager.forceStopPackage on ourselves, which runs
            // PackageMonitor.onHandleForceStop and clears mBindingServices. The daemon does it and
            // restarts us, so this call kills our own process - mark the attempt BEFORE it.
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            if (A11yRecoveryGate.shouldAttempt(prefs, nowElapsed)) {
                if (A11yRecoveryGate.markAttempt(prefs, nowElapsed)) {
                    val streak = prefs.getInt(A11yRecoveryGate.KEY_FAIL_STREAK, 0)
                    Log.w(TAG, "star a11y recovery: asking daemon to force-stop + re-bind (streak=$streak)")
                    // The force-stop kills this process: write the line to disk before asking.
                    Trace.event(TraceArea.APP, "a11y-recovery-force-stop", "reason" to reason, "streak" to streak)
                    Trace.flushBlocking(A11Y_RECOVERY_TRACE_FLUSH_MS)
                    // 555: this death is requested by us, not a crash; BootScribe must not strike it.
                    BootScribe.noteCleanStop(this, "a11y_recovery")
                    automationEngine.markSelfRestart()
                    // A model load still running dies with the process: a kill we ask for says
                    // nothing about the model files, so it must not count towards their quarantine.
                    asrLoadGuard.withdrawInFlight()
                    ttsLoadGuard.withdrawInFlight()
                    helperClient.recoverAccessibilityService()
                    // Still alive: the force-stop did not happen, the next process is a real start.
                    automationEngine.clearSelfRestartMark()
                } else {
                    Log.w(TAG, "star a11y recovery: skipped, could not persist the rate-limit mark")
                    Trace.event(TraceArea.APP, "a11y-recovery-refused", "cause" to "mark_not_saved")
                }
            } else {
                val streak = prefs.getInt(A11yRecoveryGate.KEY_FAIL_STREAK, 0)
                val waitMs = A11yRecoveryGate.remainingWaitMs(
                    prefs.getLong(A11yRecoveryGate.KEY_LAST_ATTEMPT_ELAPSED_MS, 0L), nowElapsed, streak)
                Trace.event(TraceArea.APP, "a11y-recovery-refused", "cause" to "rate_limit",
                    "streak" to streak, "wait_ms" to waitMs)
            }
        }
    }

    private suspend fun starServiceNeeded(prefs: android.content.SharedPreferences): Boolean {
        // The split key is caught by the same a11y filter; without this a split-key-only car loses it on boot.
        if (splitPreferences.isSteeringKeyActive()) return true
        // The ADB restore's dialog is confirmed by this service (#440): a car whose ADB dies on
        // reboot needs it bound at boot even when no other feature uses it.
        if (adbRestoreManager.isEnabled() && adbRestoreManager.isSupported()) return true
        val mirrorEnabled = prefs.getBoolean(ClusterProjectionManager.KEY_MIRROR_ENABLED, false)
        // Voice PTT depends on the same a11y service (SteeringWheelKeyService reads "voice" prefs
        // itself); without this, enabling Voice alone never re-binds the service (Finding 3).
        // The fallback must be the Room default: on a fresh install the mirror key is absent, the
        // assistant is on, and a `false` here would leave the service unbound so PTT never fires.
        val voiceEnabled = voiceSettings.current().voiceEnabled
        // The volume-knob play/pause interception lives in the same a11y filter: without the
        // service bound the knob falls back to the firmware's audio-source switch.
        val knobEnabled = prefs.getBoolean(ClusterProjectionManager.KEY_KNOB_PLAY_PAUSE, false)
        // HUD guidance also reads Navigator via this a11y service; gate on CONFIRMED
        // support, not the raw pref, so unsupported cars stay untouched (Codex fix 1).
        if (!mirrorEnabled && !voiceEnabled && !knobEnabled && !hudController.requiresA11y()) {
            // A steering-key rule is caught by the same a11y filter (#262); the DB is read last,
            // only when every cheap check above left the gate closed.
            return steeringKeyRuleEnabled()
        }
        return true
    }

    private suspend fun steeringKeyRuleEnabled(): Boolean =
        runCatching { automationEngine.steeringKeyRuleEnabled() }.getOrElse {
            Log.w(TAG, "steering-key rule check failed, treating as none: ${it.javaClass.simpleName}: ${it.message}")
            false
        }

    private fun notificationListenerGranted(): Boolean {
        val component = ComponentName(this, com.dika.app.media.MediaSessionListenerService::class.java)
        return getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(component) == true
    }

    /**
     * RUNNING when our service reports it is connected (true liveness) OR the framework lists it in
     * the currently-bound a11y set. Mirrors OpenBYD getStatus(): either signal counts as alive.
     */
    private fun starServiceRunning(): Boolean =
        com.dika.app.cluster.SteeringWheelKeyService.isConnected || starServiceBound()

    /** True when our steering-wheel service is in the framework's currently-bound a11y set. */
    private fun starServiceBound(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
        val ours = ComponentName.unflattenFromString(
            com.dika.app.helper.HelperBinderProtocol.ACCESSIBILITY_SERVICE_COMPONENT
        ) ?: return false
        return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { ComponentName.unflattenFromString(it.id ?: "") == ours }
    }

    private fun createNotificationChannel() = NotificationChannels.create(this, appStrings.context)

    /** The tracking notification channels, also re-registered on a language change. */
    object NotificationChannels {
        /**
         * Creates both tracking channels, or renames them: the same ids update the names and the
         * descriptions to [strings], a context in the app language.
         */
        fun create(context: Context, strings: Context) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                strings.getString(R.string.notif_channel_tracking_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = strings.getString(R.string.notif_channel_tracking_desc)
                setShowBadge(false)
            }
            val quiet = NotificationChannel(
                QUIET_CHANNEL_ID,
                strings.getString(R.string.notif_channel_tracking_quiet_name),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = strings.getString(R.string.notif_channel_tracking_quiet_desc)
                setShowBadge(false)
            }
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
            nm.createNotificationChannel(quiet)
        }
    }

    private fun activeChannelId(): String {
        val quiet = getSharedPreferences(ClusterProjectionManager.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_QUIET_NOTIFICATION, false)
        return if (quiet) QUIET_CHANNEL_ID else CHANNEL_ID
    }

    private fun buildNotification(text: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, activeChannelId())
            .setContentTitle("DiKa")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(data: DiParsData) {
        val parts = mutableListOf<String>()

        // Block 1: запас (SOC + оценка km) + t°бат
        val socStr = data.soc?.let { "$it%" } ?: "—"
        val rangeKm = _lastRangeKm.value
        val rangeStr = rangeKm?.let { appStrings.get(R.string.service_notification_range_suffix, it) } ?: ""
        val tempStr = data.avgBatTemp?.let { appStrings.get(R.string.service_notification_bat_temp_suffix, it) } ?: ""
        parts += appStrings.get(R.string.service_notification_soc_line, socStr, rangeStr, tempStr)

        // Block 2: 12V
        data.voltage12v?.let {
            parts += appStrings.get(R.string.service_notification_voltage, it)
        }

        val text = parts.joinToString(" | ")
        if (text == lastNotificationText) return
        lastNotificationText = text
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }
}

/** GPS listener registration, whatever the provider state at this instant (#361): DiLink 3.0/4.0
 *  switch the provider off with the ignition, and a service created during an ignition-off wake
 *  lives on into the next drive. Android keeps a request made for a disabled provider and starts
 *  delivering once it comes back on. A unit with no GPS provider at all throws; that is logged. */
@Suppress("TooGenericExceptionCaught") // a vendor LocationManager must not take the service down
internal fun registerGpsUpdates(lm: LocationManager, listener: LocationListener, looper: Looper) {
    try {
        lm.requestLocationUpdates(
            LocationManager.GPS_PROVIDER,
            2000L, 8.0f,
            listener, looper
        )
        Log.i("TrackingService", "requestLocationUpdates(GPS_PROVIDER) registered")
    } catch (e: SecurityException) {
        Log.e("TrackingService", "GPS permission denied: ${e.message}", e)
    } catch (e: Exception) {
        Log.e("TrackingService", "GPS provider registration failed: ${e.message}", e)
    }
}

/** [TrackingService.lastLocationFix] at service (re)start: a fresh [lastKnown] seed replaces it,
 *  never live; with no fresh seed (GPS off, or no fix yet), [previous] is kept but demoted to
 *  not-live, since a seed from a prior run of the same process is not this run's data either.
 *  Pure top-level function (not a Companion member, to stay under detekt's function-count
 *  threshold there) so a restart never leaves a stale point wrongly marked live. */
internal fun nextSnapshotOnRestart(
    previous: TrackingService.LocationFix?,
    lastKnown: Location?,
): TrackingService.LocationFix? =
    lastKnown?.let { TrackingService.LocationFix(it, isLive = false) } ?: previous?.copy(isLive = false)

/** A live GNSS fix older than this no longer describes the car's current position. */
internal const val GPS_MAX_AGE_MS = 30_000L

/**
 * A platform last-known position (the seed) may be this old and still answer «where am I»: a car
 * parked in a garage since the last drive keeps the fix it took on the way in, while its GNSS chip
 * delivers nothing until it sees sky.
 */
internal const val GPS_SEED_MAX_AGE_MS = 30 * 60_000L

/** A seed this coarse is a district, not a position; the agent is told the age either way. */
internal const val GPS_SEED_MAX_ACCURACY_M = 500f

/** Only a seed fresher than this may become the trip recorder's start point. */
internal const val GPS_SEED_TRACK_MAX_AGE_MS = 5 * 60_000L

/** Warn once when the GPS listener was registered but the vendor provider never called back. */
internal const val GPS_SILENCE_WARN_MS = 60_000L

/**
 * Age of a platform last-known position: the monotonic stamp when it belongs to this boot, the
 * wall clock when it came from before a reboot (LocationManager persists fixes across boots, and a
 * pre-reboot monotonic value would look like a fix from the future).
 */
internal fun seedFixAgeMs(
    location: Location,
    nowElapsedNanos: Long = SystemClock.elapsedRealtimeNanos(),
    nowWallMs: Long = System.currentTimeMillis(),
): Long {
    val stamp = location.elapsedRealtimeNanos
    return if (stamp in 1L..nowElapsedNanos) (nowElapsedNanos - stamp) / 1_000_000L
    else (nowWallMs - location.time).coerceAtLeast(0L)
}

/**
 * Gate for a *seed* position — deliberately looser than [isUsableGpsFix]: age up to
 * [GPS_SEED_MAX_AGE_MS] and accuracy up to [GPS_SEED_MAX_ACCURACY_M]. Still rejects the (0,0)
 * Null Island, out-of-range and non-finite coordinates.
 */
internal fun isUsableSeedFix(
    location: Location,
    maxAgeMs: Long = GPS_SEED_MAX_AGE_MS,
    nowElapsedNanos: Long = SystemClock.elapsedRealtimeNanos(),
    nowWallMs: Long = System.currentTimeMillis(),
): Boolean {
    val lat = location.latitude
    val lon = location.longitude
    if (!lat.isFinite() || !lon.isFinite()) return false
    if (lat == 0.0 && lon == 0.0) return false
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
    if (location.hasAccuracy() && location.accuracy > GPS_SEED_MAX_ACCURACY_M) return false
    return seedFixAgeMs(location, nowElapsedNanos, nowWallMs) <= maxAgeMs
}

/**
 * The freshest usable last-known position across [providers]: the GPS provider is often empty on a
 * parked DiLink while passive or network still hold the fix the stock navigator took, and that is
 * the position the driver means when he asks where the car is.
 */
internal fun pickSeedLocation(
    providers: List<String>,
    lastKnown: (String) -> Location?,
    maxAgeMs: Long = GPS_SEED_MAX_AGE_MS,
    nowElapsedNanos: Long = SystemClock.elapsedRealtimeNanos(),
    nowWallMs: Long = System.currentTimeMillis(),
): Location? = providers.asSequence()
    .mapNotNull { provider -> runCatching { lastKnown(provider) }.getOrNull() }
    .filter { isUsableSeedFix(it, maxAgeMs, nowElapsedNanos, nowWallMs) }
    .minByOrNull { seedFixAgeMs(it, nowElapsedNanos, nowWallMs) }

/** Fixes claiming worse accuracy than this are noise (urban canyon, cold start, bad sky view). */
internal const val GPS_MAX_ACCURACY_M = 100.0f

/**
 * Gate for a GNSS fix before it may update [TrackingService.lastLocation],
 * [TrackingService.recentTrack] or the trip recorder: current (monotonic clock, so an NTP
 * step never makes a fix look stale), precise enough, and not the (0,0) Null Island a cold
 * chip reports before its first solution. A fix without an accuracy figure is accepted —
 * not every vendor provider fills it, and dropping those would disable GPS on that unit.
 */
internal fun isUsableGpsFix(
    location: Location,
    nowElapsedNanos: Long = SystemClock.elapsedRealtimeNanos(),
): Boolean {
    val lat = location.latitude
    val lon = location.longitude
    if (!lat.isFinite() || !lon.isFinite()) return false
    if (lat == 0.0 && lon == 0.0) return false
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
    if (location.hasAccuracy() && location.accuracy > GPS_MAX_ACCURACY_M) return false
    val fixNanos = location.elapsedRealtimeNanos
    if (fixNanos > 0L) {
        val ageNanos = nowElapsedNanos - fixNanos
        if (ageNanos < 0L || ageNanos > GPS_MAX_AGE_MS * 1_000_000L) return false
    }
    return true
}

/**
 * Копия [telemetry] с GPS-полями. Базовый payload координат не содержит —
 * тумблер «отправлять координаты» включается отдельно, и без него копия не нужна.
 */
internal fun withLocation(telemetry: JSONObject, location: Location?): JSONObject {
    if (location == null) return telemetry
    return JSONObject(telemetry.toString()).apply {
        put("lat", location.latitude)
        put("lon", location.longitude)
        if (location.hasBearing()) put("heading", location.bearing.toDouble())
    }
}
