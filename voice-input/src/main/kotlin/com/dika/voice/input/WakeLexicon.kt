package com.dika.voice.input

import android.content.res.AssetManager

/**
 * The two lookup tables that turn a written name into keyword-spotter tokens.
 *
 * They are generated, not typed: `scripts/gen-wake-lexicon.py` runs pypinyin over the Han range and
 * CMUdict over the English words, keeps only the entries whose every token really is in the model's
 * tokens.txt, and writes the result into `assets/wake/`. That is the whole safety argument — a key that
 * resolves here resolves to a token sequence the spotter accepts, so the runtime never has to know
 * anything about pinyin or ARPAbet, and a name it cannot spell is reported instead of guessed.
 *
 * Each table is read on first use. The English one is ~1.5 MB of text and ~70 k entries: loading it for
 * a driver who names his assistant 小迪 would cost memory and start-up time for nothing.
 */
class WakeLexicon private constructor(
    private val han: Lazy<Map<String, List<List<String>>>>,
    private val latin: Lazy<Map<String, List<List<String>>>>,
) {

    /** The readings of one character (or digit), primary reading first, already spelled as tokens. */
    fun readings(char: Char): List<List<String>>? = han.value[char.toString()]

    /** The pronunciations of one Latin word, as spelled tokens. */
    fun pronunciations(word: String): List<List<String>>? = latin.value[word.lowercase()]

    companion object {
        const val DIR = "wake"
        const val HAN_ASSET = "$DIR/pinyin-tokens.txt"
        const val LATIN_ASSET = "$DIR/en-tokens.txt"

        /** Bound to [assets]; the tables themselves stay closed until a name needs them. */
        fun from(assets: AssetManager): WakeLexicon = WakeLexicon(
            han = lazy { read(assets, HAN_ASSET) },
            latin = lazy { read(assets, LATIN_ASSET) },
        )

        /** For tests: tables handed in, no asset I/O. */
        fun of(
            han: Map<String, List<List<String>>>,
            latin: Map<String, List<List<String>>> = emptyMap(),
        ): WakeLexicon = WakeLexicon(lazyOf(han), lazyOf(latin))

        /** `<key>\t<token> <token>[|<alternate>]`, `#` for comments. Unreadable means empty, not a throw. */
        internal fun read(assets: AssetManager, path: String): Map<String, List<List<String>>> =
            runCatching { assets.open(path).bufferedReader().use { parse(it.readText()) } }.getOrDefault(emptyMap())

        internal fun parse(text: String): Map<String, List<List<String>>> {
            val out = LinkedHashMap<String, List<List<String>>>()
            text.lineSequence().forEach { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val split = line.indexOf('\t')
                if (split <= 0) return@forEach
                val readings = line.substring(split + 1)
                    .split('|')
                    .map { it.trim().split(' ').filter(String::isNotBlank) }
                    .filter { it.isNotEmpty() }
                if (readings.isNotEmpty()) out[line.substring(0, split).trim()] = readings
            }
            return out
        }
    }
}
