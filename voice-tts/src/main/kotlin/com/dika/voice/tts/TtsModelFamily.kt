package com.dika.voice.tts

import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File

/**
 * 一个离线 TTS 模型族（VITS+lexicon、Matcha、Kokoro、Piper…）。
 * 负责该族的文件布局、完整性校验与 sherpa-onnx 配置构造；引擎、模型管理与 UI 只认识
 * [VoicePack] + 本接口，因此新增模型族无需改动它们。
 */
interface TtsModelFamily {
    val kind: TtsModelKind

    /** 除 `.onnx` 模型外，一个完整归档必须包含的文件（相对模型目录）。 */
    fun requiredFiles(pack: VoicePack): List<String>

    /** 规则 FST 文件（固定顺序）；未装在盘上的由 [ruleFsts] 过滤。 */
    fun ruleFstFiles(pack: VoicePack): List<String> =
        requiredFiles(pack).filter { it.endsWith(".fst") }

    /** 前端使用的词典文件，或 null 表示该族不需要。 */
    fun lexiconFile(pack: VoicePack): String? = null

    /** jieba 分词词典目录名，或 null 表示无。 */
    fun dictDir(pack: VoicePack): String? = null

    /** espeak-ng-data / voices.bin 等数据目录名，或 null 表示无。 */
    fun dataDir(pack: VoicePack): String? = null

    /** 目录中的 `.onnx` 模型文件；pack 显式指定时优先（需存在）。 */
    fun onnxFile(dir: File, pack: VoicePack): File? {
        val configured = pack.frontend.model
        if (!configured.isNullOrBlank()) return File(dir, configured).takeIf { it.isFile }
        return dir.listFiles()?.firstOrNull {
            it.isFile && it.name.endsWith(".onnx") && !it.name.startsWith("._")
        }
    }

    /** 参与完整性清单的全部文件。 */
    fun modelFiles(dir: File, pack: VoicePack): List<File> =
        listOfNotNull(onnxFile(dir, pack)) + requiredFiles(pack).map { File(dir, it) }

    /** [dir] 是否构成一个可加载的该族归档。 */
    fun hasLayout(dir: File, pack: VoicePack): Boolean {
        val onnx = onnxFile(dir, pack) ?: return false
        return onnx.isFile && requiredFiles(pack).all { File(dir, it).isFile }
    }

    /** 完整 sherpa-onnx 配置（模型 + 规则 FST）。 */
    fun buildConfig(pack: VoicePack, dir: File, onnx: File, liveliness: Int): OfflineTtsConfig =
        OfflineTtsConfig(
            model = buildModelConfig(pack, dir, onnx, liveliness),
            ruleFsts = ruleFsts(pack, dir),
        )

    fun buildModelConfig(pack: VoicePack, dir: File, onnx: File, liveliness: Int): OfflineTtsModelConfig

    /**
     * 只把真实存在于盘上的 FST 传给 sherpa：缺失的 FST 不是警告而是失败的前端，其 C++ 代码会
     * `exit(-1)` 直接结束进程（见 [SherpaTtsEngine.createTts]）。
     */
    fun ruleFsts(pack: VoicePack, dir: File): String =
        ruleFstFiles(pack).map { File(dir, it) }.filter { it.isFile }
            .joinToString(",") { it.absolutePath }
}
