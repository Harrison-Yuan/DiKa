package com.dika.app.diagnostics

import android.os.Build
import android.util.Log
import com.dika.app.BuildConfig
import com.dika.app.car.CarProfileFormat
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.platform.WifiAvailability
import com.dika.car.CarProfile
import com.dika.car.CarProfileSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.GzipSink
import okio.buffer
import okio.source
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of one upload of a recorded diagnostic log to debug.cosvast.com. */
sealed interface LogUploadResult {
    /** The server stored the log and returned the page URL the developer can open. */
    data class Uploaded(val id: String, val url: String) : LogUploadResult

    /** The server refused or the network failed; [reason] is a short technical label. */
    data class Failed(val reason: String) : LogUploadResult

    data object TooLarge : LogUploadResult

    data object Missing : LogUploadResult
}

/**
 * Uploads a finished recorded log to our own debug site (debug.cosvast.com), replacing the removed
 * Telegram channel. The server returns an id and a shareable page URL, and once it has the file
 * [LogFileCleanup] is free to drop the local copy -- see its rules for which copy survives.
 *
 * [run] is the automatic path: a recording that stopped for good goes up by itself unless the owner
 * turned auto-upload off. [upload] is the manual path behind the Settings button. One attempt per
 * file, no retry queue — the driver can press Upload again.
 *
 * Log tag `LogUpload` (in the recorded whitelist): sizes and verdicts only, never the log body.
 */
