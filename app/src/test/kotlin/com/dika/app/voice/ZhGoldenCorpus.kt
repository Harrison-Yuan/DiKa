package com.dika.app.voice

import com.dika.voice.core.VoiceLanguage
import com.dika.voice.nlu.NluParser
import com.dika.voice.nlu.VoiceLangPack
import com.dika.voice.nlu.VoiceNormalizer
/**
 * The Simplified Chinese golden corpus (test resource voice/zh_commands_golden.tsv): natural Mandarin
 * driver utterances in the form the on-board recognizer writes them, paired with the same command
 * vocabulary as [RuGoldenCorpus]. SenseVoice returns inverse-normalized text (Arabic digits, CJK
 * punctuation), Paraformer returns Mandarin number words, so both spellings are pinned here. Pure.
 */
object ZhGoldenCorpus {

    fun load(): List<RuGoldenCorpus.Row> {
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream("voice/zh_commands_golden.tsv"))
        return RuGoldenCorpus.parse(stream.bufferedReader(Charsets.UTF_8).readText())
    }

    fun actual(row: RuGoldenCorpus.Row): String =
        RuGoldenCorpus.render(NluParser.parse(row.utterance, VoiceLanguage.ZH))

    // Copied from the Chinese filler specification, never referenced from production, so a change
    // there cannot silently blind this oracle.
    private val SINGLE_FILLERS = setOf(
        "请", "谢", "您", "你", "我", "帮", "让", "给", "把", "将", "要", "想", "可", "以", "不",
        "现", "在", "就", "都", "是", "好", "啦", "吧", "呢", "嘛", "啊", "呀", "哦", "嗯", "哈",
        "的", "了", "吗",
    )
    private val FILLER_SEQUENCES = listOf(
        listOf("能", "不", "能"),
        listOf("能", "不"),
        listOf("不", "能"),
        listOf("麻", "烦"),
        listOf("马", "上"),
        listOf("一", "下"),
        listOf("一", "会", "儿"),
    )

    internal fun dropOracleFillers(tokens: List<String>): List<String> {
        val out = ArrayList<String>(tokens.size)
        var i = 0
        while (i < tokens.size) {
            val seq = FILLER_SEQUENCES.firstOrNull { candidate ->
                i + candidate.size <= tokens.size &&
                    candidate.indices.all { offset -> tokens[i + offset] == candidate[offset] }
            }
            if (seq != null) {
                i += seq.size
                continue
            }
            if (tokens[i] !in SINGLE_FILLERS) {
                out.add(tokens[i])
            }
            i++
        }
        return out
    }

    /** The share the utterance itself names -- 一半, 全部/完全/彻底, 一点/一些/稍微/通风/开条缝, or the
     *  number it says (百分之五十 and 50 both mean fifty) -- the smallest when it names several. */
    fun spokenShare(utterance: String): Int? {
        val w = VoiceLangPack.ZH.digits(dropOracleFillers(VoiceLangPack.ZH.tokens(utterance)))
        return w.indices.mapNotNull { shareAt(w, it) }.minOrNull()
    }

    /** The share the token at [i] names, with its neighbours: 一半 and 一点 are read as pairs, so the
     *  digit one never counts as a one-percent share in front of them. */
    private fun shareAt(w: List<String>, i: Int): Int? {
        val t = w[i]
        val next = w.getOrNull(i + 1)
        if (t == "1") return oneShare(next)
        VoiceNormalizer.number(t)?.let { return it.takeIf { n -> n in 0..100 } }
        return wordShare(t, next, w.getOrNull(i - 1))
    }

    /** 一半 is a half and 一点 / 一些 a crack; alone, the digit one is one percent. */
    private fun oneShare(next: String?): Int? = when (next) {
        "半" -> 50
        "点", "些" -> 10
        else -> 1
    }

    private val HUNDRED_WORDS = setOf("全", "完", "彻")
    private val CRACK_WORDS = setOf("缝", "透", "稍")
    private val AC_WORDS = setOf("空", "调")

    /** The share a Chinese word names: 半, 全部 / 完全 / 彻底, 开条缝 / 透气 / 稍微, 通风. */
    private fun wordShare(t: String, next: String?, prev: String?): Int? = when {
        t == "半" -> 50
        t in HUNDRED_WORDS -> 100
        t in CRACK_WORDS -> 10
        t == "通" && next == "风" && prev !in AC_WORDS -> 10
        else -> null
    }

    /** True when [actual] opens some aperture wider than the share [utterance] names. */
    fun opensWiderThanSpoken(utterance: String, actual: String): Boolean {
        val limit = spokenShare(utterance) ?: return false
        return RuGoldenCorpus.apertures(actual).values.any { it > limit }
    }
}
