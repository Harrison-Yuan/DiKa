package com.dika.app.tts.vendor

import android.net.Uri
import android.util.Log
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.voice.tts.TtsEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class VendorPreviewState(
    val previewingId: String? = null,
    val previewError: String? = null,
)

/**
 * 外部语音包的试听：合成一段样音并按现有播放链路放出来。
 *
 * 音色清单、导入与回复合成都在 [VendorVoiceRegistry]（它同时是 TtsRouter 的 VendorVoiceSource）；
 * 本类只多了「播放」这一步，而那一步需要 [TtsEngine]——正是 TtsRouter 自己，所以两者必须分开，
 * 否则依赖成环。
 */
@Singleton
class VendorVoiceManager @Inject constructor(
    private val registry: VendorVoiceRegistry,
    private val ttsEngine: TtsEngine,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _preview = MutableStateFlow(VendorPreviewState())
    val preview: StateFlow<VendorPreviewState> = _preview.asStateFlow()

    val state: StateFlow<VendorVoiceState> get() = registry.state

    private val previewGeneration = AtomicLong(0)
    @Volatile private var previewJob: Job? = null

    fun refresh() = registry.refresh()

    fun importZip(uri: Uri) = registry.importZip(uri)

    fun deletePack(voiceId: String) {
        stopPreview()
        registry.deletePack(voiceId)
    }

    // The SDK is a blocking native call and one voice's failure must not end the runtime (that is
    // what killed every other voice on the car): the engine stays initialized, only this preview
    // reports the error.
    @Suppress("TooGenericExceptionCaught") // JNI / HAL failures are not one exception type
    fun preview(voiceId: String, text: String) {
        val voice = registry.state.value.voices.firstOrNull { it.id == voiceId } ?: return
        stopPreview()
        val generation = previewGeneration.incrementAndGet()
        _preview.update { it.copy(previewingId = voiceId, previewError = null) }
        val startedNs = System.nanoTime()
        previewJob = scope.launch {
            try {
                val pcm = registry.synthesize(voice.id, text)
                if (previewGeneration.get() != generation) return@launch
                val played = ttsEngine.playPcm(pcm, voice.sampleRate)
                val ms = (System.nanoTime() - startedNs) / 1_000_000
                Log.i(TAG, "preview ok: voice=${voice.code} samples=${pcm.size} rate=${voice.sampleRate} ms=$ms played=$played")
                Trace.event(
                    TraceArea.VOICE,
                    "vendor-tts-preview",
                    "voice" to voice.code,
                    "samples" to pcm.size,
                    "ms" to ms,
                    "played" to played,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "VCS preview failed: ${voice.code}", e)
                Trace.event(
                    TraceArea.VOICE,
                    "vendor-tts-preview",
                    "voice" to voice.code,
                    "ok" to false,
                    "error" to (e.message ?: e.javaClass.simpleName),
                )
                if (previewGeneration.get() == generation) {
                    _preview.update { it.copy(previewError = e.message ?: e.javaClass.simpleName) }
                }
            } finally {
                if (previewGeneration.get() == generation) _preview.update { it.copy(previewingId = null) }
            }
        }
    }

    /** stopPreview bumps the generation, so a preview whose synthesis is still running in the
     *  blocking native call reports nothing when it finally returns. */
    fun stopPreview() {
        previewGeneration.incrementAndGet()
        previewJob?.cancel()
        previewJob = null
        registry.cancel()
        ttsEngine.stop()
        _preview.update { it.copy(previewingId = null) }
    }

    private companion object {
        private const val TAG = "VendorVoiceManager"
    }
}
