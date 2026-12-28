package com.dika.app.diagnostics

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import com.dika.app.BuildConfig
import com.dika.app.util.CrashLog
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

/**
 * Crash-loop lifeline, read at the very start of Application.onCreate.
 *
 * Field record 2026-12-19 (Song Pro DM-i): after the 155 MB recognition model was downloaded,
 * every app start died during the voice-model warm-up, before any Settings screen could be
 * reached — so the owner could neither export a diagnostic log nor read the stored crash.
 *
 * Two things fix that:
 *  1. Every start appends a short boot report (disk space, guard state, and the CrashLog text
 *     persisted by the uncaught handler) to Download/dika_boot.txt — readable from the head
 *     unit's file manager without the app's UI ever opening.
 *  2. If the previous start never reported [markStable], this start treats the voice pipeline as
 *     guilty until proven innocent: [voiceSkipped] gates VoiceGate off, which stops the ASR/TTS
 *     pre-warm and the wake loop for this boot so the app can actually open. A start that reaches
 *     [markStable] clears the strike and voice returns on the next boot.
 */
@Suppress("TooManyFunctions") // single diagnostics facade for boot, crash and wake reports
object BootScribe {
    private const val TAG = "BootScribe"

    internal const val PREFS_NAME = "boot_watchdog"
    internal const val KEY_STABLE = "stable"
    internal const val KEY_DEATHS = "quick_deaths"
    internal const val KEY_SKIP = "voice_skip"
    internal const val KEY_LAST_START_WALL = "last_start_wall"
    internal const val KEY_LAST_ALIVE_RT = "last_alive_rt"
    internal const val KEY_SERVICE_RT = "service_start_rt"
    internal const val KEY_ABNORMAL_BOOT = "abnormal_boot"
    internal const val KEY_VOICE_STAGE = "voice_stage"
    internal const val KEY_CLEAN_STOP = "clean_stop"
    internal const val KEY_LAST_VERSION = "last_version_code"

    /** APK `lastUpdateTime` of the build this history belongs to: re-installing a build with the
     * same versionCode (a quick rebuild sideloaded from USB) still starts with a clean slate. */
    internal const val KEY_LAST_INSTALLED_AT = "last_installed_at"
    // KEY_WAKE_REPORT_DAY is gone with the daily heartbeat: a wake snapshot is now sent only behind an
    // abnormal boot, so the day it last went out decides nothing. Its stored value is harmless debris.
    internal const val KEY_WAKE_REPORT_STATE = "last_wake_report_state"
    internal const val KEY_WAKE_REPORT_AT = "last_wake_report_at"
    /** The pid of the process that started last: the id column its logcat lines carry, which is how the
     *  next start's report finds them once this process has filled the buffer with its own. */
    internal const val KEY_LAST_PID = "last_pid"
    /** Speech handed to the native engine that never came back: a `SHERPA_ONNX_EXIT` inside
     *  synthesis kills the process without a Java throwable, so CrashLog stays empty and a death
     *  past the 120 s stability mark is invisible. This pair is the only trace it leaves. */
    internal const val KEY_SPEECH_CHARS = "speech_inflight_chars"
    internal const val KEY_SPEECH_VOICE = "speech_inflight_voice"
    internal const val KEY_SPEECH_AT = "speech_inflight_at"
    /** The keyword-spotter model route stamped just before the native constructor: `file` (staged
     *  copies) or `asset` (AssetManager), plus what staging left on disk. Consumed by the next boot's
     *  report so a native death names the route it died on. */
    internal const val KEY_SPOTTER_MODE = "spotter_mode"
    internal const val KEY_SPOTTER_STAGED = "spotter_staged"
    internal const val KEY_REPORT_NAME = "dika_boot.txt"

    /** The stage the previous process last stamped, as [onAppStart] read it. Kept for the wake
     *  snapshot and diagnostic dump, which are composed in this process rather than the boot report. */
    @Volatile internal var lastPrevStage: String = "-"
        private set

    /** Single source for persisted lifecycle stages — a typo here would silently change verdicts. */
    object Stage {
        const val APP = "app"
        const val SERVICE = "svc"
        const val STABLE = "stable"
        const val INSTALLED = "installed"
        const val ASR_WARM = "asr_warm"
        const val ASR_READY = "asr_ready"
        const val TTS_WARM = "tts_warm"
        const val TTS_READY = "tts_ready"
        const val WAKE_START = "wake_start"
        const val COEXIST = "coexist"
        const val TAKEOVER = "takeover"
        const val SPOTTER = "spotter"
        const val SPOTTER_BUILD = "spotter_build"
        const val FRAME1 = "frame1"
        const val STOP_PREFIX = "stop:"
    }

    /**
     * Stages that only a voice-model / wake-takeover startup can be in. A short-lived service whose
     * last stage is NOT one of these died to the car's own idle/force-stop handler — a routine kill
     * on DiLink (field 2026-12-20 15:4x: `Stopping service due to app idle` restarted the process
     * and stopped it again 16 s later, so every restart looked like a young death and the third
     * boot stayed muted forever). Only genuine voice-startup deaths may strike.
     */
    internal val VOICE_STAGES = setOf(
        Stage.ASR_WARM, Stage.TTS_WARM, Stage.COEXIST, Stage.TAKEOVER, Stage.SPOTTER,
        Stage.SPOTTER_BUILD,
    )

