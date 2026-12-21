package com.dika.app.diagnostics

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import com.dika.app.BuildConfig
import com.dika.app.util.CrashLog
import java.io.File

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
    internal const val KEY_WAKE_REPORT_DAY = "last_wake_report_day"
    internal const val KEY_REPORT_NAME = "dika_boot.txt"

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

    fun onAppStart(context: Context) {
        val p = prefs(context)
        val nowWall = System.currentTimeMillis()
        // A new build starts with a clean slate even if MY_PACKAGE_REPLACED never reached the
        // receiver (direct adb install, package replaced while stopped): its crash history belongs
        // to the old build, and a stale voice_skip must not survive the upgrade.
        val sameBuild = p.getInt(KEY_LAST_VERSION, 0) == BuildConfig.VERSION_CODE
        val prevStage = p.getString(KEY_VOICE_STAGE, "") ?: ""
        val cleanStop = p.getBoolean(KEY_CLEAN_STOP, false)
        val fresh = if (sameBuild) freshCrash(lastCrashWall(context), p.getLong(KEY_LAST_START_WALL, 0L)) else false
        val quick = if (sameBuild) {
            serviceDiedYoung(p.getLong(KEY_SERVICE_RT, 0L), p.getLong(KEY_LAST_ALIVE_RT, 0L))
        } else {
            false
        }
        val strike = deathEvidence(prevStage, quick, fresh, cleanStop)
        val (deaths, skip) = decide(
            prevStable = sameBuild && p.getBoolean(KEY_STABLE, true),
            prevDeaths = p.getInt(KEY_DEATHS, 0),
            quickDeath = strike,
        )
        if (strike && skip) Log.w(TAG, "crash loop suspected ($deaths strikes, prev_stage=$prevStage): voice auto-start skipped")
        else if (sameBuild && !p.getBoolean(KEY_STABLE, true) && !strike) {
            Log.i(TAG, "previous process was not struck (stage=$prevStage quick=$quick fresh=$fresh clean=$cleanStop): strike cleared")
        }
        // commit(), not apply(): a crash-loop process may die before an async write lands.
        p.edit()
            .putBoolean(KEY_STABLE, false)
            .putInt(KEY_DEATHS, deaths)
            .putBoolean(KEY_SKIP, skip)
            .putBoolean(KEY_ABNORMAL_BOOT, deaths >= 1 || skip)
            .putLong(KEY_LAST_START_WALL, nowWall)
            .putString(KEY_VOICE_STAGE, Stage.APP)
            .putBoolean(KEY_CLEAN_STOP, false)
            .putInt(KEY_LAST_VERSION, BuildConfig.VERSION_CODE)
            .commit()
        Thread({ report(context, prevStage, cleanStop) }, "boot-scribe").also { it.isDaemon = true }.start()
    }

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
     *  first microphone frame). Written on a path that must never fail. */
    fun noteStage(context: Context, stage: String) {
        runCatching { prefs(context).edit().putString(KEY_VOICE_STAGE, stage).apply() }
    }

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
     * so a "迪卡听不见" report needs neither a stick nor the UI. Posted by the service once it is
     * stable: the wake loop line (listening/takeover/guard/wakes/blocked/reason) plus the stock
     * assistant's effective state. Appended to the local boot file always; uploaded at most once
     * per day, except on a boot that follows a death (evidence first).
     */
    @Suppress("TooGenericExceptionCaught") // best-effort file append; the report must still upload
    fun wakeSnapshot(context: Context, snapshot: String) {
        lastWakeSnapshot = snapshot
        val p = prefs(context)
        val today = System.currentTimeMillis() / 86_400_000L
        // 554: markStable zeroes deaths/skip moments before this runs, which made the abnormal
        // bypass dead code — a stable boot after a rough one was throttled away (Song Pro
        // 12:48:49: the surviving boot reported no wakereport at all). The flag is stamped at the
        // start itself, when the truth is still in hand.
        val abnormal = p.getBoolean(KEY_ABNORMAL_BOOT, false)
        if (!abnormal && p.getLong(KEY_WAKE_REPORT_DAY, 0L) == today) return
        p.edit().putLong(KEY_WAKE_REPORT_DAY, today).commit()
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
            upload(context, body, "wakereport_${DeviceCode.get(context)}_${stamp}.txt", DeviceCode.get(context))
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
            upload(context, text, "windowreport_${code}_${stamp}.txt", code)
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
            upload(context, text, "wakeprobe_${code}_${stamp}.txt", code)
        }.also { it.isDaemon = true }.start()
    }

    /** One appended block per start. Deliberately tiny and dependency-free: it must still be
     *  writable when the rest of the app is falling over. */
    @Suppress("TooGenericExceptionCaught") // boot report is best-effort and must never crash the app
    private fun report(context: Context, prevStage: String = "-", cleanStop: Boolean = false) {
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
                appendLine(dirLine(File(context.filesDir, "asr")))
                crash?.let {
                    appendLine("--- last crash (Java) ---")
                    it.lineSequence().take(25).forEach { line -> appendLine(line) }
                } ?: appendLine("last crash: (none — native abort or clean kill)")
                logcatTail(context)?.let {
                    appendLine("--- logcat tail around death ---")
                    appendLine(it)
                }
                appendLine()
            }
            file.appendText(text)
            // No USB round-trip needed to see a crash loop: a boot that follows a death (or carries
            // a recorded crash) is small, rare and worth its POST. Quiet boots stay local-only.
            if (deaths >= 1 || crash != null) {
                val id = upload(context, text, "bootreport_${code}_${stamp}.txt", code)
                if (id != null) file.appendText("site: ${LogUploader.DEFAULT_BASE_URL}/?log=$id\n\n")
            }
        } catch (e: Exception) {
            Log.w(TAG, "boot report failed: ${e.javaClass.simpleName}")
        }
    }

    /** The compact profile tag every local report line and upload carries. */
    private fun profileTag(context: Context): String =
        debugCarProfile(context)?.let { com.dika.app.car.CarProfileFormat.summary(it) } ?: "profile=-"

    /** POST to the same endpoint LogUploader uses. Returns the stored id, null on any failure —
     *  the boot path must never block or die on the network. */
    @Suppress("TooGenericExceptionCaught") // any upload failure is a silent local-only fallback
    private fun upload(context: Context, body: String, name: String, code: String): String? = try {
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
        debugCarProfile(context)?.let { profile ->
            DebugUploadHeaders.of(profile).forEach { (key, value) -> conn.setRequestProperty(key, value) }
        }
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val ok = conn.responseCode in 200..299
        val reply = if (ok) conn.inputStream.bufferedReader().use { it.readText() } else ""
        conn.disconnect()
        if (!ok) null else org.json.JSONObject(reply).optString("id").takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        Log.w(TAG, "boot upload failed: ${e.javaClass.simpleName}")
        null
    }

    /** The lines around the previous death, from the still-uncleared logcat buffer. Needs the
     *  READ_LOGS grant the daemon self-asserts on the car — and it only lands from the NEXT app
     *  start after that grant, so the first crash-loop boot is local-stack-only and the later
     *  ones carry the real signal: SIGSEGV/SIGABRT tombstone headers, lmkd and AMS kill reasons. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException", "MagicNumber") // best-effort excerpt
    private fun logcatTail(context: Context): String? = try {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_LOGS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            null
        } else {
            val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time"))
            proc.inputStream.bufferedReader().use { reader ->
                val wanted = reader.lineSequence().filter { line ->
                    line.contains("dika", ignoreCase = true) ||
                        "F DEBUG" in line || "Fatal signal" in line || "has died: fore" in line
                }.toList().takeLast(40).joinToString("\n") { it.take(220) }
                wanted.takeIf { it.isNotBlank() }?.take(MAX_LOGCAT_CHARS)
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun dirLine(dir: File): String =
        if (!dir.isDirectory) "asr: -"
        else {
            val kb = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() } / 1024
            "asr=${kb / 1024}MB files=${dir.list()?.sorted()?.joinToString(",") ?: "-"}"
        }

    private const val MAX_REPORT_BYTES = 512L * 1024L
    private const val MAX_LOGCAT_CHARS = 9_000
}
