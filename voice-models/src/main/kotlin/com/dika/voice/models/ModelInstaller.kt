package com.dika.voice.models

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * 离线模型安装的公共实现：下载、解压、原子发布、manifest 与完整性校验。
 * ASR/TTS 的领域模型管理器只负责各自的目录布局与专属文件，不再重复这些磁盘逻辑。
 */
class ModelInstaller(
    private val http: OkHttpClient,
    private val cacheDir: File,
) {
    fun tempFile(name: String): File = File(cacheDir, name)

    fun sha256(file: File): String = ModelManifest.sha256(file)

    fun writeManifest(target: File, hashes: Map<String, String>) = ModelManifest.write(target, hashes)

    fun readManifest(file: File): Map<String, String> = ModelManifest.read(file)

    /**
     * Records the SHA-256 of [files] and their [FileStamp] side by side, so a later start can ask the
     * cheap question first. One entry point on purpose: two files written together cannot drift into
     * describing different bytes, which is the only way a stamp match can be trusted.
     */
    fun writeVerified(manifest: File, files: Map<String, File>) {
        writeManifest(manifest, files.mapValues { (_, file) -> sha256(file) })
        // A stamp that could not be written costs one hashed start; it must never fail the install.
        runCatching { ModelStamp.write(ModelStamp.fileFor(manifest), ModelStamp.of(files)) }
    }

    /**
     * Has anything happened to [files] since [manifest] recorded their hashes? Reads only stat() and a
     * few hundred bytes, which is the whole point: the start-up path uses this to decide whether the
     * 75-160 MB of SHA-256 behind [verifyFiles] has anything left to prove.
     *
     * [StampVerdict.UNKNOWN] (no manifest, an install predating stamps) says "go and read the hashes",
     * and [stampVerdict] never claims integrity — [verifyFiles] remains the only authority for that.
     */
    fun stampVerdict(manifest: File, files: Map<String, File>): StampVerdict = ModelStamp.verdict(
        recorded = ModelStamp.read(ModelStamp.fileFor(manifest)),
        current = ModelStamp.of(files),
        hashesKnown = readManifest(manifest).keys.containsAll(files.keys),
    )

    suspend fun download(source: ModelSource, dest: File, onProgress: (Int) -> Unit) {
        fetchModelArchive(http, source, dest, onProgress)
    }

    /**
     * Unpacks a bzip2 tar archive whose entries live under one top-level directory, flattening that
     * directory into [target]. Tar-slip entries and macOS junk are skipped; fsyncs each file before
     * publishing so a power cut cannot leave a "complete" model with garbage blocks.
     */
    suspend fun untarFlatten(archive: File, target: File, onProgress: (Int) -> Unit = {}) {
        val canonicalTarget = target.canonicalFile
        val totalBytes = archive.length().coerceAtLeast(1L)
        var lastPct = -1
        val counting = CountingInputStream(archive.inputStream()) { consumed ->
            val pct = ((consumed * 100) / totalBytes).toInt().coerceIn(0, 100)
            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
        }
        BZip2CompressorInputStream(BufferedInputStream(counting)).use { bz ->
            TarArchiveInputStream(bz).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    coroutineContext.ensureActive()
                    extractEntry(tar, entry.name, entry.isDirectory, target, canonicalTarget)
                    entry = tar.nextEntry
                }
            }
        }
        onProgress(100)
    }

    /** Atomically publishes [staging] as [target], keeping the previous target in [backup] until done. */
    fun publishStaged(staging: File, target: File, backup: File) {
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

    /** Compares [files] against the hashes recorded when they were known good. */
    fun verifyFiles(files: Map<String, File>, expected: Map<String, String>): ModelIntegrity {
        if (files.isEmpty()) return ModelIntegrity.CORRUPT
        var unknown = false
        for ((key, file) in files) {
            if (!file.isFile || file.length() == 0L) return ModelIntegrity.CORRUPT
            val want = expected[key]
            if (want == null) {
                unknown = true
                continue
            }
            if (sha256(file) != want) return ModelIntegrity.CORRUPT
        }
        return if (unknown) ModelIntegrity.UNVERIFIED else ModelIntegrity.INTACT
    }

    private suspend fun extractEntry(
        tar: TarArchiveInputStream,
        name: String,
        isDirectory: Boolean,
        target: File,
        canonicalTarget: File,
    ) {
        val rel = name.substringAfter('/')
        if (isJunkPath(rel)) return
        val outFile = tarEntryFile(rel, target, canonicalTarget) ?: return
        if (isDirectory) outFile.mkdirs() else copyEntry(tar, outFile)
    }

    private suspend fun copyEntry(tar: TarArchiveInputStream, outFile: File) {
        outFile.parentFile?.mkdirs()
        outFile.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val n = tar.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.fd.sync()
        }
    }

    companion object {
        /** macOS tar pollutes archives with AppleDouble (._*) and Finder junk. */
        fun isJunkPath(path: String): Boolean =
            path.split('/').any { it.startsWith("._") || it == ".DS_Store" || it == "__MACOSX" }

        /** Where a tar entry lands: [rel] is the entry name with its top-level folder stripped. */
        fun tarEntryFile(rel: String, target: File, canonicalTarget: File): File? {
            if (rel.isBlank()) return null
            val outFile = File(target, rel)
            val canonicalOut = outFile.canonicalFile
            if (canonicalOut.path != canonicalTarget.path &&
                !canonicalOut.path.startsWith(canonicalTarget.path + File.separator)
            ) return null
            return outFile
        }
    }
}

private class CountingInputStream(
    private val delegate: InputStream,
    private val onCount: (Long) -> Unit,
) : InputStream() {
    private var count = 0L

    override fun read(): Int = delegate.read().also { if (it >= 0) bump(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int =
        delegate.read(b, off, len).also { if (it > 0) bump(it.toLong()) }

    override fun available(): Int = delegate.available()

    override fun close() = delegate.close()

    private fun bump(n: Long) {
        count += n
        onCount(count)
    }
}