    /** The service heartbeats its monotonic clock this often; the next start measures the last
     *  process's LIVED time with it (553). */
    private const val ALIVE_BEAT_MS = 10_000L

    /** Field 2026-12-20 (552): the driver installs, tests for two minutes and leaves; the service
     *  is then alive when the head unit powers down, and the NEXT start counted that as another
     *  early death — arming the voice skip against a crash loop that no longer exists. A crash
     *  loop looks different: the avenger killed the process within seconds of its service coming
     *  up (Song Pro: 2-3 s after the disable). Only a life shorter than this counts as a death. */
    internal const val QUICK_DEATH_MS = 45_000L

    /** CrashLog stamps whole seconds; allow the crash stamp to land this much BEFORE the recorded
     *  start (same-second rounding) and still call it fresh. */
    internal const val CRASH_STAMP_SLACK_MS = 2_000L

    /** Consecutive starts that never reached markStable before voice is skipped. One strike is
     *  tolerated: a single transient kill should not mute the assistant. */
    internal const val SKIP_AFTER = 2

    /** The service survived this long into the boot: the crash loop is broken (or was never about
     *  the voice path); the strike is cleared at the next onAppStart by the stable flag. */
    private const val STABLE_DELAY_MS = 120_000L

    /** Shortest distance between two wake-state reports of a CHANGED state. The service re-posts on
     *  every profile publication and on a driver's switch, and a burst of profile revisions (fid
     *  catalog, kind monitor, autoType — all landing within seconds of each other) must stay one
     *  upload, not four. */
    internal const val WAKE_REPORT_MIN_GAP_MS = 5 * 60_000L

    /** Serialises the wake-report gate + stamp so concurrent posters cannot both pass it. */
    private val wakeReportLock = Any()

    /** Serialises the upload fingerprint check + stamp so two report threads cannot both post it. */
    private val uploadDedupeLock = Any()
    private const val KEY_LAST_UPLOAD_HASH = "last_upload_hash_"
    private const val HEX_CHARS = "0123456789abcdef"
    private val UPLOAD_STAMP_RE = Regex("""\b\d{8}_\d{6}\b""")
    private val BOOT_STAMP_RE = Regex("""\b\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\b""")

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Pure strike arithmetic for [onAppStart] (553): an unstabilized previous process counts a
     * death ONLY on evidence — [quickDeath] from [serviceDiedYoung] or [freshCrash]. A short
     * trip that ended at a powered-down head unit, and a service-less process the daemon spawned
     * and Android idled out, are not crash loops; refusing to strike either is what keeps the
     * voice pipeline alive for drivers who test in two-minute visits.
     */
    internal fun decide(prevStable: Boolean, prevDeaths: Int, quickDeath: Boolean): Pair<Int, Boolean> {
        val deaths = when {
            prevStable -> 0
            quickDeath -> prevDeaths + 1
            else -> 0
        }
        return deaths to (deaths >= SKIP_AFTER)
    }

    /**
     * 554: did the previous process's SERVICE die young? Broadcast-spawned processes (the daemon
     * announce, a pending intent) run Application.onCreate for milliseconds and are idled out —
     * they never stamp [KEY_SERVICE_RT], so they stay invisible here. A service that started and
     * whose heartbeat never advanced past its start died before the first beat (~10 s) — young.
     * Otherwise the last beat minus the service start is the demonstrated life, measured on one
     * monotonic clock, so a reboot leaves no false record either (the new service start resets
     * both stamps).
     */
    internal fun serviceDiedYoung(serviceRt: Long, aliveRt: Long): Boolean {
        if (serviceRt == 0L) return false
        return aliveRt <= serviceRt || aliveRt - serviceRt < QUICK_DEATH_MS
    }

    /**
     * 554: is the newest CrashLog entry from the previous process's lifetime? The uncaught handler
     * commits the wall-clock stamp before the process dies; [lastStartWall] is this store's own
     * stamp from that start. A fresh entry means the previous death was a real Java crash — no
     * lifetime guessing. The slack covers second-granularity stamps landing at the same instant.
     */
    internal fun freshCrash(crashWall: Long, lastStartWall: Long): Boolean =
        lastStartWall != 0L && crashWall != 0L && crashWall >= lastStartWall - CRASH_STAMP_SLACK_MS

    /** 555: could the previous process have been killed by the voice startup at all? */
    internal fun isVoiceDeathStage(stage: String?): Boolean = stage in VOICE_STAGES

    /**
     * 555: strike evidence. A fresh Java crash always counts. A young service death counts only
     * when the previous process was inside a voice-startup stage and did not ask to be stopped:
     * DiLink stops background services due to app idle and the Android 10 a11y recovery force-stops
     * us on purpose; both restart the service into a short-lived process and are not voice crashes.
     */
    internal fun deathEvidence(
        prevStage: String?,
        quickDeath: Boolean,
        freshCrash: Boolean,
        cleanStop: Boolean,
    ): Boolean = freshCrash || (!cleanStop && quickDeath && isVoiceDeathStage(prevStage))

