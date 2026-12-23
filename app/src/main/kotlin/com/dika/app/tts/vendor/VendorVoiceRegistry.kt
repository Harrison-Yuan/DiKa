package com.dika.app.tts.vendor

import android.content.Context
import android.net.Uri
import android.util.Log
import com.dika.app.diagnostics.Trace
import com.dika.app.diagnostics.TraceArea
import com.dika.voice.tts.DEFAULT_VENDOR_SAMPLE_RATE
import com.dika.voice.tts.VendorVoiceSource
import com.dika.voice.tts.pack.MultiTtsPackAdapter
import com.dika.voice.tts.pack.PackArchive
import com.dika.voice.tts.pack.VendorVoicePack
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class VendorVoiceState(
    val voices: List<VendorVoicePack> = emptyList(),
    val importing: Boolean = false,
    val importError: String? = null,
)

/**
 * 已导入的外部语音包：解包、去重、扫描，以及作为 [VendorVoiceSource] 供 TTS 路由合成。
 *
 * 与 [VendorVoiceManager] 分开：后者只负责「试听」（它需要 TtsEngine 播放 PCM，而 TtsRouter 又需要
 * 本注册表出声，放在一个类里就是构造环）。
 */
@Singleton
class VendorVoiceRegistry @Inject constructor(
    @ApplicationContext private val context: Context,
    private val runtime: VendorVcsRuntime,
) : VendorVoiceSource {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(VendorVoiceState())
    val state: StateFlow<VendorVoiceState> = _state.asStateFlow()

    private val adapter = MultiTtsPackAdapter()
    private val baseDir: File get() = File(context.filesDir, "tts/multitts")

    /** acoustic 文件摘要按路径缓存：一次进程内反复打开设置页不再重算 26 MB。 */
    private val digests = ConcurrentHashMap<String, String>()

    init {
        refresh()
    }

    fun refresh() {
        scope.launch {
            val voices = scan()
            _state.update { it.copy(voices = voices) }
        }
    }

    // The vendor SDK and the OEM ContentResolver fail in whatever way they like (IOException,
    // SecurityException, IllegalStateException from a half-implemented provider); the import must
    // always end with a readable error line instead of an uncaught coroutine crash.
    @Suppress("TooGenericExceptionCaught") // best-effort import, the reason is shown and traced
    fun importZip(uri: Uri) {
        if (_state.value.importing) return
        _state.update { it.copy(importing = true, importError = null) }
        scope.launch {
            val staging = File(baseDir, ".staging-${System.nanoTime()}")
            try {
                baseDir.mkdirs()
                Log.i(TAG, "import start: scheme=${uri.scheme} authority=${uri.authority}")
                openPickedFile(context, uri).use { PackArchive.extractZip(it, staging) }
                val root = resolvePackRoot(staging)
                val declared = adapter.read(root)
                val voices = mergeSameModelVoices(declared.vendorPacks) { it.acoustic().let(::digest) }
                if (voices.isEmpty()) {
                    error(declared.unsupported.firstOrNull()?.reason ?: "包内没有可用的 MultiTTS 音色")
                }
                // A pack is stored under a signature of its own models, so importing the same zip
                // twice replaces one directory instead of piling up duplicate voices in the picker.
                val target = File(baseDir, "pack-${vendorPackSignature(voices) { it.acoustic().let(::digest) }}")
                if (target.isDirectory) target.deleteRecursively()
                if (!root.renameTo(target)) {
                    root.copyRecursively(target, overwrite = true)
                    root.deleteRecursively()
                }
                writeVoiceIndex(target, voices)
                staging.deleteRecursively()
                val dropped = declared.vendorPacks.size - voices.size
                Log.i(TAG, "import ok: engine=${voices.first().engine} voices=${voices.size} merged=$dropped")
                Trace.event(
                    TraceArea.VOICE,
                    "vendor-tts-import",
                    "engine" to voices.first().engine,
                    "voices" to voices.size,
                    "merged" to dropped,
                )
                _state.update { it.copy(importing = false, voices = scan()) }
            } catch (e: CancellationException) {
                staging.deleteRecursively()
                throw e
            } catch (e: Throwable) {
                staging.deleteRecursively()
                Log.w(TAG, "multitts import failed", e)
                Trace.event(
                    TraceArea.VOICE,
                    "vendor-tts-import",
                    "ok" to false,
                    "error" to (e.message ?: e.javaClass.simpleName),
                )
                _state.update { it.copy(importing = false, importError = e.message ?: "导入失败") }
            }
        }
    }

    /** Removes the whole pack directory that owns [voiceId] (voices of one pack share its files). */
    fun deletePack(voiceId: String) {
        val voice = _state.value.voices.firstOrNull { it.id == voiceId } ?: return
        scope.launch {
            runtime.cancel()
            val pack = voice.packDir
            val ok = pack.isDirectory && runCatching { pack.deleteRecursively() }.getOrDefault(false)
            digests.keys.removeAll { it.startsWith(pack.absolutePath) }
            Log.i(TAG, "pack delete: ${pack.name} ok=$ok")
            Trace.event(TraceArea.VOICE, "vendor-tts-delete", "pack" to pack.name, "ok" to ok)
            _state.update { it.copy(voices = scan()) }
        }
    }

    private fun digest(file: File): String =
        digests.getOrPut(file.absolutePath) { fileContentDigest(file) }

    private fun scan(): List<VendorVoicePack> {
        val dirs = baseDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: emptyList()
        return dirs.flatMap { dir ->
            val declared = runCatching { adapter.read(dir).vendorPacks }
                .onFailure { Log.w(TAG, "scan failed: ${dir.name}", it) }
                .getOrDefault(emptyList())
                .filter { VcsPackValidator.hasVoice(it) }
            // The kept ids were decided at import time; reading them back costs no model hashing,
            // so the first reply after a boot sees the imported voice as selected right away.
            val kept = readVoiceIndex(dir)
            if (kept != null) declared.filter { it.id in kept }
            else mergeSameModelVoices(declared) { digest(it.acoustic()) }.also { writeVoiceIndex(dir, it) }
        }.sortedBy { it.displayName }
    }

    // --- VendorVoiceSource: the imported voices as the reply voice of the agent ---

    override fun owns(voiceId: String): Boolean = find(voiceId) != null

    override fun sampleRate(voiceId: String): Int =
        find(voiceId)?.sampleRate?.takeIf { it > 0 } ?: DEFAULT_VENDOR_SAMPLE_RATE

    override suspend fun synthesize(voiceId: String, text: String): FloatArray {
        val voice = find(voiceId) ?: error("未导入的音色：$voiceId")
        val pcm = withContext(Dispatchers.IO) { runtime.synthesize(voice, text) }
        if (pcm.isEmpty()) error("${voice.displayName}在本车没有出声（SDK 返回空音频）")
        return pcm
    }

    override fun cancel() = runtime.cancel()

    private fun find(voiceId: String): VendorVoicePack? =
        _state.value.voices.firstOrNull { it.id == voiceId }

    private companion object {
        private const val TAG = "VendorVoiceManager"
    }
}

