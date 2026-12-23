package com.dika.voice.input

/**
 * A written name the spotter can be told to listen for: the label that goes after `@` in the keywords
 * file, and the token sequences that go before it. Space-free by construction, because the file is
 * whitespace-split.
 */
data class WakePhrase(val display: String, val sequences: List<List<String>>)

/** Why a name cannot become a wake phrase, so the settings page can say so in the driver's language. */
enum class WakePhraseError {
    /** Nothing left to spell once the punctuation was dropped. */
    BLANK,

    /** A character or word this build's tables cannot pronounce. */
    UNSPELLABLE,

    /** Spellable, but longer than a keyword the model recognises reliably. */
    TOO_LONG,
}

/** The compiler's answer: a phrase to listen for, or the reason there is not one. */
sealed interface WakeCompile {
    data class Spelled(val phrase: WakePhrase) : WakeCompile

    /** [unknown] names the offending characters or words, for the status line. */
    data class Unspelled(val error: WakePhraseError, val display: String, val unknown: List<String>) : WakeCompile
}

/**
 * Name → keyword tokens, the half of the wake path that has to be right before anything touches native
 * code (see the note on [WakeWord] about what an unknown token costs).
 *
 * Three rules, deliberately boring:
 *  - a Han character (and a digit, which reads as its Chinese name) is looked up in the pinyin table, a
 *    Latin word in the English table, and anything else is reported rather than transliterated;
 *  - a polyphonic character contributes at most one extra reading per line, and the whole phrase at most
 *    [MAX_LINES] lines: «单» alone wakes as both `d ān` and `sh àn`, a six-character name does not get
 *    sixty-four pronunciations;
 *  - a phrase longer than [MAX_TOKENS] tokens is refused, not truncated — half a wake word is worse than
 *    none, and the driver can read the reason.
 *
 * Pure: [WakeLexicon.of] hands in tables, and no model or microphone is involved.
 */
object WakePhraseCompiler {

    /** Tokens in one keyword line. ~6 Chinese syllables, or a short two-syllable English name. */
    const val MAX_TOKENS = 12

    /** Keyword lines we are willing to spend on one name's readings; each one is false-wake surface. */
    const val MAX_LINES = 4

    /** How many offenders the status line names before it stops listing them. */
    private const val UNKNOWN_SHOWN = 4

    /** Spellings carried between characters while the product is built. */
    private const val SPELLING_POOL = 16

    /** What a name is made of. OTHER is a letter of a script this build has no table for. */
    internal enum class UnitKind { HAN, LATIN, OTHER }

    internal data class Unit(val kind: UnitKind, val text: String)

    fun compile(rawName: String, lexicon: WakeLexicon): WakeCompile {
        val units = unitsOf(rawName)
        val display = labelOf(units)
        if (units.isEmpty()) return WakeCompile.Unspelled(WakePhraseError.BLANK, "", emptyList())

        val readings = ArrayList<List<List<String>>>(units.size)
        val unknown = LinkedHashSet<String>()
        for (unit in units) {
            if (unit.kind == UnitKind.OTHER) {
                unknown += unit.text
                continue
            }
            val options = when (unit.kind) {
                UnitKind.HAN -> lexicon.readings(unit.text.first())
                UnitKind.LATIN -> lexicon.pronunciations(unit.text)
                UnitKind.OTHER -> null
            }
            if (options.isNullOrEmpty()) unknown += unit.text else readings += options
        }
        if (unknown.isNotEmpty()) {
            return WakeCompile.Unspelled(WakePhraseError.UNSPELLABLE, display, unknown.take(UNKNOWN_SHOWN).toList())
        }
        if (readings.sumOf { option -> option.minOf { it.size } } > MAX_TOKENS) {
            return WakeCompile.Unspelled(WakePhraseError.TOO_LONG, display, emptyList())
        }
        val sequences = spellings(readings)
            .filter { it.size <= MAX_TOKENS }
            .distinct()
            .take(MAX_LINES)
        if (sequences.isEmpty()) return WakeCompile.Unspelled(WakePhraseError.TOO_LONG, display, emptyList())
        return WakeCompile.Spelled(WakePhrase(display, sequences))
    }

    /**
     * The cross product of the per-character readings, cheapest-index first: the primary reading of an
     * early character outranks a secondary reading of a late one, which is what keeps a two-pronunciation
     * surname in the file when the budget runs out.
     */
    private fun spellings(options: List<List<List<String>>>): List<List<String>> {
        var out = listOf(emptyList<String>())
        for (unit in options) {
            val next = ArrayList<List<String>>(out.size * unit.size)
            for (base in out) {
                for (reading in unit) {
                    if (base.size + reading.size <= MAX_TOKENS) next += base + reading
                }
            }
            if (next.isEmpty()) return emptyList()
            // A working pool, not the whole product: a dozen polyphones would otherwise be millions of
            // sequences, and only the cheapest [MAX_LINES] of them are ever written to the file.
            out = next.asSequence().distinct().take(SPELLING_POOL).toList()
        }
        return out
    }

    /**
     * Splits a name into Han characters/digits and Latin words. Punctuation and emoji are dropped (a name
     * like «小·迪» or «Nova!» still means the same phrase); a letter of any other script becomes an OTHER
     * unit, which is what the status line reports — silently skipping «Лео» would tell the driver his
     * Russian name set a wake word when it set nothing at all.
     */
    internal fun unitsOf(raw: String): List<Unit> {
        val out = ArrayList<Unit>()
        val word = StringBuilder()
        raw.forEach { char ->
            when {
                char.isLatin() -> word.append(char)
                char.isHan() || char.isDigit() -> {
                    flushWord(word, out)
                    out += Unit(UnitKind.HAN, char.toString())
                }
                char.isWhitespace() -> flushWord(word, out)
                char.isLetter() -> {
                    flushWord(word, out)
                    out += Unit(UnitKind.OTHER, char.toString())
                }
                else -> Unit
            }
        }
        flushWord(word, out)
        return out
    }

    private fun flushWord(word: StringBuilder, out: MutableList<Unit>) {
        if (word.isEmpty()) return
        out += Unit(UnitKind.LATIN, word.toString())
        word.setLength(0)
    }

    /** The keywords-file label: the name as typed, with `_` between two Latin words. */
    internal fun labelOf(units: List<Unit>): String {
        val out = StringBuilder()
        units.forEachIndexed { index, unit ->
            val joinsWords = unit.kind == UnitKind.LATIN &&
                index > 0 && units[index - 1].kind == UnitKind.LATIN
            if (joinsWords) out.append('_')
            out.append(unit.text)
        }
        return out.toString()
    }

    private fun Char.isLatin(): Boolean = this in 'A'..'Z' || this in 'a'..'z'
    private fun Char.isDigit(): Boolean = this in '0'..'9'
    private fun Char.isHan(): Boolean = this in '一'..'龥' || this in '㐀'..'䶿'
}