    /**
     * Pure gate: is this wake snapshot worth recording locally at all? The service posts from two
     * coroutines (the stability timer and the state collector) on every profile publication and on a
     * 60 s beat, so an unchanged state -- or one that changed again inside the minimum gap -- is not
     * worth another append (RXBNDF: identical 525 B wakereports every minute for hours).
     */
    internal fun wakeRecordDue(changed: Boolean, due: Boolean): Boolean = changed && due

    /**
     * Pure gate: does this wake snapshot leave the car? Only a boot that followed a death.
     *
     * Normal operation is recorded and never uploaded. The old gate let the first snapshot of every
     * process and the first of every day out unconditionally, as a "did the wake loop even start
     * today" heartbeat -- with a live fleet that heartbeat is automatic traffic and site storage spent
     * on cars that are working, and the question it answered is answered by the crash report the
     * moment one of them actually stops working.
     */
    internal fun wakeUploadDue(abnormal: Boolean): Boolean = abnormal

    /**
     * The in-flight-speech line of the next boot's report, from the stamp [noteSpeechBegin] left
     * behind. Null when nothing was in flight — the normal case. [nowWall] is read at the start, so
     * a stamp from a previous boot (hours old) is still reported: a death inside synthesis is worth
     * naming however long the head unit sat off afterwards.
     */
    internal fun speechDeathLine(chars: Int, voice: String, atWall: Long, nowWall: Long): String? {
        if (chars <= 0) return null
        val held = if (atWall <= 0L) 0L else (nowWall - atWall).coerceAtLeast(0L) / 1000L
        return "speech in flight at death: chars=$chars voice=$voice held=${held}s"
    }

    /**
     * 560: is an in-flight speech stamp evidence the previous process died inside a native synthesis
     * call? Same rule as [freshCrash]: the stamp must have been written during the previous process's
     * lifetime (its wall time is not older than that process's start stamp), so a stamp left over
     * from an even earlier boot cannot strike this one. A match means the C++ frontend terminated
     * the process (`SHERPA_ONNX_EXIT(-1)`) — release builds died there on every read-aloud until the
     * R8 keep rule named the callback's real package, and without this evidence the watchdog counted
     * those deaths as zero (`prev_stage=tts_ready` is not a voice-startup stage).
     */
    internal fun speechInFlightEvidence(stampWall: Long, lastStartWall: Long): Boolean =
        stampWall > 0L && lastStartWall != 0L && stampWall >= lastStartWall - CRASH_STAMP_SLACK_MS

    /** Wall time of the newest CrashLog entry, 0 when the log is empty or unparseable. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException", "MagicNumber") // best-effort timestamp
    private fun lastCrashWall(context: Context): Long = try {
        CrashLog.read(context).firstOrNull()?.lineSequence()?.firstOrNull()?.let { line ->
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .parse(line.trim())?.time
        } ?: 0L
    } catch (e: Exception) {
        0L
    }

    /** What the previous lifetime's stamps say about how it ended, all judged against `sameBuild`. */
    private data class PriorDeath(
        val fresh: Boolean,
        val quick: Boolean,
        val speechDeath: Boolean,
        val strike: Boolean,
    )

    private fun priorDeath(context: Context, p: SharedPreferences, sameBuild: Boolean): PriorDeath {
        val prevStage = p.getString(KEY_VOICE_STAGE, "") ?: ""
        val cleanStop = p.getBoolean(KEY_CLEAN_STOP, false)
        val lastStartWall = p.getLong(KEY_LAST_START_WALL, 0L)
        val fresh = sameBuild && freshCrash(lastCrashWall(context), lastStartWall)
        // 560: the native TTS exit(-1) leaves no Java throwable; the in-flight speech stamp is the
        // only evidence it happened, and it has to count exactly like a recorded Java crash.
        val speechDeath = sameBuild &&
            speechInFlightEvidence(p.getLong(KEY_SPEECH_AT, 0L), lastStartWall)
        val quick = sameBuild &&
            serviceDiedYoung(p.getLong(KEY_SERVICE_RT, 0L), p.getLong(KEY_LAST_ALIVE_RT, 0L))
        return PriorDeath(
            fresh = fresh,
            quick = quick,
            speechDeath = speechDeath,
            strike = deathEvidence(prevStage, quick, fresh || speechDeath, cleanStop),
        )
    }

