package com.dika.app.diagnostics

import android.content.Context
import java.util.concurrent.TimeUnit

/**
 * Reading the system logcat buffer, and deciding which few KB of it a report is worth.
 *
 * Separated from [BootScribe] because two things want the same slice for different reasons: the boot
 * report reads the buffer of the process that just died, and [FaultSnapshot] reads it the instant an
 * anomaly happens while that process is still alive. The READ_LOGS grant, the `logcat -d` call and the
 * per-line cap belong in one place, not in two copies of them.
 *
 * DiLink's ring buffer is only ~256 KB ([LogRecorder]), so what can be read is a function of when it is
 * read, never of how much is asked for. [lines] therefore keeps three separate slices rather than one
 * filtered tail: a union tail of a busy head unit is filled by whatever wrote last.
 */
@Suppress("TooManyFunctions") // the excerpt pipeline (command, timeout guard, line stream) stays together
object LogcatWindow {

    /** The boot report's logcat window: how many of our own lines and how many native/fatal ones it keeps. */
    internal const val APP_TAIL_LINES = 80
    internal const val FATAL_TAIL_LINES = 16

    /** Kept lines from the fault domains whose cause sits outside this process (see [isDomainLine]).
     *  Small on purpose: the report is a few KB and travels on cellular, and 30 framework lines is
     *  already enough to read a rejection reason. */
    internal const val DOMAIN_TAIL_LINES = 30

    /** Tag fragments identifying those domains. Every name here exists in this repository or in the
     *  AOSP audio stack: `bydauto` is the vehicle service namespace (bydauto-stubs), the rest are the
     *  classes that log from outside the app process or the framework audio path the TTS route uses.
     *
     *  Deliberately a starting point, not a proven-complete list — which is what the captured slices
     *  will settle. Widening it blindly would put the whole buffer back into a few-KB report. */
    internal val DOMAIN_TAGS = listOf(
        "bydauto",
        "HelperClient",
        "AdbProtocolClient",
        "AutoVoiceDuck",
        "AudioFlinger",
        "AudioPolicy",
        "AudioTrack",
        "AudioRecord",
        // Native TTS and the keyword spotter log under their own tags, never the package name; the
        // spotter's constructor is what kills the process on the 2026-12 owner cars.
        "sherpa-onnx",
        "WakeWord",
    )

    /** The width of the process id column in `logcat -v time` output. */
    private const val PID_COLUMN = 5

    /** What a report pays for a raw window: enough to read a rejection, not enough to matter on cellular. */
    private const val MAX_CHARS = 16_000

    /** The lines around the previous death, from the still-uncleared logcat buffer. Needs the
     *  READ_LOGS grant the daemon self-asserts on the car — and it only lands from the NEXT app
     *  start after that grant, so the first crash-loop boot is local-stack-only and the later
     *  ones carry the real signal: SIGSEGV/SIGABRT tombstone headers, lmkd and AMS kill reasons.
     *
     *  [prevPid] is the process this report explains, taken before [BootScribe.onAppStart] overwrote
     *  the stamp. */
    internal fun tail(context: Context, prevPid: Int = 0): String? =
        excerpt(context, prevPid, APP_TAIL_LINES, FATAL_TAIL_LINES, DOMAIN_TAIL_LINES)

    /** The buffer, filtered to [appKeep] own-process, [fatalKeep] native and [domainKeep] domain lines.
     *  Null when the READ_LOGS grant has not landed yet (the first boot after install) or the buffer
     *  cannot be read at all.
     *
     *  [tailLines] > 0 asks logcat for only its last lines, and [timeoutMs] > 0 caps the whole read:
     *  a full ring dump took 14-20 s on the DiLink 3 head units that hit the spotter build (2026-12),
     *  and the capture must not hold the caller for that long. A killed read keeps the lines already
     *  received, so a partial slice still beats none. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException", "LongParameterList") // best-effort excerpt
    internal fun excerpt(
        context: Context,
        prevPid: Int,
        appKeep: Int,
        fatalKeep: Int,
        domainKeep: Int,
        tailLines: Int = 0,
        timeoutMs: Long = 0L,
    ): String? = try {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_LOGS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            null
        } else {
            readLogcat(prevPid, appKeep, fatalKeep, domainKeep, tailLines, timeoutMs)
        }
    } catch (e: Exception) {
        null
    }

    @Suppress("LongParameterList") // mirrors excerpt's filter inputs
    private fun readLogcat(
        prevPid: Int,
        appKeep: Int,
        fatalKeep: Int,
        domainKeep: Int,
        tailLines: Int,
        timeoutMs: Long,
    ): String? {
        val proc = ProcessBuilder(logcatCommand(tailLines))
            .redirectErrorStream(true)
            .start()
        if (timeoutMs > 0L) killAfter(proc, timeoutMs)
        return try {
            val wanted = proc.inputStream.bufferedReader().use { reader ->
                lines(streamLines(reader), prevPid, appKeep, fatalKeep, domainKeep)
                    .joinToString("\n") { it.take(220) }
            }
            wanted.takeIf { it.isNotBlank() }?.take(MAX_CHARS)
        } finally {
            runCatching { proc.destroy() }
        }
    }

    /** Kills [proc] if it outlives [timeoutMs]; the reader then sees EOF/error and keeps what it got. */
    private fun killAfter(proc: Process, timeoutMs: Long) {
        Thread({
            try {
                if (!proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) proc.destroy()
            } catch (_: Exception) {
                // The process already ended; nothing worth killing.
            }
        }, "logcat-window-timeout").apply { isDaemon = true }.start()
    }