@Singleton
@Suppress("LongParameterList") // seams for tests: device code, profile and the automatic-upload policy
class LogUploader internal constructor(
    private val recorder: LogRecorder,
    private val settings: SettingsRepository,
    http: OkHttpClient,
    private val baseUrl: String,
    /** The unit's six-letter [DeviceCode]; a provider so tests never touch prefs. */
    private val deviceCode: () -> String = { "" },
    /** The current car profile for the upload's car-identity headers; null when omitted in tests. */
    private val profile: () -> CarProfile? = { null },
    /** Automatic-path policy: Wi-Fi gate plus the header/tail slice limits. */
    private val autoUpload: AutoUploadPolicy = AutoUploadPolicy(),
    /** Called on Dispatchers.IO once the server stored [File]: hands the path to [LogFileCleanup] so
     *  the local copy stops taking space. A seam so tests never touch Download or prefs. */
    private val onUploaded: (File) -> Unit = {},
    /** The daily ceiling on automatic sends. Manual uploads are an explicit request and never gated. */
    private val faultBudgetAllows: (String, Boolean) -> Boolean = { _, _ -> true },
    private val spendFaultBudget: (String, Long, Boolean) -> Unit = { _, _, _ -> },
) {
    @Inject
    constructor(
        @dagger.hilt.android.qualifiers.ApplicationContext ctx: android.content.Context,
        recorder: LogRecorder,
        settings: SettingsRepository,
        http: OkHttpClient,
        carProfile: CarProfileSource,
    ) : this(
        recorder, settings, http, DEFAULT_BASE_URL, { DeviceCode.get(ctx) }, { carProfile.profile },
        AutoUploadPolicy(wifiAvailable = { WifiAvailability.hasWifi(ctx) }),
        onUploaded = { file ->
            LogFileCleanup.recordUpload(ctx, file)
            LogFileCleanup.run(ctx)
        },
        faultBudgetAllows = { kind, wifi -> FaultBudget.allows(ctx, kind, wifi) },
        spendFaultBudget = { kind, bytes, wifi -> FaultBudget.spend(ctx, kind, bytes, wifi) },
    )

    private val client: OkHttpClient = http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .build()

    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    // Every status line of an upload, for an open Settings screen; nothing is replayed to a later one.
    private val _results = MutableSharedFlow<LogUploadResult>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val results: SharedFlow<LogUploadResult> = _results.asSharedFlow()

    // The last finished file the automatic path took up; on the singleton, so a service restarted
    // in the same process does not upload it again.
    @Volatile
    private var handledPath: String? = null

    private val busy = AtomicBoolean(false)

    /** The automatic path, for the service's lifetime. */
    suspend fun run() {
        recorder.state.collect { state ->
            val stopped = state.lastStopped?.takeIf { it.finished } ?: return@collect
            if (stopped.path == handledPath) return@collect
            if (!settings.isLogUploadAutoEnabled()) {
                handledPath = stopped.path
                Log.i(TAG, "auto upload skipped: disabled")
                return@collect
            }
            val file = File(stopped.path)
            // A big finished log waits for Wi-Fi instead of spending the driver's cellular data.
            // Leaving handledPath unset lets a later service start retry it.
            val wifi = autoUpload.wifiAvailable()
            if (deferAutoUpload(file.length(), wifi)) {
                Log.i(TAG, "auto upload deferred: large file waits for Wi-Fi")
                return@collect
            }
            if (!faultBudgetAllows(BUDGET_KIND, wifi)) {
                handledPath = stopped.path
                Log.i(TAG, "auto upload skipped: daily fault budget spent")
                return@collect
            }
            handledPath = stopped.path
            Log.i(TAG, "auto upload")
            if (uploadAuto(file) is LogUploadResult.Uploaded) {
                // Charged as the whole file: what actually leaves is the trimmed gzip of it, always less.
                spendFaultBudget(BUDGET_KIND, file.length(), wifi)
            }
        }
    }

    /**
     * Uploads [file] once in full. Returns null when another upload is already running.
     * The result is also emitted on [results] for the UI status line.
     */
    suspend fun upload(file: File): LogUploadResult? = uploadInternal(file, trim = false)

    /** Automatic path: a big file goes up as its header plus the newest tail. */
    internal suspend fun uploadAuto(file: File): LogUploadResult? = uploadInternal(file, trim = true)

    private suspend fun uploadInternal(file: File, trim: Boolean): LogUploadResult? {
        if (!busy.compareAndSet(false, true)) return null
        _sending.value = true
        val result = try {
            executeUpload(file, trim).also { _results.tryEmit(it) }
        } finally {
            _sending.value = false
            busy.set(false)
        }
        // Only the server confirming the upload makes the local copy disposable.
        if (result is LogUploadResult.Uploaded) settleUploaded(file)
        return result
    }

    private suspend fun settleUploaded(file: File) = withContext(Dispatchers.IO) { onUploaded(file) }

    @Suppress("TooGenericExceptionCaught") // network, JSON and file errors all become one status line
    private suspend fun executeUpload(file: File, trim: Boolean): LogUploadResult = withContext(Dispatchers.IO) {
        if (!file.isFile || !file.canRead() || file.length() <= 0L) {
            Log.w(TAG, "upload missing file")
            return@withContext LogUploadResult.Missing
        }
        val size = file.length()
        if (size > MAX_UPLOAD_BYTES) {
            Log.w(TAG, "upload too big: ${size / 1024} KB")
            return@withContext LogUploadResult.TooLarge
        }
        val carProfile = profile()
        val request = buildRequest(file, carProfile, trim)
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.code == HTTP_TOO_LARGE) {
                    Log.w(TAG, "upload rejected: too big (${size / 1024} KB)")
                    return@withContext LogUploadResult.TooLarge
                }
                if (!response.isSuccessful) {
                    Log.w(TAG, "upload failed: HTTP ${response.code}")
                    return@withContext LogUploadResult.Failed("HTTP ${response.code}")
                }
                val json = runCatching { JSONObject(body) }.getOrNull()
                val id = json?.optString("id").orEmpty()
                val url = json?.optString("url").orEmpty().ifBlank {
                    if (id.isBlank()) "" else "${baseUrl.trimEnd('/')}/?log=$id"
                }
                if (url.isBlank()) {
                    Log.w(TAG, "upload failed: bad response")
                    return@withContext LogUploadResult.Failed("bad response")
                }
                val profileSummary = carProfile?.let(CarProfileFormat::summary) ?: "profile=-"
                Log.i(TAG, "upload ok: size=${size / 1024} KB id=$id $profileSummary")
                LogUploadResult.Uploaded(id = id, url = url)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "upload failed: ${e.javaClass.simpleName}: ${e.message}")
            LogUploadResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun buildRequest(file: File, carProfile: CarProfile?, trim: Boolean): Request {
        val safeName = file.name.replace(HEADER_BREAKING_CHARS, "_")
        val builder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/logs")
            .header("User-Agent", "DiKa/${BuildConfig.VERSION_NAME}")
            .header("X-File-Name", URLEncoder.encode(safeName, "UTF-8").replace("+", "%20"))
            .header("X-App-Version", BuildConfig.VERSION_NAME)
            .header("X-Device-Model", (Build.MODEL ?: "").replace(HEADER_BREAKING_CHARS, "_"))
            // Six letters the owner can read aloud; the site lists a unit's uploads by them.
            .header("X-Device-Code", deviceCode())
            .header("Content-Encoding", "gzip")
        if (carProfile != null) {
            DebugUploadHeaders.of(carProfile).forEach { (name, value) -> builder.header(name, value) }
        }
        // Brand, hardware platform and Android version, queryable without reading the log body.
        DeviceIdentityHeaders.of(carProfile?.identity?.autoType)
            .forEach { (name, value) -> builder.header(name, value) }
        return builder.post(
            GzipFileRequestBody(
                file,
                TEXT_MEDIA_TYPE,
                trimHeaderBytes = if (trim) autoUpload.headerBytes else 0L,
                trimTailBytes = if (trim) autoUpload.tailBytes else 0L,
            ),
        ).build()
    }

    companion object {
        const val TAG = "LogUpload"
        const val DEFAULT_BASE_URL = "https://debug.cosvast.com"
        const val MAX_UPLOAD_BYTES = 50L * 1024L * 1024L

        /** Automatic uploads above this size wait for Wi-Fi; manual uploads are never gated. */
        internal const val WIFI_GATE_BYTES = 1024L * 1024L

        /** [FaultBudget] class of a finished recording sent by itself; boot reports use their own. */
        internal const val BUDGET_KIND = "logrecord"

        /** Automatic uploads keep this much of the diagnostic header plus the newest 4 MB. */
        internal const val AUTO_HEADER_BYTES = 64L * 1024L
        internal const val AUTO_TAIL_BYTES = 4L * 1024L * 1024L

        internal fun deferAutoUpload(sizeBytes: Long, wifi: Boolean): Boolean =
            sizeBytes > WIFI_GATE_BYTES && !wifi

        private const val HTTP_TOO_LARGE = 413
        private val TEXT_MEDIA_TYPE = "text/plain; charset=utf-8".toMediaType()
        private val HEADER_BREAKING_CHARS = Regex("[\\r\\n]")
    }
}

