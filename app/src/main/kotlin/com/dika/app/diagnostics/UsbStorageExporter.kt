package com.dika.app.diagnostics

import java.io.File

/**
 * Best-effort copy of a finished diagnostic log onto a removable USB volume — the flash drive the
 * driver carries to the head unit and then plugs into a PC to send the file to support.
 *
 * The app writes shared and removable volumes with the plain [File] API: Android 10 keeps legacy
 * storage from the manifest, Android 11+ holds All files access (MANAGE_EXTERNAL_STORAGE).
 * A removable volume shows up at `/storage/<serial>` and MAY be writable through the same API,
 * depending on how the firmware mounts it — which is exactly what this class reports instead of
 * guessing. No MediaStore and no SAF: the SAF open-document path throws SecurityException on some
 * DiLink builds (#223), so every access here is the direct File API the rest of Settings uses.
 *
 * [storageRoot] is a seam so the volume scan and copy are testable on the JVM against a temp tree.
 */
class UsbStorageExporter(
    private val storageRoot: File = DEFAULT_ROOT,
) {
    enum class Status { NoLog, NoVolume, NotWritable, CopyFailed, Copied }

    /**
     * [paths] holds one absolute destination per volume that received the copy on [Status.Copied];
     * [volumeNames] lists the mounted volumes that were seen, regardless of writability, so the
     * caller can tell "no drive at all" apart from "a drive we were not allowed to write".
     */
    data class Result(
        val status: Status,
        val paths: List<String> = emptyList(),
        val volumeNames: List<String> = emptyList(),
        val detail: String? = null,
    )

    /** Mounted removable volumes: child directories of [storageRoot] that are not the primary. */
    fun candidateVolumes(): List<File> =
        (runCatching { storageRoot.listFiles()?.toList() }.getOrNull() ?: emptyList())
            .filter { it.isDirectory }
            .filterNot { it.name in NON_REMOVABLE }
            .sortedBy { it.name }

    /**
     * Copies [source] to every writable volume, preferring the volume's own `Download` folder and
     * falling back to the volume root. Returns [Status.NoLog] when there is nothing recorded to copy.
     */
    fun export(source: File?): Result {
        if (source == null || !source.isFile || source.length() <= 0L) {
            return Result(Status.NoLog)
        }
        val volumes = candidateVolumes()
        if (volumes.isEmpty()) {
            return Result(Status.NoVolume)
        }
        val paths = mutableListOf<String>()
        var anyWritableTarget = false
        var lastError: String? = null
        for (volume in volumes) {
            val target = resolveTarget(volume) ?: continue
            anyWritableTarget = true
            val error = copyToVolume(source, target)
            if (error == null) paths += File(target, source.name).absolutePath else lastError = error
        }
        return exportResult(volumes, paths, anyWritableTarget, lastError)
    }

    /** Copies [source] into [target] and returns null on a verified copy, else a short failure label. */
    private fun copyToVolume(source: File, target: File): String? {
        val dest = File(target, source.name)
        val outcome = runCatching { source.copyTo(dest, overwrite = true) }
        if (outcome.isSuccess && dest.isFile && dest.length() == source.length()) return null
        return outcome.exceptionOrNull()?.javaClass?.simpleName ?: "incomplete write to $dest"
    }

    private fun exportResult(
        volumes: List<File>,
        paths: List<String>,
        anyWritableTarget: Boolean,
        lastError: String?,
    ): Result {
        val names = volumes.map { it.name }
        return when {
            paths.isNotEmpty() -> Result(Status.Copied, paths = paths, volumeNames = names)
            anyWritableTarget -> Result(Status.CopyFailed, volumeNames = names, detail = lastError)
            else -> Result(Status.NotWritable, volumeNames = names)
        }
    }

    /**
     * A writable directory on [volume] to drop the log into: its existing `Download` folder when that
     * is writable, otherwise the volume root. A folder is never created on the driver's drive behind
     * their back — if there is no usable `Download`, the file lands where they will look for it first.
     * Null when neither is writable (a read-only mount).
     */
    private fun resolveTarget(volume: File): File? {
        val download = File(volume, "Download")
        if (download.isDirectory && download.canWrite()) return download
        return if (volume.canWrite()) volume else null
    }

    companion object {
        private val DEFAULT_ROOT = File("/storage")
        // The primary emulated volume and the FUSE aliases, never removable-media destinations.
        private val NON_REMOVABLE = setOf("emulated", "self", "authenticated")
    }
}
