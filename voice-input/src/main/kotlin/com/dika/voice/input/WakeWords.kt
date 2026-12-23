package com.dika.voice.input

/**
 * A phrase the always-on keyword spotter listens for.
 *
 * The shipped model (`sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20`) is `phone+ppinyin` based, and its
 * keywords file takes *tokens*, never characters: [sequences] holds `h āi d í k ǎ`, not `嗨迪卡`.
 * tokens.txt has 263 entries and not one of them is a Han character, so a line of raw text is an
 * unknown-token error — and sherpa answers that with `exit()` (`SHERPA_ONNX_EXIT` in its C++ frontend),
 * not with a throwable. Nothing on the JVM side can catch it: the process is simply gone, no Java stack,
 * no tombstone. The Song Pro field logs (554/555, 2026-12-22) died exactly there, 1-2 s after
 * "listening beside it", over a keywords file written as `嗨迪卡 :2.0 #0.35 @嗨迪卡`.
 *
 * So every phrase this class hands the spotter is spelled beforehand: the three presets are spelled here
 * by hand, and any name the driver types goes through [WakePhraseCompiler] against the generated tables
 * in `assets/wake/`. [WakeWords.spellable] is the last gate before the native call, and it checks
 * against the model's own tokens.txt rather than trusting either of those.
 *
 * The line format is sherpa-onnx's: tokens, then optional ` :score` and ` #threshold`, then ` @label`.
 * No spaces between `:`/`#` and the number, and no spaces in the label — the file is whitespace-split.
 */
data class WakeWord(
    val id: String,
    val display: String,
    val sequences: List<List<String>>,
    val score: Float? = null,
    val threshold: Float? = null,
) {
    /** One line per spelling: a polyphonic name is listed under each reading we agreed to listen for. */
    fun keywordLines(): List<String> = sequences.map { sequence ->
        buildString {
            append(sequence.joinToString(" "))
            if (score != null) append(" :").append(score)
            if (threshold != null) append(" #").append(threshold)
            append(" @").append(display)
        }
    }
}

/** The wake phrases this build offers, and the keywords-file format the spotter reads. */
object WakeWords {

    /** «嗨迪卡» — the default: it shares no syllable with the stock «小迪», so a car where the
     *  takeover did not land cannot wake two assistants with one call. */
    val HI_DIKA = WakeWord(
        id = "hi-dika",
        display = "嗨迪卡",
        sequences = listOf(listOf("h", "āi", "d", "í", "k", "ǎ")),
        score = DEFAULT_SCORE,
        threshold = DEFAULT_THRESHOLD,
    )

    /** «你好迪卡», the longer variant: more syllables, so measurably fewer false wakes. */
    val NI_HAO_DIKA = WakeWord(
        id = "ni-hao-dika",
        display = "你好迪卡",
        sequences = listOf(listOf("n", "ǐ", "h", "ǎo", "d", "í", "k", "ǎ")),
        score = DEFAULT_SCORE,
        threshold = DEFAULT_THRESHOLD,
    )

    /** «小迪», what the driver already says. Only safe while the stock assistant really is off. */
    val XIAO_DI = WakeWord(
        id = "xiao-di",
        display = "小迪",
        sequences = listOf(listOf("x", "iǎo", "d", "í")),
        score = DEFAULT_SCORE,
        threshold = DEFAULT_THRESHOLD,
    )

    val ALL: List<WakeWord> = listOf(HI_DIKA, NI_HAO_DIKA, XIAO_DI)

    val DEFAULT: WakeWord = HI_DIKA

    /** Per-phrase boost over the rest of the lattice, and the score a hit must reach. */
    const val DEFAULT_SCORE = 2.0f
    const val DEFAULT_THRESHOLD = 0.35f

    /** The id prefix that marks a phrase compiled from the agent's name instead of a preset. */
    const val NAME_PREFIX = "name-"

    fun byId(id: String?): WakeWord = ALL.firstOrNull { it.id == id } ?: DEFAULT

    /**
     * A phrase spelled from the driver's own name. The id is a hash, not the name: it becomes a file
     * name in [KwsAssets.writeKeywords], and a name is whatever the driver typed.
     */
    fun forName(phrase: WakePhrase): WakeWord = WakeWord(
        id = NAME_PREFIX + phrase.display.hashCode().toUInt().toString(16),
        display = phrase.display,
        sequences = phrase.sequences,
        score = DEFAULT_SCORE,
        threshold = DEFAULT_THRESHOLD,
    )

    /**
     * Every token of [word] exists in the model's own vocabulary. The one property that keeps a bad
     * keywords file from killing the process, so it is checked against tokens.txt and not against the
     * tables that produced the tokens.
     */
    fun spellable(word: WakeWord, tokens: Set<String>): Boolean =
        word.sequences.isNotEmpty() && word.sequences.all { it.isNotEmpty() && it.all(tokens::contains) }

    /**
     * The keywords file for [word] alone. Listing every preset would let one utterance wake the agent
     * under any of them and multiplies the false-wake surface, so the file holds exactly the phrase the
     * driver chose — plus, for a polyphonic name, the handful of readings
     * [WakePhraseCompiler.MAX_LINES] agreed to spend.
     */
    fun keywordsFile(word: WakeWord): String = word.keywordLines().joinToString("\n", postfix = "\n")
}