    fun onAppStart(context: Context) {
        val p = prefs(context)
        val nowWall = System.currentTimeMillis()
        // A new build starts with a clean slate even if MY_PACKAGE_REPLACED never reached the
        // receiver (direct adb install, package replaced while stopped): its crash history belongs
        // to the old build, and a stale voice_skip must not survive the upgrade. `lastUpdateTime`
        // also catches a rebuilt APK that keeps the same versionCode.
        val installedAt = installedAt(context)
        val sameBuild = p.getInt(KEY_LAST_VERSION, 0) == BuildConfig.VERSION_CODE &&
            p.getLong(KEY_LAST_INSTALLED_AT, installedAt) == installedAt
        val prevStage = p.getString(KEY_VOICE_STAGE, "") ?: ""
        val cleanStop = p.getBoolean(KEY_CLEAN_STOP, false)
        val prior = priorDeath(context, p, sameBuild)
        val speech = inflightSpeech(p, nowWall)
        val spotter = p.getString(KEY_SPOTTER_MODE, null)?.let { mode ->
            "mode=$mode staged=${p.getString(KEY_SPOTTER_STAGED, "-")}"
        }
        lastPrevStage = prevStage.ifEmpty { "-" }
        val strike = prior.strike
        // The process this start's report has to explain: its id is the only thing that picks its own
        // logcat lines out of a buffer the new process fills with start-up noise within a second, and our
        // tags (`WakeWord`, `SherpaTtsEngine`) never name the package. Read before the stamp below moves.
        val prevPid = p.getInt(KEY_LAST_PID, 0)
        val (deaths, skip) = decide(
            prevStable = sameBuild && p.getBoolean(KEY_STABLE, true),
            prevDeaths = p.getInt(KEY_DEATHS, 0),
            quickDeath = strike,
        )
        if (strike && skip) Log.w(TAG, "crash loop suspected ($deaths strikes, prev_stage=$prevStage): voice auto-start skipped")
        else if (sameBuild && !p.getBoolean(KEY_STABLE, true) && !strike) {
            Log.i(TAG, "previous process was not struck (stage=$prevStage quick=${prior.quick} " +
                "fresh=${prior.fresh} speech=${prior.speechDeath} clean=$cleanStop): strike cleared")
        }
        // commit(), not apply(): a crash-loop process may die before an async write lands.
        val edit = p.edit()
            .putBoolean(KEY_STABLE, false)
            .putInt(KEY_DEATHS, deaths)
            .putBoolean(KEY_SKIP, skip)
            .putBoolean(KEY_ABNORMAL_BOOT, deaths >= 1 || skip)
            .putLong(KEY_LAST_START_WALL, nowWall)
            .putString(KEY_VOICE_STAGE, Stage.APP)
            .putBoolean(KEY_CLEAN_STOP, false)
            .putInt(KEY_LAST_VERSION, BuildConfig.VERSION_CODE)
            .putInt(KEY_LAST_PID, android.os.Process.myPid())
            .putLong(KEY_LAST_INSTALLED_AT, installedAt)
        if (speech != null) {
            // Consume the stamp here (not in the report thread) so the next boot cannot read it again.
            edit.remove(KEY_SPEECH_CHARS).remove(KEY_SPEECH_VOICE).remove(KEY_SPEECH_AT)
        }
        if (spotter != null) {
            // Same consumption rule as the speech stamp: one boot's spotter route explains that boot.
            edit.remove(KEY_SPOTTER_MODE).remove(KEY_SPOTTER_STAGED)
        }
        edit.commit()
        Thread({ report(context, prevStage, cleanStop, speech, prevPid, prior.fresh, spotter) }, "boot-scribe")
            .also { it.isDaemon = true }.start()
    }

    /** Only this boot's own anomaly pays for an automatic upload — a stale CrashLog line from
     *  yesterday must not make every later boot upload the same report. */
    internal fun shouldAutoUploadBootReport(deaths: Int, freshCrash: Boolean, speechDeath: Boolean): Boolean =
        deaths >= 1 || freshCrash || speechDeath

    /**
     * 555: this process asked to be stopped (service onDestroy, cold-boot stop, or the Android 10
     * a11y recovery that force-stops our own package). The next start must not read it as a crash.
     */
    fun noteCleanStop(context: Context, reason: String) {
        runCatching {
            prefs(context).edit()
                .putBoolean(KEY_CLEAN_STOP, true)
                .putString(KEY_VOICE_STAGE, Stage.STOP_PREFIX + reason)
                .commit()
        }
    }

