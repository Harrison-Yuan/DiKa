package com.dika.voice.tts

/**
 * 离线 TTS 模型族标识。具体行为（必需文件、前端布局、sherpa-onnx 配置）由
 * [TtsModelFamily] 实现并通过 [TtsFamilyRegistry] 注册；新增模型族只需新增一个标识并
 * 注册对应 family，引擎、目录、持久化与 UI 都不用改。
 */
@JvmInline
value class TtsModelKind(val id: String) {
    override fun toString(): String = id

    companion object {
        val VITS_LEXICON = TtsModelKind("vits_lexicon")
        val MATCHA = TtsModelKind("matcha")
        val KOKORO = TtsModelKind("kokoro")
        val PIPER = TtsModelKind("piper")

        const val TOKENS_FILE = "tokens.txt"
        const val LEXICON_FILE = "lexicon.txt"
        const val DICT_DIR = "dict"
    }
}
