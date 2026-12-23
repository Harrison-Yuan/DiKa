package com.dika.voice.tts.pack

import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/** 语音包 zip 的安全解包：拒绝路径逃逸，保留目录结构。 */
object PackArchive {
    fun extractZip(zip: File, targetDir: File) {
        zip.inputStream().buffered().use { input -> extractZip(input, targetDir) }
    }

    fun extractZip(input: InputStream, targetDir: File) {
        val root = targetDir.canonicalFile
        root.mkdirs()
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (name.isBlank()) continue
                val out = File(root, name).canonicalFile
                val inside = out == root || out.path.startsWith(root.path + File.separator)
                if (!inside) continue
                if (entry.isDirectory || name.endsWith("/")) {
                    out.mkdirs()
                    continue
                }
                out.parentFile?.mkdirs()
                out.outputStream().buffered().use { output -> zip.copyTo(output) }
            }
        }
    }
}
