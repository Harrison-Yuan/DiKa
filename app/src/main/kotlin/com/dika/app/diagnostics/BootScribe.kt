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
object BootScribe {
    private const val TAG = "BootScribe"
    internal const val PREFS_NAME = "boot_watchdog"
    internal const val KEY_STABLE = "stable"
    internal const val KEY_DEATHS = "quick_deaths"
    internal const val KEY_SKIP = "voice_skip"
    internal const val KEY_LAST_START_RT = "last_start_rt"
    internal const val KEY_WAKE_REPORT_DAY = "last_wake_report_day"
    internal const val KEY_REPORT_NAME = "dika_boot.txt"

    /** Consecutive starts that never reached markStable before voice is skipped. One strike is
     *  tolerated: a single transient kill should not mute the assistant. */
    internal const val SKIP_AFTER = 2

    /** The service survived this long into the boot: the crash loop is broken (or was never about
     *  the voice path); the strike is cleared at the next onAppStart by the stable flag. */
    private const val STABLE_DELAY_MS = 120_000L

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Pure strike arithmetic for [onAppStart]: a start that follows an unstabilized one counts
     *  a death; a stabilized one resets the counter; skip arms once the threshold is reached. */
    internal fun decide(prevStable: Boolean, prevDeaths: Int): Pair<Int, Boolean> {
        val deaths = if (prevStable) 0 else prevDeaths + 1
        return deaths to (deaths >= SKIP_AFTER)
    }

    fun onAppStart(context: Context) {
        val p = prefs(context)
        val (deaths, skip) = decide(p.getBoolean(KEY_STABLE, true), p.getInt(KEY_DEATHS, 0))
        // commit(), not apply(): a crash-loop process may die before an async write lands.
        p.edit()
            .putBoolean(KEY_STABLE, false)
            .putInt(KEY_DEATHS, deaths)
            .putBoolean(KEY_SKIP, skip)
            .putLong(KEY_LAST_START_RT, SystemClock.elapsedRealtime())
            .commit()
        if (skip) Log.w(TAG, "crash loop suspected ($deaths unstabilized starts): voice pipeline skipped this boot")
        Thread({ report(context) }, "boot-scribe").also { it.isDaemon = true }.start()
    }

    fun markStable(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(KEY_SKIP, false)) {
            Log.w(TAG, "stable after a voice-skipped boot; voice returns on the next start")
        }
        p.edit().putBoolean(KEY_STABLE, true).putInt(KEY_DEATHS, 0).putBoolean(KEY_SKIP, false).commit()
    }

    /** True while the previous boot crashed before stabilizing: VoiceGate answers disabled so no
     *  model loads in this process. Cleared by the first [markStable] boot. */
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
    fun wakeSnapshot(context: Context, snapshot: String) {
        lastWakeSnapshot = snapshot
        val p = prefs(context)
        val today = System.currentTimeMillis() / 86_400_000L
        val abnormal = p.getInt(KEY_DEATHS, 0) >= 1 || !p.getBoolean(KEY_STABLE, false)
        if (!abnormal && p.getLong(KEY_WAKE_REPORT_DAY, 0L) == today) return
        p.edit().putLong(KEY_WAKE_REPORT_DAY, today).commit()
        Thread({
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val body = "wake_state $stamp ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) " +
                "model=${Build.MODEL} code=${DeviceCode.get(context)} deaths=${p.getInt(KEY_DEATHS, 0)} " +
                "skip=${p.getBoolean(KEY_SKIP, false)}\n$snapshot\n"
            try {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val file = if (dir != null && dir.isDirectory) File(dir, KEY_REPORT_NAME)
                    else File("/storage/emulated/0/Download", KEY_REPORT_NAME)
                file.appendText(body)
            } catch (e: Exception) {
                Log.w(TAG, "wake snapshot file failed: ${e.javaClass.simpleName}")
            }
            upload(body, "wakereport_${DeviceCode.get(context)}_${stamp}.txt", DeviceCode.get(context))
        }, "wake-scribe").also { it.isDaemon = true }.start()
    }

    /** How long the service must live before the boot counts as stable. */
    fun stableDelayMs(): Long = STABLE_DELAY_MS

    /** One appended block per start. Deliberately tiny and dependency-free: it must still be
     *  writable when the rest of the app is falling over. */
    private fun report(context: Context) {
        try {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val file = if (dir != null && dir.isDirectory) File(dir, KEY_REPORT_NAME)
                else File("/storage/emulated/0/Download", KEY_REPORT_NAME)
            if (file.length() > MAX_REPORT_BYTES) file.delete()
            val p = prefs(context)
            val deaths = p.getInt(KEY_DEATHS, 0)
            val crash = CrashLog.read(context).lastOrNull()
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            val code = DeviceCode.get(context)
            val text = buildString {
                appendLine("boot " +
                    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(java.util.Date()) +
                    " ver=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})" +
                    " model=${Build.MODEL} android=${Build.VERSION.SDK_INT} code=$code")
                appendLine("deaths=$deaths skip=${p.getBoolean(KEY_SKIP, false)}" +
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
                val id = upload(text, "bootreport_${code}_${stamp}.txt", code)
                if (id != null) file.appendText("site: ${LogUploader.DEFAULT_BASE_URL}/?log=$id\n\n")
            }
        } catch (e: Exception) {
            Log.w(TAG, "boot report failed: ${e.javaClass.simpleName}")
        }
    }

    /** POST to the same endpoint LogUploader uses. Returns the stored id, null on any failure —
     *  the boot path must never block or die on the network. */
    @Suppress("TooGenericExceptionCaught") // any upload failure is a silent local-only fallback
    private fun upload(body: String, name: String, code: String): String? = try {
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
    @Suppress("TooGenericExceptionCaught", "MagicNumber") // a readable excerpt beats perfect parsing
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
