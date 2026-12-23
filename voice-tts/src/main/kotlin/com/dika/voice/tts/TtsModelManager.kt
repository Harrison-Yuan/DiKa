package com.dika.voice.tts

import android.content.Context
import com.dika.voice.models.ModelInstaller
import com.dika.voice.models.ModelIntegrity
import com.dika.voice.models.ModelManifest
import com.dika.voice.models.ModelSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import com.dika.voice.models.ModelGuardRecovery

/** Downloads and unpacks a TTS voice archive, selected by [TtsVoice.modelDirId]
 *  (several voices can share one archive/dir).
 *  Archive layout: one top-level dir holding the Chinese VITS set (model .onnx +
 *  tokens.txt + lexicon.txt + rule FSTs), under filesDir/tts/<modelDirId>.
 *  Same shape as AsrModelManager for the ASR models. */
class TtsModelManager(
    private val context: Context,
    private val http: OkHttpClient,
) {
    private val installer = ModelInstaller(http, context.cacheDir)

    private fun baseDir(modelDirId: String) = File(context.filesDir, "tts/$modelDirId")

    private fun stagingDir(modelDirId: String) = File(context.filesDir, "tts/.staging-$modelDirId")

    private fun backupDir(modelDirId: String) = File(context.filesDir, "tts/$modelDirId.old")

    fun modelDirPath(modelDirId: String): String = baseDir(modelDirId).absolutePath

    /** The archive's .onnx filename is not hardcoded — find the single model file.
     *  AppleDouble sidecar files (._*.onnx) are skipped; they crash sherpa-onnx. */
    fun onnxFile(modelDirId: String): File? =
        baseDir(modelDirId).listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".onnx") && !it.name.startsWith("._") }

    /**
     * Absolute comma-separated rule FST list for [OfflineTtsConfig.ruleFsts].
     *
     * Filtered by what is actually on disk, and in a fixed order: an FST path that does not exist is not
     * a warning in sherpa-onnx but a failed frontend, and a frontend its C++ code rejects text with is an
     * `exit(-1)` — the process dies with no Java throwable (see [SherpaTtsEngine.createTts]).
     */
    fun ruleFsts(voice: TtsVoice): String =
        voice.kind.ruleFstFiles().map { File(baseDir(voice.modelDirId), it) }
            .filter { it.isFile }
            .joinToString(",") { it.absolutePath }

    /** The character-to-pinyin lexicon the engine phonemizes with ("" if the kind needs none). */
    fun lexiconPath(voice: TtsVoice): String =
        voice.kind.lexiconFile()?.let { File(baseDir(voice.modelDirId), it).absolutePath } ?: ""

    /**
     * The jieba word dictionary, as a path — or "" when the archive has none.
     *
     * This is the difference between reading a sentence and reading a string of characters: Chinese VITS
     * models get their tone sandhi (一/不 变调, 三声连读) and their pause placement from a SEGMENTED
     * sentence, and segmentation needs this directory. Pointing the engine at a directory the archive
     * does not ship is an error, so an absent one is reported as empty rather than guessed.
     */
    fun dictDir(voice: TtsVoice): String {
        val dir = File(baseDir(voice.modelDirId), TtsModelKind.DICT_DIR)
        return if (dir.isDirectory) dir.absolutePath else ""
    }

    fun isReady(voice: TtsVoice): Boolean = hasVoiceLayout(baseDir(voice.modelDirId), voice.kind)

    /** Every on-disk file this voice needs, named as in the integrity manifest. */
    private fun modelFiles(dir: File, kind: TtsModelKind): List<File> {
        val onnx = dir.listFiles()?.firstOrNull {
            it.isFile && it.name.endsWith(".onnx") && !it.name.startsWith("._")
        }
        return listOfNotNull(onnx) + kind.requiredFiles().map { File(dir, it) }
    }

    private fun manifestFile(dir: File) = File(dir, ModelManifest.FILE_NAME)

    private fun unverifiedMarker(voice: TtsVoice) = File(baseDir(voice.modelDirId), UNVERIFIED_MARKER)

    /** SHA-256 of every model file, taken when the archive is known good (after unpack / first load). */
    private fun writeManifest(dir: File, kind: TtsModelKind) {
        val hashes = modelFiles(dir, kind).associate { it.name to installer.sha256(it) }
        installer.writeManifest(manifestFile(dir), hashes)
    }

    /**
     * Compares the voice with the hashes recorded when it was known good. Only a real mismatch or
     * missing file is CORRUPT; an install from before manifests is UNVERIFIED (kept once, never
     * deleted on a guess).
     */
    suspend fun verifyIntegrity(voice: TtsVoice): ModelIntegrity = withContext(Dispatchers.IO) {
        diskMutex.withLock {
            if (!isReady(voice)) return@withLock ModelIntegrity.CORRUPT
            val dir = baseDir(voice.modelDirId)
            val files = modelFiles(dir, voice.kind).associateBy { it.name }
            installer.verifyFiles(files, installer.readManifest(manifestFile(dir)))
        }
    }

    fun unverifiedKeptBefore(voice: TtsVoice): Boolean = unverifiedMarker(voice).isFile

    /** A tripped guard kept an unverifiable model once; a second unverifiable trip deletes it. */
    suspend fun markUnverifiedKept(voice: TtsVoice) {
        withContext(Dispatchers.IO) {
            diskMutex.withLock {
                runCatching {
                    unverifiedMarker(voice).parentFile?.mkdirs()
                    unverifiedMarker(voice).createNewFile()
                }
            }
        }
    }

    /**
     * After the native TTS engine loaded the files successfully: record the hashes for installs
     * that predate manifests, and settle a kept-unverified trip. Never throws.
     */
    suspend fun recordIntegrityIfMissing(voice: TtsVoice) {
        withContext(Dispatchers.IO) {
            runCatching {
                diskMutex.withLock {
                    if (!isReady(voice)) return@withLock
                    val dir = baseDir(voice.modelDirId)
                    if (!manifestFile(dir).isFile) writeManifest(dir, voice.kind)
                    unverifiedMarker(voice).delete()
                }
            }
        }
    }

    /** Adapter for the shared [ModelGuardRecovery] policy (same verify/keep/delete contract as ASR). */
    fun guardFiles(voice: TtsVoice): ModelGuardRecovery.Files = object : ModelGuardRecovery.Files {
        override suspend fun verifyIntegrity(): ModelIntegrity = verifyIntegrity(voice)
        override fun unverifiedKeptBefore(): Boolean = this@TtsModelManager.unverifiedKeptBefore(voice)
        override suspend fun markUnverifiedKept() = this@TtsModelManager.markUnverifiedKept(voice)
        override suspend fun delete() = delete(voice.modelDirId)
    }

    /** Revision of the archive unpacked in [dir]; installs from before revisions carry no
     *  mark and hold revision 1. */
    private fun installedRevision(dir: File): Int =
        File(dir, REVISION_FILE).takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: 1

    /** True when [voice] is on disk and still speaks, but from an older archive than
     *  [TtsVoice.archiveRevision]: its new archive should be fetched over it. */
    fun isOutdated(voice: TtsVoice): Boolean =
        isReady(voice) && installedRevision(baseDir(voice.modelDirId)) < voice.archiveRevision

    /** Serializes all disk mutations of the model dir: a delete can never
     *  interleave with download's commit (unpack) section, so a cancelled
     *  download cannot recreate a dir the user just deleted. */
    internal val diskMutex = Mutex()

    suspend fun delete(modelDirId: String) {
        diskMutex.withLock {
            baseDir(modelDirId).deleteRecursively()
            stagingDir(modelDirId).deleteRecursively()
            backupDir(modelDirId).deleteRecursively()
        }
    }

    suspend fun download(voice: TtsVoice, onProgress: (Int) -> Unit): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tmp = installer.tempFile("tts-${voice.modelDirId}.tar.bz2")
                try {
                    installer.download(ModelSource(voice.url, null), tmp, onProgress)
                    diskMutex.withLock {
                        ensureActive()
                        val staging = stagingDir(voice.modelDirId)
                        val target = baseDir(voice.modelDirId)
                        staging.deleteRecursively()
                        staging.mkdirs()
                        try {
                            installer.untarFlatten(tmp, staging)
                            check(hasVoiceLayout(staging, voice.kind)) { "unpack produced incomplete model dir" }
                            writeManifest(staging, voice.kind)
                            unverifiedMarker(voice).delete()
                            File(staging, REVISION_FILE).writeText(voice.archiveRevision.toString())
                            installer.publishStaged(staging, target, backupDir(voice.modelDirId))
                        } catch (t: Throwable) {
                            staging.deleteRecursively()
                            throw t
                        }
                    }
                    ensureActive()
                } finally {
                    tmp.delete()
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

    /** Test seam delegating to the shared installer. */
    internal suspend fun untarFlatten(archive: File, target: File) =
        installer.untarFlatten(archive, target)

    companion object {
        const val DEFAULT_VOICE_ID = TtsVoiceCatalog.DEFAULT_ID
        /** Holds [TtsVoice.archiveRevision] of the unpacked archive (see isOutdated). */
        private const val REVISION_FILE = "archive-revision"
        /** Marker: a tripped load guard once kept files it could not verify. */
        private const val UNVERIFIED_MARKER = ".unverified_kept"

        internal fun isJunkPath(path: String): Boolean = ModelInstaller.isJunkPath(path)

        /** Which files a downloaded archive must contain to load: a model .onnx, the lexicon,
         *  and the rule FSTs (without them "22 度" is not read as 二十二度). Delegates to the
         *  model kind so a new family brings its own layout. */
        fun hasVoiceLayout(dir: File, kind: TtsModelKind): Boolean = kind.hasLayout(dir)
    }
}