/** 包内 `vcstts/acoustic/<code>` 那个模型文件。 */
private fun VendorVoicePack.acoustic(): File = VendorVcsRuntime.acousticFile(this)

/** Per-pack file listing the voice ids DiKa keeps from that pack (post-merge). */
private const val VOICE_INDEX = ".dika-voices"

private fun readVoiceIndex(dir: File): Set<String>? {
    val file = File(dir, VOICE_INDEX)
    if (!file.isFile) return null
    return runCatching { file.readLines().filter(String::isNotBlank).toSet() }.getOrNull()
}

private fun writeVoiceIndex(dir: File, voices: List<VendorVoicePack>) {
    runCatching {
        dir.mkdirs()
        File(dir, VOICE_INDEX).writeText(voices.joinToString("\n") { it.id } + "\n")
    }.onFailure { Log.w("VendorVoiceManager", "voice index not saved: ${dir.name}", it) }
}

/** 解包根目录可能在多一层文件夹里（zip 里包了一层目录名）。 */
private fun resolvePackRoot(staging: File): File {
    if (File(staging, "config.yaml").isFile) return staging
    return staging.listFiles()?.firstOrNull { it.isDirectory && File(it, "config.yaml").isFile } ?: staging
}

/** 模型内容摘要：同名不同内容、不同名同内容都要分得清，所以直接读文件。 */
private fun fileContentDigest(file: File): String = runCatching {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            md.update(buffer, 0, read)
        }
    }
    md.digest().joinToString("") { "%02x".format(it) }
}.getOrDefault("size-${file.length()}")

/** A code that marks the same model under a 3D / dynamic label rather than a different voice. */
private val DYNAMIC_LABEL = Regex("(dongtai|dynamic|3d)", RegexOption.IGNORE_CASE)

/**
 * Voices whose model bytes are identical collapse into one entry.
 *
 * The field pack ships `xiaotuantuan` and `xiaotuantuandongtai` as the *same* 13 MB model (same
 * MD5) — the second is only a 3D label the vendor SDK answers with no audio at all. Listing it as a
 * choice would offer the driver a row that cannot speak, so the merge keeps one representative per
 * distinct model, preferring the plain label.
 */
internal fun mergeSameModelVoices(
    voices: List<VendorVoicePack>,
    digestOf: (VendorVoicePack) -> String,
): List<VendorVoicePack> = voices
    .groupBy { voice -> runCatching { digestOf(voice) }.getOrDefault(voice.code) }
    .values
    .map { group -> group.minWithOrNull(REP_PREFERENCE) ?: group.first() }
    .sortedWith(compareBy({ it.engine }, { it.displayName }))

private val REP_PREFERENCE: Comparator<VendorVoicePack> = compareBy<VendorVoicePack> {
    DYNAMIC_LABEL.containsMatchIn(it.code)
}.thenBy { it.code.length }.thenBy { it.code }

/** Stable short signature of a pack's model set: the import directory name, so re-imports replace. */
internal fun vendorPackSignature(
    voices: List<VendorVoicePack>,
    digestOf: (VendorVoicePack) -> String,
): String {
    val material = voices.sortedBy { it.code }
        .joinToString("|") { "${it.code}:${runCatching { digestOf(it) }.getOrDefault("")}" }
    val md = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
    return md.joinToString("") { "%02x".format(it) }.take(12)
}
