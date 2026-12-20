package com.dika.app.voice

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File

/** Downloads and unpacks a TTS voice archive, selected by [TtsVoice.modelDirId]
 *  (several voices can share one archive/dir -- see [TtsVoiceEngine.SUPERTONIC]).
 *  Archive layout: one top-level dir holding either the Chinese VITS set (model .onnx +
 *  tokens.txt + lexicon.txt + rule FSTs) or the fixed Supertonic file set, under
 *  filesDir/tts/<modelDirId>. Same shape as GigaAmModelManager for the ASR
 *  models. */
class TtsModelManager(
    private val context: Context,
    private val http: OkHttpClient,
) {
    private fun baseDir(modelDirId: String) = File(context.filesDir, "tts/$modelDirId")

    private fun stagingDir(modelDirId: String) = File(context.filesDir, "tts/.staging-$modelDirId")

    private fun backupDir(modelDirId: String) = File(context.filesDir, "tts/$modelDirId.old")

    fun modelDirPath(modelDirId: String): String = baseDir(modelDirId).absolutePath

    /** The archive's .onnx filename is not hardcoded — find the single model file.
     *  AppleDouble sidecar files (._*.onnx) are skipped; they crash sherpa-onnx. */
    fun onnxFile(modelDirId: String): File? =
        baseDir(modelDirId).listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".onnx") && !it.name.startsWith("._") }

    /** Archive layout per engine, shared with the setup-preset scanner (see [hasVoiceLayout]). */
    private fun isComplete(dir: File, engine: TtsVoiceEngine): Boolean = hasVoiceLayout(dir, engine)

    /** Absolute comma-separated rule FST list for [OfflineTtsConfig.ruleFsts]; empty for every
     *  engine that has no text-normalization rules of its own. */
    fun ruleFsts(voice: TtsVoice): String =
        if (voice.engine != TtsVoiceEngine.VITS_LEXICON) "" else
            RULE_FST_FILES.joinToString(",") { File(baseDir(voice.modelDirId), it).absolutePath }

    /** The character-to-pinyin lexicon the VITS_LEXICON engine phonemizes with;
     *  empty for every other engine, whose VITS config takes no lexicon. */
    fun lexiconPath(voice: TtsVoice): String =
        if (voice.engine != TtsVoiceEngine.VITS_LEXICON) "" else
            File(baseDir(voice.modelDirId), LEXICON_FILE).absolutePath

    fun isReady(voice: TtsVoice): Boolean = isComplete(baseDir(voice.modelDirId), voice.engine)

    /** Every on-disk file this voice needs, named as in the integrity manifest. */
    private fun modelFiles(voice: TtsVoice, dir: File): List<File> = when (voice.engine) {
        TtsVoiceEngine.SUPERTONIC -> SUPERTONIC_FILES.map { File(dir, it) }
        TtsVoiceEngine.VITS_LEXICON -> {
            val onnx = dir.listFiles()?.firstOrNull {
                it.isFile && it.name.endsWith(".onnx") && !it.name.startsWith("._")
            }
            listOfNotNull(onnx) +
                LEXICON_FILES.map { File(dir, it) } +
                RULE_FST_FILES.map { File(dir, it) }
        }
    }

    private fun manifestFile(dir: File) = File(dir, ModelManifest.FILE_NAME)

    private fun unverifiedMarker(voice: TtsVoice) = File(baseDir(voice.modelDirId), UNVERIFIED_MARKER)

    /** SHA-256 of every model file, taken when the archive is known good (after unpack / first load). */
    private fun writeManifest(dir: File, voice: TtsVoice) {
        val hashes = modelFiles(voice, dir).associate { it.name to ModelManifest.sha256(it) }
        ModelManifest.write(manifestFile(dir), hashes)
    }

    /**
     * Compares the voice with the hashes recorded when it was known good. Only a real mismatch or
     * missing file is CORRUPT; an install from before manifests is UNVERIFIED (kept once, never
     * deleted on a guess). Mirrors [GigaAmModelManager.verifyIntegrity] for offline TTS.
     */
    suspend fun verifyIntegrity(voice: TtsVoice): GigaAmModelManager.Integrity = withContext(Dispatchers.IO) {
        diskMutex.withLock {
            if (!isReady(voice)) return@withLock GigaAmModelManager.Integrity.CORRUPT
            val dir = baseDir(voice.modelDirId)
            val expected = ModelManifest.read(manifestFile(dir))
            val files = modelFiles(voice, dir)
            if (files.isEmpty()) return@withLock GigaAmModelManager.Integrity.CORRUPT
            var unknown = false
            for (file in files) {
                if (!file.isFile || file.length() == 0L) return@withLock GigaAmModelManager.Integrity.CORRUPT
                val want = expected[file.name]
                if (want == null) {
                    unknown = true
                    continue
                }
                if (ModelManifest.sha256(file) != want) return@withLock GigaAmModelManager.Integrity.CORRUPT
            }
            if (unknown) GigaAmModelManager.Integrity.UNVERIFIED else GigaAmModelManager.Integrity.INTACT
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
                    if (!manifestFile(dir).isFile) writeManifest(dir, voice)
                    unverifiedMarker(voice).delete()
                }
            }
        }
    }

    /** Adapter for the shared [AsrGuardRecovery] policy (same verify/keep/delete contract as ASR). */
    fun guardFiles(voice: TtsVoice): AsrGuardRecovery.Files = object : AsrGuardRecovery.Files {
        override suspend fun verifyIntegrity(): GigaAmModelManager.Integrity = verifyIntegrity(voice)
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
                val tmp = File(context.cacheDir, "tts-${voice.modelDirId}.tar.bz2")
                try {
                    // Same mirror ladder as the ASR archives: the Chinese voices (AISHELL-3,
                    // Supertonic) live on GitHub releases, where a direct fetch crawls at
                    // tens of KB/s from a Chinese network and a car power-off mid-download
                    // loses everything. fetchModelArchive tries the domestic mirrors first
                    // and verifies the body arrived complete before returning.
                    fetchModelArchive(http, ModelSource(voice.url, null), tmp, onProgress)
                    diskMutex.withLock {
                        // Checked under the lock: a delete that cancelled us has
                        // either finished (we bail here) or runs strictly after
                        // this whole commit section (and removes its result).
                        ensureActive()
                        val staging = stagingDir(voice.modelDirId)
                        val target = baseDir(voice.modelDirId)
                        staging.deleteRecursively()
                        staging.mkdirs()
                        try {
                            untarFlatten(tmp, staging)
                            check(isComplete(staging, voice.engine)) { "unpack produced incomplete model dir" }
                            writeManifest(staging, voice)
                            unverifiedMarker(voice).delete()
                            File(staging, REVISION_FILE).writeText(voice.archiveRevision.toString())
                            // Swap via .old backup so a failed rename keeps the working voice.
                            publishStaged(staging, target, backupDir(voice.modelDirId))
                        } catch (t: Throwable) {
                            staging.deleteRecursively()
                            throw t
                        }
                    }
                    // Cancelled between commit and return: don't report success —
                    // the serialized delete() removes the dir, state must not flip.
                    ensureActive()
                } finally {
                    tmp.delete()
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

    private fun publishStaged(staging: File, target: File, backup: File) {
        backup.deleteRecursively()
        val hadTarget = target.exists()
        if (hadTarget) {
            check(target.renameTo(backup)) { "failed to move existing model aside" }
        }
        if (!staging.renameTo(target)) {
            if (hadTarget) backup.renameTo(target)
            error("failed to publish staged model")
        }
        backup.deleteRecursively()
    }

    /** Archive has a single top-level folder; flatten it into [target].
     *  Tar Slip guard: [tarEntryFile], shared with GigaAmModelManager. */
    internal fun untarFlatten(archive: File, target: File) {
        val canonicalTarget = target.canonicalFile
        BZip2CompressorInputStream(BufferedInputStream(archive.inputStream())).use { bz ->
            TarArchiveInputStream(bz).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    val rel = entry.name.substringAfter('/')
                    if (isJunkPath(rel)) { entry = tar.nextEntry; continue }
                    val outFile = tarEntryFile(rel, target, canonicalTarget)
                    if (outFile != null) {
                        if (entry.isDirectory) outFile.mkdirs()
                        else { outFile.parentFile?.mkdirs(); outFile.outputStream().use { tar.copyTo(it) } }
                    }
                    entry = tar.nextEntry
                }
            }
        }
    }

    companion object {
        const val DEFAULT_VOICE_ID = TtsVoiceCatalog.DEFAULT_ID
        /** Holds [TtsVoice.archiveRevision] of the unpacked archive (see isOutdated). */
        private const val REVISION_FILE = "archive-revision"
        /** Marker: a tripped load guard once kept files it could not verify. */
        private const val UNVERIFIED_MARKER = ".unverified_kept"

        /** Fixed file set for a Supertonic archive: 4-model flow-matching pipeline,
         *  char-based (no tokens.txt). All 7 files must be present for the model to load. */
        internal val SUPERTONIC_FILES = listOf(
            "duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vector_estimator.int8.onnx",
            "vocoder.int8.onnx", "tts.json", "unicode_indexer.bin", "voice.bin",
        )

        /** VITS_LEXICON (AISHELL-3): the archive phonemizes through lexicon.txt rather than
         *  espeak-ng-data, and its number/date/phone FSTs are what speak digits as words. */
        internal const val LEXICON_FILE = "lexicon.txt"
        internal val LEXICON_FILES = listOf("tokens.txt", LEXICON_FILE)
        internal val RULE_FST_FILES = listOf("phone.fst", "date.fst", "number.fst")

        /** Which files a downloaded archive must contain for [engine] to load it. Supertonic is a
         *  fixed 7-file set with no tokens.txt; VITS_LEXICON (Chinese) phonemizes through lexicon.txt
         *  and only reads "22 度" as 二十二度 with its rule FSTs. */
        internal fun hasVoiceLayout(dir: File, engine: TtsVoiceEngine): Boolean {
            val hasOnnx = dir.listFiles()?.any {
                it.isFile && it.name.endsWith(".onnx") && !it.name.startsWith("._")
            } == true
            return when (engine) {
                TtsVoiceEngine.SUPERTONIC -> SUPERTONIC_FILES.all { File(dir, it).isFile }
                TtsVoiceEngine.VITS_LEXICON -> hasOnnx &&
                    LEXICON_FILES.all { File(dir, it).isFile } &&
                    RULE_FST_FILES.all { File(dir, it).isFile }
            }
        }

        /** macOS tar pollutes archives with AppleDouble (._*) and Finder junk; commons-compress
         *  faithfully extracts them, and a ._*.onnx picked up by onnxFile() crashes sherpa-onnx
         *  (field defect: the Artem voice went silent, 2026-07-08). */
        internal fun isJunkPath(path: String): Boolean =
            path.split('/').any { it.startsWith("._") || it == ".DS_Store" || it == "__MACOSX" }
    }
}
