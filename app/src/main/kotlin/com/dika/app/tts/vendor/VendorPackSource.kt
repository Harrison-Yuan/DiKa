package com.dika.app.tts.vendor

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * 读取用户在车机上选中的语音包文件。
 *
 * DiLink 自带的文件选择器会把一个没有授予本应用的 URI 交回来（车机日志
 * RAGJ76 2026-12-23 22:21：`Permission_Denial:_opening_provider_com.android.externalstorage`），
 * 因此按四条路依次尝试：内容流 → 文件描述符 → document id 还原出的真实路径 → MediaStore 的
 * `_data` 列。四条都不通时，异常里带上每一路的失败原因，日志能直接看出是哪一条被拒。
 */
private const val TAG = "VendorVoiceManager"
private const val ANDROID_DATA_COLUMN = "_data"

/** A removable volume's document id is `<4 hex>-<4 hex>:<path>` (`primary:` is the internal one). */
private val VOLUME_DOC_ID = Regex("^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}:.+$")
private const val EMULATED_STORAGE = "/storage/emulated/0"

/**
 * The file an ExternalStorageProvider document id names, or null when the id is from another
 * authority. Pure so the picker's URI shapes are testable without Android's stubbed `Uri`.
 */
internal fun externalDocumentFile(docId: String?): File? {
    val split = docId?.let {
        when {
            it.startsWith("primary:") -> EMULATED_STORAGE to it.removePrefix("primary:")
            VOLUME_DOC_ID.matches(it) -> "/storage/${it.substringBefore(':')}" to it.substringAfter(':')
            else -> null
        }
    } ?: return null
    val (volume, path) = split
    return path.takeIf { it.isNotBlank() }?.let { File(volume, it) }
}

@Suppress("TooGenericExceptionCaught", "SwallowedException") // every route is tried, causes aggregated
fun openPickedFile(context: Context, uri: Uri): InputStream {
    val resolver = context.contentResolver
    val failures = mutableListOf<String>()
    try {
        resolver.openInputStream(uri)?.let {
            Log.i(TAG, "openInputStream ok: scheme=${uri.scheme}")
            return it
        }
        failures += "openInputStream null"
    } catch (e: Exception) {
        failures += "openInputStream ${e.javaClass.simpleName}: ${e.message}"
    }
    try {
        resolver.openFileDescriptor(uri, "r")?.let { pfd ->
            Log.i(TAG, "openFileDescriptor ok: scheme=${uri.scheme}")
            return ParcelFileDescriptor.AutoCloseInputStream(pfd)
        }
        failures += "openFileDescriptor null"
    } catch (e: Exception) {
        failures += "openFileDescriptor ${e.javaClass.simpleName}: ${e.message}"
    }
    pickedFile(context, uri)?.let { file ->
        Log.i(TAG, "direct file path ok: ${file.absolutePath}")
        return file.inputStream()
    }
    throw IOException("无法读取所选文件（${failures.joinToString("; ")}；路径未解析）")
}

/**
 * Real path behind a picked URI: `file://` directly, an ExternalStorageProvider document through
 * its `primary:` / `<volume>:` id, and anything else (a MediaStore row, an OEM provider) through
 * the `_data` column, which on Android 10 with all-files access is readable even when the provider
 * denied the stream itself.
 */
fun pickedFile(context: Context, uri: Uri): File? {
    if (uri.scheme == "file") return uri.path?.let(::File)
    if (uri.scheme != "content") return null
    val docId = uri.path?.substringAfter("/document/", "")?.takeIf { it.isNotEmpty() }?.let(Uri::decode)
    return externalDocumentFile(docId) ?: dataColumn(context, uri)?.let(::File)?.takeIf { it.isFile }
}

@Suppress("TooGenericExceptionCaught", "SwallowedException") // best-effort path probe
private fun dataColumn(context: Context, uri: Uri): String? = try {
    context.contentResolver.query(uri, arrayOf(ANDROID_DATA_COLUMN), null, null, null)?.use { c ->
        val index = c.getColumnIndex(ANDROID_DATA_COLUMN)
        if (index >= 0 && c.moveToFirst()) c.getString(index) else null
    }
} catch (_: Exception) {
    null
}
