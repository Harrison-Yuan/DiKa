package com.dika.app.voice

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * SHA-256 manifest shared by every downloaded offline model (ASR recognizer/VAD and offline TTS).
 *
 * Written beside the model files (and inside the staging dir before the atomic publish) when the
 * files are known good. A tripped [AsrLoadGuard] is then only evidence of a killed process, not
 * of a corrupt archive: [AsrGuardRecovery] can compare the files and keep an intact model instead
 * of deleting it and making the driver download it again (field defect: DiLink killed the process
 * during start-up loads and every second trip wiped the model).
 */
internal object ModelManifest {
    const val FILE_NAME = "sha256.txt"

    /** Hex SHA-256 of [file], streamed. */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun read(file: File): Map<String, String> =
        runCatching {
            file.takeIf(File::isFile)?.readLines().orEmpty()
                .mapNotNull { line -> line.trim().split(' ').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
                .toMap()
        }.getOrDefault(emptyMap())

    /** Written beside, fsynced, then renamed: a power cut leaves either no manifest or a whole one. */
    fun write(target: File, hashes: Map<String, String>) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(hashes.entries.joinToString("") { "${it.key} ${it.value}\n" }.toByteArray())
            out.fd.sync()
        }
        check(tmp.renameTo(target)) { "failed to publish ${target.name}" }
    }
}
