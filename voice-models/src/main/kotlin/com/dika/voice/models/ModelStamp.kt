package com.dika.voice.models

import java.io.File
import java.io.FileOutputStream

/** A model file's cheap identity: [size] and [mtimeMs] as they were when its hash was recorded. */
data class FileStamp(val size: Long, val mtimeMs: Long)

/** What comparing a recorded stamp with the disk says about a set of model files. */
enum class StampVerdict {
    /** Every file still carries the stamp it had when its SHA-256 was written: the bytes are the
     *  ones the manifest describes, so re-hashing them proves nothing new. */
    MATCHING,

    /** A file appeared, disappeared or changed size or timestamp: the reference hashes have to be
     *  read against the disk again before anything is loaded. */
    CHANGED,

    /** Nothing usable is recorded — an install that predates stamps, or no manifest at all. The
     *  caller knows nothing and falls back to the full check. */
    UNKNOWN,
}

/**
 * The `(size, mtime)` sidecar of a [ModelManifest], written beside it and published, replaced and
 * deleted with it.
 *
 * It exists for one reason: the start-up path used to read every SHA-256 (75-160 MB of weights from a
 * head unit's eMMC) purely to decide whether it may warm the recognizer, and on the Song Pro that
 * turned the driver's first voice key press into a 4-6 second wait (`warm-wait ms=3939...6298` in the
 * 2026-12-23 field log) — 40 times the cost of the recognition itself. A file nobody has touched since
 * its hash was recorded does not need re-reading; a file whose size or timestamp moved does.
 *
 * This is a staleness check, not a trust check. The hash remains the authority wherever integrity is
 * actually in question — a tripped load guard, an unpacked archive, a recovery run — and those paths
 * are untouched.
 *
 * Pure JVM: [verdict] is the whole decision and is tested without a filesystem.
 */
object ModelStamp {

    /** The stamp file belonging to a manifest: `sha256.txt` and `silero_vad.onnx.sha256` each get one. */
    fun fileFor(manifest: File): File = File(manifest.parentFile, manifest.name + ".stamp")

    /** name -> stamp for the files that exist and can be stat'd; anything else is simply not listed,
     *  which makes [verdict] answer CHANGED rather than pretending a missing file is the recorded one. */
    fun of(files: Map<String, File>): Map<String, FileStamp> = files.mapNotNull { (name, file) ->
        runCatching {
            if (file.isFile) name to FileStamp(file.length(), file.lastModified()) else null
        }.getOrNull()
    }.toMap()

    /** `<name> <size> <mtime>` per line; a torn or foreign file reads as nothing recorded. */
    fun read(file: File): Map<String, FileStamp> = runCatching {
        file.takeIf(File::isFile)?.readLines().orEmpty().mapNotNull { line ->
            val parts = line.trim().split(' ')
            if (parts.size != 3) return@mapNotNull null
            val size = parts[1].toLongOrNull() ?: return@mapNotNull null
            val mtime = parts[2].toLongOrNull() ?: return@mapNotNull null
            parts[0] to FileStamp(size, mtime)
        }.toMap()
    }.getOrDefault(emptyMap())

    /** Written beside, fsynced, then renamed — the same power-cut shape as [ModelManifest.write], so a
     *  crash leaves either no stamp (falling back to the hash check) or a whole one. */
    fun write(target: File, stamps: Map<String, FileStamp>) {
        if (stamps.isEmpty()) return
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(stamps.entries.joinToString("") { "${it.key} ${it.value.size} ${it.value.mtimeMs}\n" }.toByteArray())
            out.fd.sync()
        }
        check(tmp.renameTo(target)) { "failed to publish ${target.name}" }
    }

    /**
     * The decision [write] and [read] exist for. [hashesKnown] is whether a SHA-256 reference for these
     * files was found at all: without one, a matching stamp proves nothing, because there is nothing for
     * it to match back to.
     */
    fun verdict(
        recorded: Map<String, FileStamp>,
        current: Map<String, FileStamp>,
        hashesKnown: Boolean,
    ): StampVerdict = when {
        !hashesKnown || recorded.isEmpty() -> StampVerdict.UNKNOWN
        recorded.keys != current.keys -> StampVerdict.CHANGED
        recorded.any { current[it.key] != it.value } -> StampVerdict.CHANGED
        else -> StampVerdict.MATCHING
    }
}
