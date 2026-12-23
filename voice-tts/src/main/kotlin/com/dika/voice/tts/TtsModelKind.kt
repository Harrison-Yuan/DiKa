package com.dika.voice.tts

import java.io.File

/**
 * Offline TTS model family. A [TtsVoice] carries its kind; archive validation, integrity
 * manifests and engine config all follow from it. Adding a new family (Matcha, Kokoro, ...)
 * means adding a value here, a branch in [SherpaTtsEngine]'s model config, and catalog entries —
 * download, selection, persistence and settings UI stay untouched.
 */
enum class TtsModelKind {
    /**
     * VITS with its own character-to-phoneme `lexicon.txt` and the number/date/phone rule FSTs.
     * Used by the multi-speaker AISHELL-3 archive and the Piper zh_CN voices.
     */
    VITS_LEXICON;

    /** Files besides the single `.onnx` model that a complete on-disk archive must contain. */
    fun requiredFiles(): List<String> = when (this) {
        VITS_LEXICON -> listOf(TOKENS_FILE, LEXICON_FILE, "phone.fst", "date.fst", "number.fst")
    }

    /** Rule FSTs in a fixed order; callers pass only the ones really on disk to sherpa-onnx. */
    fun ruleFstFiles(): List<String> = requiredFiles().filter { it.endsWith(".fst") }

    /** Lexicon file for the frontend, or null when this family needs none. */
    fun lexiconFile(): String? = when (this) {
        VITS_LEXICON -> LEXICON_FILE
    }

    /** True when [dir] holds a loadable archive of this kind. */
    fun hasLayout(dir: File): Boolean {
        val hasOnnx = dir.listFiles()?.any {
            it.isFile && it.name.endsWith(".onnx") && !it.name.startsWith("._")
        } == true
        return hasOnnx && requiredFiles().all { File(dir, it).isFile }
    }

    companion object {
        const val TOKENS_FILE = "tokens.txt"
        const val LEXICON_FILE = "lexicon.txt"
        const val DICT_DIR = "dict"
    }
}
