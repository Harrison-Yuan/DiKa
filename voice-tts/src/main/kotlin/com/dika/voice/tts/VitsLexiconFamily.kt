package com.dika.voice.tts

import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File

/**
 * VITS + 自带 lexicon.txt 前端（AISHELL-3 归档）：按自己的词典而不是 espeak-ng-data 发音，
 * 并用 number/date/phone 规则 FST 把数字读成中文。
 */
class VitsLexiconFamily : TtsModelFamily {
    override val kind: TtsModelKind = TtsModelKind.VITS_LEXICON

    override fun requiredFiles(pack: VoicePack): List<String> {
        val frontend = pack.frontend
        val tokens = frontend.tokens ?: TtsModelKind.TOKENS_FILE
        val lexicon = frontend.lexicon ?: TtsModelKind.LEXICON_FILE
        val fsts = frontend.fsts ?: DEFAULT_FSTS
        return listOf(tokens, lexicon) + fsts
    }

    override fun lexiconFile(pack: VoicePack): String =
        pack.frontend.lexicon ?: TtsModelKind.LEXICON_FILE

    override fun dictDir(pack: VoicePack): String =
        pack.frontend.dictDir ?: TtsModelKind.DICT_DIR

    override fun buildModelConfig(
        pack: VoicePack,
        dir: File,
        onnx: File,
        liveliness: Int,
    ): OfflineTtsModelConfig {
        val tokens = File(dir, pack.frontend.tokens ?: TtsModelKind.TOKENS_FILE).absolutePath
        val dict = dictDir(pack)
        return OfflineTtsModelConfig(
            vits = OfflineTtsVitsModelConfig(
                model = onnx.absolutePath,
                lexicon = File(dir, lexiconFile(pack)).absolutePath,
                tokens = tokens,
                // No espeak-ng-data: VITS_LEXICON archives phonemize through their own lexicon.txt,
                // and pointing sherpa-onnx at a directory it does not ship is an error.
                dataDir = "",
                // jieba's word dictionary, when the archive ships one: without it the frontend has no
                // segmentation, so no tone sandhi and no pause placement — a sentence read as separate
                // characters, which is what "发音不标准、囫囵" sounds like from the driver's seat.
                dictDir = File(dir, dict).takeIf { it.isDirectory }?.absolutePath ?: "",
                noiseScale = TtsTuning.noiseScale(liveliness),
                noiseScaleW = TtsTuning.noiseScaleW(liveliness),
            ),
            numThreads = 2,
            // NEVER "nnapi" — crashes on non-standard firmwares (sherpa-onnx#3611)
            provider = "cpu",
        )
    }

    private companion object {
        val DEFAULT_FSTS = listOf("phone.fst", "date.fst", "number.fst")
    }
}
