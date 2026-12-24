package com.dika.voice.asr

import android.content.Context
import com.dika.voice.models.ModelInstaller
import com.dika.voice.models.ModelIntegrity
import com.dika.voice.models.ModelManifest
import com.dika.voice.models.ModelSource
import com.dika.voice.models.ModelStamp
import com.dika.voice.models.StampVerdict
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import com.dika.voice.core.VoiceLanguage

/** Downloads and unpacks an ASR model described by [spec] (sherpa-onnx archive: SenseVoice and
 *  Paraformer ship model.int8.onnx + tokens.txt under one top-level dir) plus the shared standalone
 *  silero VAD .onnx file, into filesDir/asr/. Same staging + atomic-rename shape as TtsModelManager. */
class AsrModelManager(
    private val context: Context,
    private val http: OkHttpClient,
    /** Free bytes on the volume backing filesDir and cacheDir -- the same /data partition
     *  on every DiLink head unit. Injectable so unit tests never depend on the host disk. */
    private val usableSpace: () -> Long = { context.filesDir.usableSpace },
    val spec: AsrModelSpec = AsrModelSpec.PARAFORMER_ZH_SMALL,
) {
    /** Which stage of [download] a reported percentage belongs to. The unpack of a ~153 MiB
     *  bzip2 archive takes minutes on a DiLink 3 and pulls nothing over the network, so the
     *  UI must be able to label it as something other than "Downloading" (issue: progress
     *  appears stuck at 99% on Song Plus / DiLink 3.0). */
    enum class Phase { DOWNLOAD, UNPACK, VAD }

    /** Thrown by [download] when the storage precheck refuses to start. Carries both numbers
     *  so the UI can tell the user how much needs freeing instead of just "failed". */
    class InsufficientStorageException(
        val requiredBytes: Long,
        val availableBytes: Long,
    ) : IOException("needs $requiredBytes free bytes, only $availableBytes available")

    private val installer = ModelInstaller(http, context.cacheDir)

    private fun baseDir() = File(context.filesDir, "asr/${spec.dirName}")

    private fun stagingDir() = File(context.filesDir, "asr/.staging-${spec.dirName}")

    private fun backupDir() = File(context.filesDir, "asr/${spec.dirName}.old")

    private fun vadFile() = File(context.filesDir, "asr/silero_vad.onnx")

    /** SHA-256 of model.int8.onnx and tokens.txt, inside the model dir so it is published and
     *  deleted together with the files it describes. */
    private fun modelManifest(dir: File = baseDir()) = File(dir, MODEL_MANIFEST)

    /** Marker written inside the model dir after the native recognizer loads it successfully, so
     *  delete() and a fresh publish drop it automatically. */
    private fun loadedOkMarker(dir: File = baseDir()) = File(dir, LOADED_OK_MARKER)

    private fun vadManifest() = File(context.filesDir, "asr/silero_vad.onnx.sha256")

    /** Marker: a tripped load guard once kept files it could not verify (see [markUnverifiedKept]). */
    private fun unverifiedMarker() = File(context.filesDir, "asr/.unverified_kept-${spec.dirName}")

    /** Marker for VAD-only recovery (online languages with no offline recognition model). */
    private fun vadUnverifiedMarker() = File(context.filesDir, "asr/.unverified_kept-vad")

    fun modelPath(): String = File(baseDir(), modelFileName()).absolutePath

    /** Whisper decoder path; unused by the single-file SenseVoice/Paraformer archives. */
    fun decoderPath(): String = File(baseDir(), WHISPER_DECODER_FILE).absolutePath

    fun tokensPath(): String = File(baseDir(), tokensFileName()).absolutePath

    fun modelKind(): AsrModelKind = spec.kind

    fun vadPath(): String = vadFile().absolutePath

    private fun modelFileName(): String =
        if (spec.kind == AsrModelKind.WHISPER) WHISPER_ENCODER_FILE else MODEL_FILE

    private fun tokensFileName(): String =
        if (spec.kind == AsrModelKind.WHISPER) WHISPER_TOKENS_FILE else TOKENS_FILE

    private fun requiredModelFiles(): List<String> = when (spec.kind) {
        AsrModelKind.WHISPER -> listOf(WHISPER_ENCODER_FILE, WHISPER_DECODER_FILE, WHISPER_TOKENS_FILE)
        AsrModelKind.SENSE_VOICE, AsrModelKind.PARAFORMER -> listOf(MODEL_FILE, TOKENS_FILE)
    }

    private fun isModelComplete(dir: File): Boolean =
        requiredModelFiles().all { name ->
            File(dir, name).let { it.isFile && it.length() > 0 }
        }

    private fun isVadComplete(): Boolean = vadFile().let { it.isFile && it.length() > 0 }

    fun isModelReady(): Boolean = isModelComplete(baseDir())

    fun isVadReady(): Boolean = isVadComplete()

    fun isReady(): Boolean = isModelReady() && isVadReady()

    /** True once this model dir has loaded successfully in native sherpa-onnx at least once. */
    fun hasLoadedOk(): Boolean = loadedOkMarker().isFile

    /** True when this spec's model or staging directory is still on disk. */
    fun hasFilesOnDisk(): Boolean = baseDir().exists() || stagingDir().exists()

    /** Serializes all disk mutations under filesDir/asr/ across every spec manager instance:
     *  a delete can never interleave with download's commit (unpack / rename) sections, and
     *  two spec managers can never race on the shared VAD file. */
    internal val diskMutex: Mutex
        get() = sharedDiskMutex

    /** Removes this spec's recognition model, keeping the shared VAD. */
    suspend fun delete() {
        diskMutex.withLock {
            baseDir().deleteRecursively()
            stagingDir().deleteRecursively()
            backupDir().deleteRecursively()
            unverifiedMarker().delete()
        }
    }

    /** Removes the shared VAD file and its manifest (used by guard recovery when VAD is corrupt). */
    suspend fun deleteVad() {
        diskMutex.withLock {
            vadFile().delete()
            vadManifest().delete()
            ModelStamp.fileFor(vadManifest()).delete()
            vadUnverifiedMarker().delete()
        }
    }

    /** name -> file for every recognition file this spec's manifest describes. */
    private fun modelFiles(dir: File = baseDir()): Map<String, File> =
        requiredModelFiles().associateWith { File(dir, it) }

    /** name -> file for the shared VAD, the second half of what [verifyIntegrity] reads. */
    private fun vadFiles(): Map<String, File> = mapOf(VAD_KEY to vadFile())

    /**
     * Has anything happened to this spec's model files since their hashes were recorded? A
     * [StampVerdict.MATCHING] answer lets the start-up pre-warm load them without reading ~75-160 MB of
     * SHA-256 first, which on the Song Pro cost the driver's first voice press 4-6 seconds
     * (`warm-wait ms=3939..6298`, 2026-12-23) — forty times the cost of the recognition itself.
     *
     * Nothing here asserts integrity: [verifyIntegrity] remains the authority, and the load guard's
     * recovery path still runs it in full.
     */
    fun preflightRecognizer(): StampVerdict = installer.stampVerdict(modelManifest(), modelFiles())

    /** The same cheap question for the shared VAD. */
    fun preflightVad(): StampVerdict = installer.stampVerdict(vadManifest(), vadFiles())

    /**
     * Compares this spec's model, tokens and the shared VAD file with the SHA-256 recorded when
     * they were known good: at download, or after their first successful load on installs older
     * than the hashes. Reads ~75-160 MB, so it runs only when the load guard tripped or a stamp says
     * the bytes moved.
     */
    suspend fun verifyIntegrity(): ModelIntegrity = withContext(Dispatchers.IO) {
        diskMutex.withLock {
            if (!isReady()) return@withLock ModelIntegrity.CORRUPT
            val dir = baseDir()
            val expected = installer.readManifest(modelManifest(dir)) +
                (installer.readManifest(vadManifest())[VAD_KEY]?.let { mapOf(VAD_KEY to it) } ?: emptyMap())
            val files = modelFiles(dir) + vadFiles()
            val verdict = installer.verifyFiles(files, expected)
            if (verdict == ModelIntegrity.INTACT) {
                // Files that just passed on their hashes get a fresh stamp too: an install predating
                // stamps pays the full read once and then never again. UNVERIFIED (no reference yet)
                // deliberately keeps no stamp — the next tripped guard must still be able to say so.
                runCatching {
                    ModelStamp.write(ModelStamp.fileFor(modelManifest(dir)), ModelStamp.of(modelFiles(dir)))
                    ModelStamp.write(ModelStamp.fileFor(vadManifest()), ModelStamp.of(vadFiles()))
                }
            }
            verdict
        }
    }

    /** Checks only the shared VAD file against its recorded SHA-256 (for online languages). */
    suspend fun verifyVadIntegrity(): ModelIntegrity = withContext(Dispatchers.IO) {
        diskMutex.withLock {
            if (!isVadComplete()) return@withLock ModelIntegrity.CORRUPT
            val want = installer.readManifest(vadManifest())[VAD_KEY]
                ?: return@withLock ModelIntegrity.UNVERIFIED
            if (sha256(vadFile()) != want) ModelIntegrity.CORRUPT else ModelIntegrity.INTACT
        }
    }

    /** Which recorded hashes exist, for the diagnostic dump: "model=yes vad=no". */
    fun manifestState(): String =
        "model=${if (modelManifest().isFile) "yes" else "no"} vad=${if (vadManifest().isFile) "yes" else "no"} " +
            "unverified_kept=${unverifiedMarker().isFile}"

    /** True when a tripped guard already kept unverifiable files once and they tripped again. */
    fun unverifiedKeptBefore(): Boolean = unverifiedMarker().isFile

    /** True when a tripped VAD-only guard already kept an unverifiable VAD once. */
    fun vadUnverifiedKeptBefore(): Boolean = vadUnverifiedMarker().isFile

    /** Records that a tripped guard kept files it could not verify: the next unverifiable trip
     *  deletes them. Cleared once one process loaded both the recognizer and the VAD, by a newly recorded hash, and by [delete]. */
    suspend fun markUnverifiedKept() {
        withContext(Dispatchers.IO) {
            diskMutex.withLock {
                runCatching {
                    unverifiedMarker().parentFile?.mkdirs()
                    unverifiedMarker().createNewFile()
                }
            }
        }
    }

    /** Records that a tripped VAD-only guard kept an unverifiable VAD once. */
    suspend fun markVadUnverifiedKept() {
        withContext(Dispatchers.IO) {
            diskMutex.withLock {
                runCatching {
                    vadUnverifiedMarker().parentFile?.mkdirs()
                    vadUnverifiedMarker().createNewFile()
                }
            }
        }
    }

    /**
     * After the recognizer ([model] true) or the VAD loaded: records the loaded files' SHA-256
     * when none is recorded yet (installs that predate the hashes). A file the native loader just
     * accepted is the best reference there is for the next tripped guard. Never throws.
     */
    private val loadedThisProcess = mutableSetOf<Boolean>()

    suspend fun recordIntegrityIfMissing(model: Boolean) {
        withContext(Dispatchers.IO) {
            runCatching {
                diskMutex.withLock {
                    if (model) {
                        val dir = baseDir()
                        if (isModelComplete(dir)) {
                            if (!modelManifest(dir).isFile) writeModelManifest(dir)
                            val marker = loadedOkMarker(dir)
                            if (!marker.isFile) marker.createNewFile()
                        }
                    } else {
                        if (isVadComplete() && !vadManifest().isFile) {
                            writeVerified(vadManifest(), vadFiles())
                        }
                        vadUnverifiedMarker().delete()
                    }
                    // A kept trip is settled once this process loaded both kinds of files: a
                    // recognizer that loads cannot clear the mark of a VAD that keeps crashing.
                    loadedThisProcess += model
                    if (loadedThisProcess.size == 2) unverifiedMarker().delete()
                }
            }
        }
    }

    private fun writeModelManifest(dir: File) = writeVerified(modelManifest(dir), modelFiles(dir))

    /** Records the hashes of [files] as the reference for a later tripped guard, with their size+mtime
     *  stamp written from the same stat so the two can never describe different bytes. */
    private fun writeVerified(manifest: File, files: Map<String, File>) {
        installer.writeVerified(manifest, files)
        unverifiedMarker().delete()
        if (manifest == vadManifest()) vadUnverifiedMarker().delete()
    }

    suspend fun download(onProgress: (Phase, Int) -> Unit): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tmpVad = installer.tempFile("silero_vad-${spec.dirName}.onnx.tmp")
                tmpVad.delete()
                // When the model dir is already complete and only the shared VAD is missing
                // (e.g. after VAD-only recovery deleted a corrupt file), skip the archive and
                // fetch only the VAD. When everything is already present, proceed with a full
                // download so explicit repair/re-download still checks storage and keeps the
                // existing model on failure.
                if (isModelComplete(baseDir()) && !isVadReady()) {
                    try {
                        fetchAndPublishVad(tmpVad) { pct ->
                            onProgress(Phase.VAD, UNPACK_END + (pct * (100 - UNPACK_END)) / 100)
                        }
                        onProgress(Phase.VAD, 100)
                        ensureActive()
                    } finally {
                        tmpVad.delete()
                    }
                    return@runCatching
                }
                val tmpArchive = installer.tempFile("${spec.dirName}.tar.bz2")
                // Leftovers of a run the car's power-off killed before `finally` ran: the
                // archive in cacheDir and a half-written staging dir. They would count as
                // occupied space in the precheck below and refuse every retry although
                // freeing them is enough, with no delete button until a model is ready.
                tmpArchive.delete()
                diskMutex.withLock { stagingDir().deleteRecursively() }
                // Precheck before the first byte: the peak need is the archive in cacheDir plus
                // its same-size unpack in staging. Without this the run dies many minutes in,
                // as an opaque "unpack produced incomplete model dir".
                val free = usableSpace()
                if (free < spec.requiredFreeBytes) throw InsufficientStorageException(spec.requiredFreeBytes, free)
                try {
                    // Model archive: 0..DOWNLOAD_WEIGHT of the combined progress.
                    installer.download(
                        ModelSource(spec.url, spec.archiveSha256),
                        tmpArchive,
                    ) { pct ->
                        onProgress(Phase.DOWNLOAD, (pct * DOWNLOAD_WEIGHT) / 100)
                    }
                    ensureActive()
                    unpackAndPublish(tmpArchive, onProgress)
                    ensureActive()

                    // Shared VAD: fetch only when missing; otherwise finish at 100%.
                    if (!isVadReady()) {
                        fetchAndPublishVad(tmpVad) { pct ->
                            onProgress(Phase.VAD, UNPACK_END + (pct * (100 - UNPACK_END)) / 100)
                        }
                    }
                    // Explicit 100: a chunked VAD response has no contentLength (or VAD was
                    // already present), so the loop above would stop short without this tick.
                    onProgress(Phase.VAD, 100)
                    // Cancelled between commit and return: don't report success --
                    // the serialized delete() removes the files, state must not flip.
                    ensureActive()
                } finally {
                    tmpArchive.delete()
                    tmpVad.delete()
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

    /** Downloads only the shared silero VAD file (used by online languages with no local model). */
    suspend fun downloadVad(onProgress: (Int) -> Unit = {}): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tmpVad = installer.tempFile("silero_vad-${spec.dirName}-vad-only.onnx.tmp")
                tmpVad.delete()
                try {
                    fetchAndPublishVad(tmpVad, onProgress)
                    onProgress(100)
                    ensureActive()
                } finally {
                    tmpVad.delete()
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

    private suspend fun unpackAndPublish(tmpArchive: File, onProgress: (Phase, Int) -> Unit) {
        diskMutex.withLock {
            // Checked under the lock: a delete that cancelled us has either finished (we bail
            // here) or runs strictly after this whole commit section (and removes its result).
            coroutineContext.ensureActive()
            val staging = stagingDir()
            val target = baseDir()
            staging.deleteRecursively()
            staging.mkdirs()
            try {
                // Unpack: DOWNLOAD_WEIGHT..UNPACK_END of the combined progress.
                untarFlatten(tmpArchive, staging) { pct ->
                    onProgress(Phase.UNPACK, DOWNLOAD_WEIGHT + (pct * (UNPACK_END - DOWNLOAD_WEIGHT)) / 100)
                }
                check(isModelComplete(staging)) { "unpack produced incomplete model dir" }
                // Hashed before publishing, so the dir appears with its reference already inside.
                writeModelManifest(staging)
                // Atomic publish: the final dir only ever appears as a fully verified unpack.
                installer.publishStaged(staging, target, backupDir())
            } catch (t: Throwable) {
                staging.deleteRecursively()
                throw t
            }
        }
    }

    private suspend fun fetchAndPublishVad(tmpVad: File, onProgress: (Int) -> Unit) {
        installer.download(ModelSource(VAD_URL, vadSha256), tmpVad, onProgress)
        coroutineContext.ensureActive()
        diskMutex.withLock {
            coroutineContext.ensureActive()
            vadFile().parentFile?.mkdirs()
            vadManifest().delete()
            vadFile().delete()
            check(tmpVad.renameTo(vadFile())) { "failed to publish VAD file" }
            writeVerified(vadManifest(), vadFiles())
        }
    }

    /** Test seam delegating to the shared installer; also used by download/verify tests. */
    internal suspend fun untarFlatten(archive: File, target: File, onProgress: (Int) -> Unit = {}) =
        installer.untarFlatten(archive, target, onProgress)

    companion object {
        private val sharedDiskMutex = Mutex()
        private const val MODEL_FILE = "model.int8.onnx"
        private const val TOKENS_FILE = "tokens.txt"
        private const val WHISPER_ENCODER_FILE = "tiny-encoder.int8.onnx"
        private const val WHISPER_DECODER_FILE = "tiny-decoder.int8.onnx"
        private const val WHISPER_TOKENS_FILE = "tiny-tokens.txt"
        private const val VAD_KEY = "silero_vad.onnx"
        private const val MODEL_MANIFEST = ModelManifest.FILE_NAME
        private const val LOADED_OK_MARKER = ".loaded_ok"

        /** Hex SHA-256 of [file], streamed. */
        internal fun sha256(file: File): String = ModelManifest.sha256(file)


        const val VAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"

        /**
         * The shared Silero VAD, pinned the same way the archives are: a mirror that serves an
         * error page or a re-packed .onnx must not reach the recognizer, which would fail later as
         * an opaque crash rather than as one retried download. Measured against the current
         * k2-fsa release asset (2026-12).
         */
        const val VAD_SHA256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"

        /**
         * Test seam for the VAD pin: [VAD_URL] is a constant, so unlike a model archive (whose spec
         * a test copies) there is no other way to hand the fetch a fixture body. Production never
         * touches it; AsrModelManagerTest clears it for the download cases and pins it to its own
         * bytes in the cases that exercise the gate itself.
         */
        internal var vadSha256: String? = VAD_SHA256

        /** Slice of the combined progress spent pulling the model archive. The rest is split
         *  between the unpack (DOWNLOAD_WEIGHT..UNPACK_END) and the small standalone VAD file. */
        private const val DOWNLOAD_WEIGHT = 90
        private const val UNPACK_END = 98
    }
}

/** Singleton registry creating and caching one [AsrModelManager] per [AsrModelSpec]. */
class AsrModels(
    private val factory: (AsrModelSpec) -> AsrModelManager,
) {
    constructor(context: Context, http: OkHttpClient) : this({ spec ->
        AsrModelManager(context, http, spec = spec)
    })

    private val lock = Any()
    private val managers = mutableMapOf<String, AsrModelManager>()

    fun manager(spec: AsrModelSpec): AsrModelManager = synchronized(lock) {
        managers.getOrPut(spec.id) { factory(spec) }
    }

    /** Manager owning the shared VAD file (the default archive). */
    fun vadManager(): AsrModelManager = manager(AsrModelSpec.PARAFORMER_ZH_SMALL)

    /** Spec to load and run for [language]: the upgrade archive once ready, the target model until then. */
    fun runnableSpec(language: VoiceLanguage): AsrModelSpec =
        AsrModelSpec.runnableForLanguage(language) { manager(it).isReady() }
}
