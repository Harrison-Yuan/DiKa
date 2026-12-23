package com.dika.voice.tts.pack

import com.dika.voice.core.VoiceGender
import com.dika.voice.tts.VoicePack
import java.io.File

/**
 * 一种外部语音包格式的识别与转换（原生 voice.json、MultiTTS zip…）。
 * [rootDir] 是已解包的语音包根目录。
 */
interface PackFormatAdapter {
    val formatId: String

    fun matches(rootDir: File): Boolean

    fun read(rootDir: File): PackImportResult
}

/** 适配器转换出的一个可导入音色。 */
data class ImportedVoicePack(
    val pack: VoicePack,
    /** 模型与前端文件所在目录；导入时复制到 filesDir/tts/<modelDirId>。 */
    val sourceDir: File,
)

/**
 * 厂商私有引擎音色（MultiTTS 的 vcstts 等）：模型是私有格式，不走 sherpa-onnx 的
 * [VoicePack]/[com.dika.voice.tts.TtsModelFamily] 链路，而由对应的 native SDK 适配器合成。
 */
data class VendorVoicePack(
    val id: String,
    val engine: String,
    val code: String,
    val displayName: String,
    val gender: VoiceGender,
    val sampleRate: Int,
    val locale: String? = null,
    val desc: String? = null,
    val avatar: String? = null,
    /** 已解包的语音包根目录（含 config.yaml / engines.yaml 与引擎资源目录）。 */
    val packDir: File,
    /** 引擎资源目录，例如 `<packDir>/vcstts`。 */
    val engineDir: File,
)

/** 包内存在但当前内核无法导入的条目（例如尚未接入的 MultiTTS 厂商引擎）。 */
data class UnsupportedPackEntry(
    val engine: String,
    val displayName: String,
    val voiceCount: Int,
    val reason: String,
)

data class PackImportResult(
    val formatId: String,
    val packs: List<ImportedVoicePack>,
    val vendorPacks: List<VendorVoicePack> = emptyList(),
    val unsupported: List<UnsupportedPackEntry> = emptyList(),
    val warnings: List<String> = emptyList(),
)