/** Limits for the automatic upload path; tests shrink them to exercise trimming cheaply. */
internal data class AutoUploadPolicy(
    val wifiAvailable: () -> Boolean = { true },
    val headerBytes: Long = LogUploader.AUTO_HEADER_BYTES,
    val tailBytes: Long = LogUploader.AUTO_TAIL_BYTES,
)

/**
 * Streams a file through gzip so a 50 MB log leaves the car as a few MB. In automatic mode a large
 * file keeps its header plus a bounded tail, dropping the middle that no longer explains the issue.
 */
private class GzipFileRequestBody(
    private val file: File,
    private val mediaType: MediaType,
    private val trimHeaderBytes: Long = 0L,
    private val trimTailBytes: Long = 0L,
) : RequestBody() {
    private val trimmed: Boolean
        get() = trimHeaderBytes > 0L && trimTailBytes > 0L &&
            file.length() > trimHeaderBytes + trimTailBytes

    override fun contentType(): MediaType = mediaType

    override fun contentLength(): Long = -1L

    override fun writeTo(sink: BufferedSink) {
        val buffered = GzipSink(sink).buffer()
        if (trimmed) writeTrimmed(buffered) else file.inputStream().source().use { buffered.writeAll(it) }
        buffered.close()
    }

    private fun writeTrimmed(out: BufferedSink) {
        val size = file.length()
        RandomAccessFile(file, "r").use { raf ->
            writeHeader(raf, out)
            out.writeUtf8(
                "\n--- [trimmed: first ${trimHeaderBytes / 1024} KB + last ${trimTailBytes / 1024 / 1024} MB " +
                    "of ${size / 1024} KB] ---\n",
            )
            val tailStart = maxOf(trimHeaderBytes, size - trimTailBytes)
            raf.seek(tailStart)
            if (tailStart > trimHeaderBytes) skipPartialLine(raf)
            copyTail(raf, out)
        }
    }

    private fun writeHeader(raf: RandomAccessFile, out: BufferedSink) {
        val header = ByteArray(trimHeaderBytes.toInt())
        raf.readFully(header)
        var end = header.size
        while (end > 0 && header[end - 1] != '\n'.code.toByte()) end--
        out.write(header, 0, if (end > 0) end else header.size)
    }

    private fun skipPartialLine(raf: RandomAccessFile) {
        while (true) {
            val b = raf.read()
            if (b == -1 || b == '\n'.code) break
        }
    }

    private fun copyTail(raf: RandomAccessFile, out: BufferedSink) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            val read = raf.read(buffer)
            if (read <= 0) break
            out.write(buffer, 0, read)
        }
    }

    private companion object {
        const val COPY_BUFFER_BYTES = 16 * 1024
    }
}