    @Suppress("DEPRECATION") // packageInfo(path, flags) is the only form on API 29
    private fun installedAt(context: Context): Long = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    }.getOrDefault(0L)

    /** A new APK build carries its own crash-loop history: clear strikes/skip on package replace. */
    fun clearStrikes(context: Context) {
        runCatching {
            prefs(context).edit()
                .putBoolean(KEY_STABLE, true)
                .putInt(KEY_DEATHS, 0)
                .putBoolean(KEY_SKIP, false)
                .putBoolean(KEY_ABNORMAL_BOOT, false)
                .putBoolean(KEY_CLEAN_STOP, false)
                .putString(KEY_VOICE_STAGE, Stage.INSTALLED)
                .remove(KEY_SPOTTER_MODE)
                .remove(KEY_SPOTTER_STAGED)
                .commit()
        }
    }

    /**
     * The service — the component the watchdog actually protects — came up (554). Stamps its own
     * start on the monotonic clock and clears the old heartbeat, so [serviceDiedYoung] measures
     * the live service's life, not an app-start the daemon broadcast happened to write.
     */
    fun onServiceStart(context: Context) {
        prefs(context).edit()
            .putLong(KEY_SERVICE_RT, SystemClock.elapsedRealtime())
            .putLong(KEY_LAST_ALIVE_RT, 0L)
            .putString(KEY_VOICE_STAGE, Stage.SERVICE)
            .commit()
    }

    /** 554 breadcrumb: the voice pipeline stamps each milestone; the next boot's report shows
     *  where a silent death landed ("stage=coexist" = died between the system-uid answer and the
     *  first microphone frame). Written on a path that must never fail.
     *
     *  commit(), not apply(): the stage it records exists precisely to explain a death that never
     *  returns to the JVM — a sherpa `exit()` kills the process before an async write has flushed,
     *  and the report then reads as if the pipeline never got that far (554, 2026-12-22). */
    fun noteStage(context: Context, stage: String) {
        runCatching { prefs(context).edit().putString(KEY_VOICE_STAGE, stage).commit() }
    }

    /**
     * The keyword spotter is about to be built: record how it will be fed and what staging left on
     * disk, so a process that ends inside the native constructor still leaves that route behind for
     * the next boot's report.
     */
    fun noteSpotterBuild(context: Context, mode: String, staged: String) {
        runCatching {
            prefs(context).edit()
                .putString(KEY_SPOTTER_MODE, mode)
                .putString(KEY_SPOTTER_STAGED, staged)
                .commit()
        }
    }

    /**
     * Speech handed to the TTS engine. sherpa-onnx answers a bad request with `exit(-1)`
     * (`SHERPA_ONNX_EXIT` in its C++ frontend), not with a Java throwable: the process is simply
     * gone, CrashLog records nothing, and because the watchdog only strikes on a service that died
     * young, a reply read aloud 10 minutes into a drive leaves NO trace at all (owner report
     * 2026-12-21: "agent 生成文案，语音读取文案会闪退" with `deaths=0` and no bootreport).
     *
     * [noteSpeechBegin] stamps what was being synthesized, [noteSpeechDone] clears it. A start that
     * finds an uncleared stamp knows the previous process died inside synthesis, and says so in its
     * boot report — which also forces that report up to the site.
     */
    fun noteSpeechBegin(context: Context, chars: Int, voice: String) {
        // In-memory only, so it costs nothing beside the commit() below: it marks this utterance's
        // window for CaptureWindow, which decides whether a raw-logcat fault window would be worth
        // having open at all.
        CaptureWindow.noteSpeechBegin(System.currentTimeMillis())
        runCatching {
            prefs(context).edit()
                .putInt(KEY_SPEECH_CHARS, chars)
                .putString(KEY_SPEECH_VOICE, voice)
                .putLong(KEY_SPEECH_AT, System.currentTimeMillis())
                .commit()
        }
    }

    /** The synthesis call came back. Clears the in-flight stamp; a death after this is not the TTS. */
    fun noteSpeechDone(context: Context) {
        CaptureWindow.noteSpeechEnd(System.currentTimeMillis())
        runCatching {
            prefs(context).edit()
                .remove(KEY_SPEECH_CHARS).remove(KEY_SPEECH_VOICE).remove(KEY_SPEECH_AT)
                .commit()
        }
    }

    /** The speech the previous process was handing the native engine when it died, null if none. */
    internal fun inflightSpeech(p: SharedPreferences, nowWall: Long = System.currentTimeMillis()): String? =
        speechDeathLine(
            chars = p.getInt(KEY_SPEECH_CHARS, 0),
            voice = p.getString(KEY_SPEECH_VOICE, "-") ?: "-",
            atWall = p.getLong(KEY_SPEECH_AT, 0L),
            nowWall = nowWall,
        )

    @Volatile private var lastBeatRt = 0L

    /** The service's 10 s heartbeat, throttled in-process (553): the next start reads the last
     *  beat against the last start to tell a young crash from a powered-down parked car. */
    fun noteAlive(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastBeatRt < ALIVE_BEAT_MS) return
        lastBeatRt = now
        runCatching { prefs(context).edit().putLong(KEY_LAST_ALIVE_RT, now).apply() }
    }

    fun markStable(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(KEY_SKIP, false)) {
            Log.w(TAG, "stable after a voice-skipped boot; voice returns on the next start")
        }
        p.edit().putBoolean(KEY_STABLE, true).putInt(KEY_DEATHS, 0).putBoolean(KEY_SKIP, false)
            .putString(KEY_VOICE_STAGE, Stage.STABLE).commit()
    }

    /** True while the previous boot crashed before stabilizing: automatic voice starts (pre-warm,
     *  wake loop) are skipped, while a driver's own PTT press still works. Cleared by the first
     *  [markStable] boot or a package replacement. */
    fun voiceSkipped(context: Context): Boolean = prefs(context).getBoolean(KEY_SKIP, false)

    /** The last wake-loop snapshot, kept in memory for the diagnostic dump (the writer has no
     *  WakeWordRuntime dependency); empty until the service posts the first one. */
    @Volatile
    var lastWakeSnapshot: String = ""
        private set

    /**
     * Auto-report of the wake state — the owner's ask 2026-12-20: "启动自动记录语音唤起状态并上传",
     * so a "迪卡听不见" report needs neither a stick nor the UI. The service posts it once it is
     * stable and again whenever [stateKey] changes: the wake loop flipping branches, the driver
     * flipping the switch, or the CAR PROFILE applying a configuration block later than the 120 s
     * stamp. That last one is why a single per-boot report was not enough — Song Pro RAGJ76
     * (2026-12-21) reported `profile=- windows=FID_POSITION`, which was simply the state before
     * autoType arrived, and it read as "the block never matched" to whoever looked at it.
     *
     * [stateKey] is the stable half of the snapshot (never the hit counters, which move on their
     * own). A report goes out on the first call of every process, on a new day, on a boot that
     * followed a death, and on a changed state at most once per [WAKE_REPORT_MIN_GAP_MS].
     */
    @Suppress("TooGenericExceptionCaught") // best-effort file append; the report must still upload
    fun wakeSnapshot(context: Context, snapshot: String, stateKey: String = snapshot) {
        lastWakeSnapshot = snapshot
        val p = prefs(context)
        val now = System.currentTimeMillis()
        // The gate and the stamp are one critical section: the service posts from two coroutines
        // (the stability timer and the state collector), and a check-then-stamp race let both read
        // "not reported yet" and upload the same state twice in one second (RAGJ76, 01:04:41 ×3).
        // 554: markStable zeroes deaths/skip moments before this runs, which made the abnormal bypass
        // dead code -- a stable boot after a rough one was throttled away (Song Pro 12:48:49). The
        // flag is therefore read here, at the start, while the truth is still in hand.
        val (record, send) = synchronized(wakeReportLock) {
            val abnormal = p.getBoolean(KEY_ABNORMAL_BOOT, false)
            val changed = p.getString(KEY_WAKE_REPORT_STATE, "") != stateKey
            val due = now - p.getLong(KEY_WAKE_REPORT_AT, 0L) >= WAKE_REPORT_MIN_GAP_MS
            if (!wakeRecordDue(changed, due)) {
                false to false
            } else {
                val edit = p.edit().putString(KEY_WAKE_REPORT_STATE, stateKey).putLong(KEY_WAKE_REPORT_AT, now)
                // The rough-boot bypass is for that boot's one report, not every 60 s beat afterwards
                // (RXBNDF, 2026-12-24: identical 525 B wakereports every minute for hours).
                if (abnormal) edit.putBoolean(KEY_ABNORMAL_BOOT, false)
                edit.commit()
                true to wakeUploadDue(abnormal)
            }
        }
        if (!record) return
        Thread({
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val body = "wake_state $stamp ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) " +
                "model=${Build.MODEL} code=${DeviceCode.get(context)} deaths=${p.getInt(KEY_DEATHS, 0)} " +
                "skip=${p.getBoolean(KEY_SKIP, false)} ${profileTag(context)}\n$snapshot\n"
            try {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val file = if (dir != null && dir.isDirectory) File(dir, KEY_REPORT_NAME)
                    else File("/storage/emulated/0/Download", KEY_REPORT_NAME)
                file.appendText(body)
            } catch (e: Exception) {
                Log.w(TAG, "wake snapshot file failed: ${e.javaClass.simpleName}")
            }
            // A healthy car keeps this line in dika_boot.txt and sends nothing; it reaches the site
            // only inside a log the owner records by hand.
            if (send) upload(context, body, "wakereport_${DeviceCode.get(context)}_${stamp}.txt", DeviceCode.get(context))
        }, "wake-scribe").also { it.isDaemon = true }.start()
    }

    /** How long the service must live before the boot counts as stable. */
    fun stableDelayMs(): Long = STABLE_DELAY_MS

    /**
     * Auto-report of the method-level window channel (550, [com.dika.app.data.vehicle.WindowMethodChannel]):
     * the probe answer, the area/state codes this car resolved and the recent write/read verdicts.
     * The blind-pane experiment must reach the site without the owner reading any status line —
     * same channel as [wakeSnapshot], its own file name for the search by code.
     */
    fun windowReport(context: Context, body: String) {
        Thread {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val code = DeviceCode.get(context)
            val text = "window_state $stamp ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) " +
                "model=${Build.MODEL} code=$code ${profileTag(context)}\n$body\n"
            runCatching {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val file = if (dir != null && dir.isDirectory) File(dir, KEY_REPORT_NAME)
                    else File("/storage/emulated/0/Download", KEY_REPORT_NAME)
                file.appendText(text)
            }.onFailure { Log.w(TAG, "window report file failed: ${it.javaClass.simpleName}") }
            // Local only: this describes a window channel that resolved correctly, i.e. a car working
            // as designed. It reaches the site inside a log the owner records when it does not.
        }.also { it.isDaemon = true }.start()
    }

    /**
     * Auto-report of the wake-microphone energy probe (com.dika.app.voice.WakeMicProbe): what the app
     * process actually hears once it opens its mic beside a system-uid assistant it cannot take over.
     * One drive's frames folded into mean/peak/silent/live plus a short energy trace, so the site
     * settles "coexistence works" (A) against "capture must move into the privileged daemon" (C) on its
     * own. Same channel as [windowReport], its own file name for the search by code.
     */
    fun wakeMicProbe(context: Context, body: String) {
        Thread {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val code = DeviceCode.get(context)
            val text = "mic_probe $stamp ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) " +
                "model=${Build.MODEL} code=$code ${profileTag(context)}\n$body\n"
            runCatching {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val file = if (dir != null && dir.isDirectory) File(dir, KEY_REPORT_NAME)
                    else File("/storage/emulated/0/Download", KEY_REPORT_NAME)
                file.appendText(text)
            }.onFailure { Log.w(TAG, "wake mic probe file failed: ${it.javaClass.simpleName}") }
            // Local only, for the same reason as windowReport: a probe of a microphone that is
            // hearing is a car working as designed. The A-vs-C coexistence verdict now has to come
            // from probes inside a hand-recorded log rather than from the fleet by itself.
        }.also { it.isDaemon = true }.start()
    }

    /** One appended block per start. Deliberately tiny and dependency-free: it must still be
     *  writable when the rest of the app is falling over. */
    @Suppress("TooGenericExceptionCaught", "LongParameterList") // boot report inputs, best-effort never crash
    private fun report(
        context: Context,
        prevStage: String = "-",
        cleanStop: Boolean = false,
        speech: String? = null, // read/consumed by onAppStart so the strike decision sees it too
        prevPid: Int = 0, // the process the logcat tail below has to explain
        freshCrash: Boolean = false, // this boot's own uncaught exception, not an old CrashLog entry
        spotter: String? = null, // the previous process's spotter build route, consumed by onAppStart
    ) {
        try {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val file = if (dir != null && dir.isDirectory) File(dir, KEY_REPORT_NAME)
                else File("/storage/emulated/0/Download", KEY_REPORT_NAME)
            if (file.length() > MAX_REPORT_BYTES) file.delete()
            val p = prefs(context)
            val deaths = p.getInt(KEY_DEATHS, 0)
            val crash = CrashLog.read(context).firstOrNull()
            val bgRestricted = runCatching {
                (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)
                    ?.isBackgroundRestricted
            }.getOrNull()
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val code = DeviceCode.get(context)
            // Captured at the anomaly itself, so it can hold what this boot's fresh buffer no longer
            // does: the BYD service's reason for refusing a write, or the audio stack's complaint
            // mid-utterance. Costs no extra upload; read here so only a send that reached the server
            // can retire it.
            val snapshot = FaultSnapshot.read(context)
            val text = buildString {
                appendLine("boot " +
                    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(java.util.Date()) +
                    " ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})" +
                    " model=${Build.MODEL} android=${Build.VERSION.SDK_INT} code=$code ${profileTag(context)}")
                appendLine("deaths=$deaths skip=${p.getBoolean(KEY_SKIP, false)}" +
                    " prev_stage=${prevStage.ifEmpty { "-" }}" +
                    " clean_stop=$cleanStop bg_restricted=$bgRestricted" +
                    " data_free=${context.filesDir.usableSpace / (1024 * 1024)}MB" +
                    " data_total=${context.filesDir.totalSpace / (1024 * 1024)}MB" +
                    " cache_free=${context.cacheDir.usableSpace / (1024 * 1024)}MB")
                // Which fault domain this boot landed in, and the running distribution of domains past
                // anomalies did in. The second half is what turns the armed-window choice in
                // CaptureWindow from a judgement call into a measured one.
                appendLine(CaptureWindow.describe(CaptureWindow.phaseAt(System.currentTimeMillis())))
                spotter?.let { appendLine("spotter_build: $it") }
                appendLine(FaultAttribution.summary())
                appendLine(dirLine(File(context.filesDir, "asr")))
                append(evidence(context, crash, speech, prevPid, snapshot))
                appendLine()
            }
            file.appendText(text)
            // No USB round-trip needed to see a crash loop: a boot that follows a death (or carries
            // this boot's fresh crash, or died inside a native speech call) is small, rare and
            // worth its POST. Quiet boots stay local-only.
            if (shouldAutoUploadBootReport(deaths, freshCrash, speech != null)) {
                val id = upload(context, text, "bootreport_${code}_${stamp}.txt", code)
                if (id != null) stampSentBootReport(context, file, id, snapshot != null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "boot report failed: ${e.javaClass.simpleName}")
        }
    }

    /** What the report explains, in the order a reader wants it: the exception, the native call that
     *  never returned, the user actions before it, the raw buffer around the death, and — only when an
     *  anomaly captured one — the fault-domain slice this boot's own buffer no longer holds. */
    private fun evidence(
        context: Context,
        crash: String?,
        speech: String?,
        prevPid: Int,
        snapshot: String?,
    ): String = buildString {
        crash?.let {
            appendLine("--- last crash (Java) ---")
            it.lineSequence().take(25).forEach { line -> appendLine(line) }
        } ?: appendLine("last crash: (none — native abort or clean kill)")
        speech?.let {
            appendLine("--- sherpa-onnx ---")
            appendLine(it)
        }
        traceTail()?.let {
            appendLine("--- trace tail ---")
            appendLine(it)
        }
        LogcatWindow.tail(context, prevPid)?.let {
            appendLine("--- logcat tail around death ---")
            appendLine(it)
        }
        snapshot?.let {
            appendLine("--- fault-domain snapshot ---")
            appendLine(it)
        }
    }

    /** The report reached the server: leave its link in the local file, and let that send retire the
     *  snapshot it carried. A quiet boot keeps the snapshot so the next report that does go out can. */
    private fun stampSentBootReport(context: Context, file: File, id: String, carriedSnapshot: Boolean) {
        file.appendText("site: ${LogUploader.DEFAULT_BASE_URL}/?log=$id\n\n")
        if (carriedSnapshot) FaultSnapshot.retire(context)
    }

    /** The compact profile tag every local report line and upload carries. */
    private fun profileTag(context: Context): String =
        debugCarProfile(context)?.let { com.dika.app.car.CarProfileFormat.summary(it) } ?: "profile=-"

    /**
     * SHA-256 of a report body with its own upload timestamps blanked. An unchanged state maps to
     * the same key on every beat, while a changed state (or a new report kind) hashes differently.
     */
    internal fun reportFingerprint(body: String): String {
        val normalized = body.replace(UPLOAD_STAMP_RE, "<ts>").replace(BOOT_STAMP_RE, "<ts>")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    /** The owner's one switch for everything that leaves the car, plus the daily ceiling that keeps a
     *  crash loop from spending it. A report is not even fingerprinted once either gate closes. */
    private fun upload(context: Context, body: String, name: String, code: String): String? {
        if (!DiagnosticsConsent.uploadsAllowed(context)) {
            Log.i(TAG, "upload skipped: diagnostics uploads off ($name)")
            return null
        }
        val kind = name.substringBefore('_')
        val wifi = runCatching { com.dika.app.platform.WifiAvailability.hasWifi(context) }.getOrDefault(true)
        if (!FaultBudget.allows(context, kind, wifi)) {
            Log.i(TAG, "upload skipped: fault budget spent ($kind)")
            Trace.event(TraceArea.NET, "fault-budget-blocked", "kind" to kind, "wifi" to wifi)
            return null
        }
        return uploadOnce(context, body, name, code)?.also {
            // Charged only on a stored id: a duplicate or a failed POST cost nothing.
            FaultBudget.spend(context, kind, body.length.toLong(), wifi)
        }
    }

    /** POST to the same endpoint LogUploader uses; returns the stored id, null on any failure. An
     *  identical report body for this unit and kind is skipped before touching the network. */
    @Suppress("TooGenericExceptionCaught") // any upload failure is a silent local-only fallback
    private fun uploadOnce(context: Context, body: String, name: String, code: String): String? = try {
        val prefsKey = "$KEY_LAST_UPLOAD_HASH${name.substringBefore('_')}_$code"
        val fingerprint = reportFingerprint(body)
        val duplicate = synchronized(uploadDedupeLock) {
            prefs(context).getString(prefsKey, null) == fingerprint
        }
        if (duplicate) {
            Log.i(TAG, "duplicate upload skipped: $name")
            null
        } else {
            val id = postReport(context, body, name, code)
            if (id != null) {
                synchronized(uploadDedupeLock) {
                    prefs(context).edit().putString(prefsKey, fingerprint).apply()
                }
            }
            id
        }
    } catch (e: Exception) {
        Log.w(TAG, "boot upload failed: ${e.javaClass.simpleName}")
        null
    }

    private fun postReport(context: Context, body: String, name: String, code: String): String? {
        val conn = java.net.URL("${LogUploader.DEFAULT_BASE_URL}/api/logs")
            .openConnection() as javax.net.ssl.HttpsURLConnection
        conn.connectTimeout = 8_000
        conn.readTimeout = 10_000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
        conn.setRequestProperty("X-File-Name", name)
        conn.setRequestProperty("X-App-Version", BuildConfig.VERSION_NAME)
        conn.setRequestProperty("X-Device-Model", Build.MODEL ?: "")
        conn.setRequestProperty("X-Device-Code", code)
        conn.setRequestProperty("Content-Encoding", "gzip")
        debugCarProfile(context)?.let { profile ->
            DebugUploadHeaders.of(profile).forEach { (key, value) -> conn.setRequestProperty(key, value) }
            // The boot report is often the only thing a bricked unit ever sends, so it has to carry
            // the same identity a log upload does: brand, hardware platform, Android version.
            DeviceIdentityHeaders.of(profile.identity.autoType)
                .forEach { (key, value) -> conn.setRequestProperty(key, value) }
        }
        GZIPOutputStream(conn.outputStream.buffered()).use { gzip ->
            gzip.write(body.toByteArray(Charsets.UTF_8))
        }
        val ok = conn.responseCode in 200..299
        val reply = if (ok) conn.inputStream.bufferedReader().use { it.readText() } else ""
        conn.disconnect()
        if (!ok) return null
        return org.json.JSONObject(reply).optString("id").takeIf { it.isNotBlank() }
    }

    private fun dirLine(dir: File): String =
        if (!dir.isDirectory) "asr: -"
        else {
            val kb = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() } / 1024
            "asr=${kb / 1024}MB files=${dir.list()?.sorted()?.joinToString(",") ?: "-"}"
        }

    /** The user actions right before the death, from the in-memory event journal. */
    private fun traceTail(): String? {
        val lines = runCatching {
            runBlocking { withTimeoutOrNull(TRACE_SNAPSHOT_TIMEOUT_MS) { Trace.lines() } }
        }.getOrNull() ?: return null
        return lines.takeLast(TRACE_TAIL_LINES).joinToString("\n").takeIf { it.isNotBlank() }
    }

    private const val MAX_REPORT_BYTES = 512L * 1024L
    private const val TRACE_TAIL_LINES = 40
    private const val TRACE_SNAPSHOT_TIMEOUT_MS = 800L
}
