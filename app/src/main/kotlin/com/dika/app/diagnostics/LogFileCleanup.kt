package com.dika.app.diagnostics

import android.content.Context
import android.util.Log
import com.dika.app.helper.push.FidRecLog
import java.io.File

/**
 * Keeps the app's own diagnostic recordings from eating the head unit's shared storage.
 *
 * [LogRecorder] leaves a `dika_logs_*.txt` in Download every time it records (up to 50 MB each) and
 * a fid capture reaches 400 MB; before this, nothing ever removed either one. The rules are
 * deliberately narrow:
 *
 * - only files whose name this app generated are candidates, never a foreign file in Download;
 * - a file older than [RETENTION_MS] goes;
 * - a file the server already confirmed (see [recordUpload]) goes, since debug.cosvast.com holds it;
 * - **the newest file of each kind is kept anyway**, until [PROTECTED_MAX_MS]. That carve-out is the
 *   point: «扫码下载 / USB 拷出 / 发给支持» all work off the file in Download, and the copy a driver
 *   is about to hand over must never be the one that vanished. Only after a newer recording exists,
 *   or a week has passed, is the last one dropped too.
 *
 * [run] is called from `DiKaApp.onCreate` and from `DataThinningWorker` once a day, and right after a
 * successful upload. Both hooks matter: a car that is driven in short trips may never stay awake long
 * enough for a periodic Work to fire, while a resident service may go days without a fresh start.
 *
 * All file I/O is blocking -- call it off the main thread. Nothing here throws.
 */
object LogFileCleanup {
    private const val TAG = "LogFileCleanup"
    private const val PREFS_NAME = "log_upload"
    private const val KEY_UPLOADED = "uploaded_paths"

    /** Recorded logs older than this are deleted, uploaded or not. */
    internal const val RETENTION_MS = 24 * 60 * 60 * 1000L

    /** How long the newest recording is shielded from every rule above. */
    internal const val PROTECTED_MAX_MS = 7 * RETENTION_MS

    /** BootScribe recreates `dika_boot.txt` on every boot, so an oversized one is safe to drop. */
    internal const val BOOT_REPORT_MAX_BYTES = 2L * 1024 * 1024
    private const val BOOT_REPORT_NAME = "dika_boot.txt"

    /** Name prefix of each family whose newest file is protected on its own. */
    private val OWNED_PREFIXES = listOf(LogRecorder.LOG_FILE_PREFIX, FidRecLog.NAME_PREFIX)
    private const val SUFFIX = ".txt"

    /** Upper bound on the uploaded-path ledger kept in prefs. */
    private const val MAX_LEDGER = 32

    /**
     * Which of [files] may be deleted right now. Pure, so the carve-outs are testable without a
     * filesystem: [uploaded] are absolute paths the server confirmed, [now] is the sweep's clock.
     */
    internal fun staleFiles(
        files: List<File>,
        now: Long,
        uploaded: Set<String>,
        retentionMs: Long = RETENTION_MS,
        protectedMaxMs: Long = PROTECTED_MAX_MS,
    ): List<File> {
        val owned = files.filter { it.isFile && it.name.endsWith(SUFFIX) && familyOf(it.name) != null }
        val newestByName = compareBy<File>({ it.lastModified() }, { it.name })
        return owned.groupBy { familyOf(it.name) }
            .values
            .flatMap { group ->
                val newest = group.maxWithOrNull(newestByName)
                group.filter { file ->
                    val stale = now - file.lastModified() > retentionMs || uploaded.contains(file.absolutePath)
                    // Shielded until even the shield expires, so one abandoned recording cannot
                    // sit in Download forever.
                    stale && (file != newest || now - file.lastModified() > protectedMaxMs)
                }
            }
    }

    private fun familyOf(name: String): String? = OWNED_PREFIXES.firstOrNull { name.startsWith(it) }

    /** Remembers that [file] reached the server, so a later sweep may drop its local copy. */
    @Suppress("TooGenericExceptionCaught")
    fun recordUpload(context: Context, file: File) {
        try {
            val paths = uploadedPaths(context).toMutableList()
            paths.remove(file.absolutePath) // re-insert at the end: the ledger keeps its newest entries
            paths += file.absolutePath
            writePaths(context, paths.takeLast(MAX_LEDGER))
        } catch (e: Exception) {
            Log.w(TAG, "ledger write failed", e)
        }
    }

    /** Paths this unit confirmed as uploaded, oldest first. */
    internal fun uploadedPaths(context: Context): List<String> =
        prefs(context).getString(KEY_UPLOADED, "")
            .orEmpty()
            .lineSequence()
            .filter { it.isNotBlank() }
            .toList()

    private fun writePaths(context: Context, paths: List<String>) {
        prefs(context).edit().putString(KEY_UPLOADED, paths.joinToString("\n")).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Sweeps every directory the recorders write into. Returns the number of files deleted; never
     * throws -- storage being unmounted or unreadable is normal on a head unit.
     */
    @Suppress("TooGenericExceptionCaught")
    fun run(context: Context): Int {
        return try {
            val dirs = scanDirs(context)
            val files = dirs.flatMap { dir -> runCatching { dir.listFiles()?.toList() }.getOrNull().orEmpty() }
                .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
            val doomed = staleFiles(files, System.currentTimeMillis(), uploadedPaths(context).toSet())
            var freed = 0L
            var deleted = 0
            for (file in doomed) {
                freed += file.length()
                if (file.delete()) deleted++ else freed -= file.length()
            }
            deleted += trimBootReport(dirs)
            // Forget paths that no longer exist so the bounded ledger never drops a live one.
            writePaths(context, uploadedPaths(context).filter { File(it).exists() }.takeLast(MAX_LEDGER))
            if (deleted > 0) {
                Log.i(TAG, "deleted $deleted log file(s), freed ${freed / (1024 * 1024)} MB")
            }
            deleted
        } catch (e: Exception) {
            Log.w(TAG, "log cleanup failed", e)
            0
        }
    }

    /** Both recorders write to public Download; the fid daemon names it directly, so scan both. */
    internal fun scanDirs(context: Context): List<File> =
        (LogRecorder.candidateDirs(context) + File(FidRecLog.DIR)).distinctBy { dir ->
            runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        }

    private fun trimBootReport(dirs: List<File>): Int {
        val oversized = dirs.map { File(it, BOOT_REPORT_NAME) }
            .filter { it.isFile && it.length() > BOOT_REPORT_MAX_BYTES }
        return oversized.count { it.delete() }
    }
}
