package com.dika.voice.input

/**
 * A phrase the always-on keyword spotter listens for.
 *
 * The shipped model (`sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20`) is `phone+ppinyin` based: its
 * keywords file takes the phrase as written (`嗨迪卡 @嗨迪卡`), because the archive carries its own
 * text frontend (`en.phone` plus a pinyin dictionary). That is why a driver can type any Chinese
 * phrase and we need no pinyin lexicon of our own — the older `wenetspeech` KWS model would have
 * required spelling every syllable as initial + tone-marked final (`x iǎo d í`), which is what
 * [tokens] is there for if we ever switch back.
 *
 * The line format is sherpa-onnx's: tokens, then optional ` :score` and ` #threshold`, then
 * ` @display`. No spaces between `:`/`#` and the number.
 */
data class WakeWord(
    val id: String,
    val display: String,
    val tokens: List<String> = emptyList(),
    val score: Float? = null,
    val threshold: Float? = null,
) {
    /** One line of the keywords file, e.g. `你好迪卡 :2.0 #0.35 @你好迪卡`. */
    fun keywordLine(): String = buildString {
        append(tokens.ifEmpty { listOf(display) }.joinToString(" "))
        if (score != null) append(" :").append(score)
        if (threshold != null) append(" #").append(threshold)
        append(" @").append(display)
    }
}

/** The wake phrases this build offers, and the keywords-file format the spotter reads. */
object WakeWords {

    /** «嗨迪卡» — the default: it shares no syllable with the stock «小迪», so a car where the
     *  takeover did not land cannot wake two assistants with one call. */
    val HI_DIKA = WakeWord("hi-dika", "嗨迪卡", score = DEFAULT_SCORE, threshold = DEFAULT_THRESHOLD)

    /** «你好迪卡», the longer variant: more syllables, so measurably fewer false wakes. */
    val NI_HAO_DIKA = WakeWord("ni-hao-dika", "你好迪卡", score = DEFAULT_SCORE, threshold = DEFAULT_THRESHOLD)

    /** «小迪», what the driver already says. Only safe while the stock assistant really is off. */
    val XIAO_DI = WakeWord("xiao-di", "小迪", score = DEFAULT_SCORE, threshold = DEFAULT_THRESHOLD)

    val ALL: List<WakeWord> = listOf(HI_DIKA, NI_HAO_DIKA, XIAO_DI)

    val DEFAULT: WakeWord = HI_DIKA

    /** Per-phrase boost over the rest of the lattice, and the score a hit must reach. */
    const val DEFAULT_SCORE = 2.0f
    const val DEFAULT_THRESHOLD = 0.35f

    fun byId(id: String?): WakeWord = ALL.firstOrNull { it.id == id } ?: DEFAULT

    /**
     * The keywords file for [word] alone. Listing every candidate would let one utterance wake the
     * agent under any of them and multiplies the false-wake surface, so the file holds exactly the
     * phrase the driver chose.
     */
    fun keywordsFile(word: WakeWord): String = word.keywordLine() + "\n"
}