    private fun streamLines(reader: java.io.BufferedReader): Sequence<String> =
        generateSequence { runCatching { reader.readLine() }.getOrNull() }

    /** The logcat invocation [excerpt] runs; [tailLines] > 0 limits its output to the last lines. */
    internal fun logcatCommand(tailLines: Int): List<String> = buildList {
        add("logcat")
        add("-d")
        add("-v")
        add("time")
        if (tailLines > 0) {
            add("-t")
            add(tailLines.toString())
        }
    }

    /** The lines a report keeps, in buffer order: every native/fatal line first, then the last
     *  [domainKeep] lines of the fault domains, then the last [appKeep] lines about our own process.
     *
     *  Two windows, because one union window loses the only line that matters. A native death is recorded
     *  by `libc`/`DEBUG` a moment before the framework brings us back up, and the fresh process fills the
     *  buffer with start-up noise about itself within a second — the single filtered `takeLast(40)` of the
     *  2026-12-23 Song Pro report was all WindowManager and ResourcesManager lines from the new pid, with
     *  neither the fatal signal nor the wake loop's own last line in it.
     *
     *  [pid] is the process that died. Matching on it is what pulls its `WakeWord`/`SherpaTtsEngine` lines
     *  in: those tags never say "dika", so the package-name filter saw none of the loop's last words. */
    internal fun lines(
        lines: Sequence<String>,
        pid: Int = 0,
        appKeep: Int = APP_TAIL_LINES,
        fatalKeep: Int = FATAL_TAIL_LINES,
        domainKeep: Int = DOMAIN_TAIL_LINES,
    ): List<String> {
        val fatal = ArrayList<String>()
        val app = ArrayDeque<String>()
        val domain = ArrayDeque<String>()
        lines.forEach { line ->
            if (isFatalLine(line)) {
                fatal += line
                if (fatal.size > fatalKeep) fatal.removeAt(0)
            }
            if (isOurLine(line, pid)) {
                app.addLast(line)
                if (app.size > appKeep) app.removeFirst()
            }
            // Ordered so a domain line is not duplicated into the app bucket by a shared tag.
            else if (isDomainLine(line)) {
                domain.addLast(line)
                if (domain.size > domainKeep) domain.removeFirst()
            }
        }
        return (fatal + domain + app).distinct()
    }

    /**
     * Lines from the fault domains a raw logcat window is armed for ([CapturePhase.SPEECH],
     * [CapturePhase.VEHICLE_WRITE] and [CapturePhase.SPOTTER]) whose cause the fatal and own-process
     * buckets structurally cannot contain. Three reasons they are missed today:
     *
     * - a vehicle write leaves this process entirely: `VehicleApiImpl` hands the fid to the helper
     *   daemon, which is a separate process, so neither the dead app's pid nor the "dika" package
     *   match ever sees the BYD service's rejection;
     * - an audio failure is reported by the framework's audio stack, not by us;
     * - the native TTS and spotter log under their own tags (`sherpa-onnx`, `WakeWord`), so a buffer
     *   that outlived the dead pid's own lines still keeps the model's last words by tag.
     */
    internal fun isDomainLine(line: String): Boolean =
        DOMAIN_TAGS.any { tag -> line.contains(tag, ignoreCase = true) }

    /** The framework's own record of a native death, an abort or an uncaught Java throwable, as
     *  `logcat -v time` prints it: priority, slash, tag. */
    internal fun isFatalLine(line: String): Boolean =
        "Fatal signal" in line || "Abort message" in line ||
            "F/libc" in line || "F DEBUG" in line || "E/AndroidRuntime" in line

    /** A line about this app: its package named in the text, the framework's note that its process ended,
     *  or the process id column of the [pid] that died. */
    internal fun isOurLine(line: String, pid: Int = 0): Boolean =
        line.contains("dika", ignoreCase = true) || "has died: fore" in line ||
            (pid > 0 && pidTag(pid) in line)

    /** How `logcat -v time` prints a process id: right-aligned in the five columns after the tag. */
    internal fun pidTag(pid: Int): String = "(${pid.toString().padStart(PID_COLUMN, ' ')})"
}
