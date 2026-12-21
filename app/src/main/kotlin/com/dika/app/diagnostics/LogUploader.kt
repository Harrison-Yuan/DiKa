package com.dika.app.diagnostics

import android.os.Build
import android.util.Log
import com.dika.app.BuildConfig
import com.dika.app.car.CarProfileFormat
import com.dika.app.data.repository.SettingsRepository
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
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
 * Telegram channel. The file stays in Download; the server returns an id and a shareable page URL.
 *
 * [run] is the automatic path: a recording that stopped for good goes up by itself unless the owner
 * turned auto-upload off. [upload] is the manual path behind the Settings button. One attempt per
 * file, no retry queue — the driver can press Upload again.
 *
 * Log tag `LogUpload` (in the recorded whitelist): sizes and verdicts only, never the log body.
 */
@Singleton
class LogUploader internal constructor(
    private val recorder: LogRecorder,
    private val settings: SettingsRepository,
    http: OkHttpClient,
    private val baseUrl: String,
    /** The unit's six-letter [DeviceCode]; a provider so tests never touch prefs. */
    private val deviceCode: () -> String = { "" },
    /** The current car profile for the upload's car-identity headers; null when omitted in tests. */
    private val profile: () -> CarProfile? = { null },
) {
    @Inject
    constructor(
        @dagger.hilt.android.qualifiers.ApplicationContext ctx: android.content.Context,
        recorder: LogRecorder,
        settings: SettingsRepository,
        http: OkHttpClient,
        carProfile: CarProfileSource,
    ) : this(recorder, settings, http, DEFAULT_BASE_URL, { DeviceCode.get(ctx) }, { carProfile.profile })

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
            handledPath = stopped.path
            if (!settings.isLogUploadAutoEnabled()) {
                Log.i(TAG, "auto upload skipped: disabled")
                return@collect
            }
            Log.i(TAG, "auto upload")
            upload(File(stopped.path))
        }
    }

    /**
     * Uploads [file] once. Returns null when another upload is already running.
     * The result is also emitted on [results] for the UI status line.
     */
    suspend fun upload(file: File): LogUploadResult? {
        if (!busy.compareAndSet(false, true)) return null
        _sending.value = true
        try {
            val result = executeUpload(file)
            _results.tryEmit(result)
            return result
        } finally {
            _sending.value = false
            busy.set(false)
        }
    }

    @Suppress("TooGenericExceptionCaught") // network, JSON and file errors all become one status line
    private suspend fun executeUpload(file: File): LogUploadResult = withContext(Dispatchers.IO) {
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
        val request = buildRequest(file, carProfile)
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

    private fun buildRequest(file: File, carProfile: CarProfile?): Request {
        val safeName = file.name.replace(HEADER_BREAKING_CHARS, "_")
        val builder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/logs")
            .header("User-Agent", "DiKa/${BuildConfig.VERSION_NAME}")
            .header("X-File-Name", URLEncoder.encode(safeName, "UTF-8").replace("+", "%20"))
            .header("X-App-Version", BuildConfig.VERSION_NAME)
            .header("X-Device-Model", (Build.MODEL ?: "").replace(HEADER_BREAKING_CHARS, "_"))
            // Six letters the owner can read aloud; the site lists a unit's uploads by them.
            .header("X-Device-Code", deviceCode())
        if (carProfile != null) {
            DebugUploadHeaders.of(carProfile).forEach { (name, value) -> builder.header(name, value) }
        }
        return builder.post(file.asRequestBody(TEXT_MEDIA_TYPE)).build()
    }

    companion object {
        const val TAG = "LogUpload"
        const val DEFAULT_BASE_URL = "https://debug.cosvast.com"
        const val MAX_UPLOAD_BYTES = 50L * 1024L * 1024L

        private const val HTTP_TOO_LARGE = 413
        private val TEXT_MEDIA_TYPE = "text/plain; charset=utf-8".toMediaType()
        private val HEADER_BREAKING_CHARS = Regex("[\\r\\n]")
    }
}
