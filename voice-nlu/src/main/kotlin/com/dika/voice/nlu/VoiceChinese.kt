package com.dika.voice.nlu

import com.dika.voice.core.VoiceText

// The Chinese half of [VoiceLangPack.ZH]. Mandarin is written without spaces, so this pack cuts an
// utterance into single characters, reads Mandarin numerals as numbers, and drops the politeness
// characters a car command never needs. Everything here is pure.

/** Characters a Mandarin number is built from: the plain digits, the 10/20/100 markers and the
 *  colloquial 两/俩 for 2. */
private const val ZH_DIGIT_CHARS = "零〇一二两俩三四五六七八九"
private const val ZH_MARK_CHARS = "十廿百"

/** 百分之 says "percent" and carries no value of its own: it disappears so that 百分之五十 and 50
 *  reach the same number slot. */
private val ZH_PERCENT_RUN = listOf("百", "分", "之")

private val ZH_NUM_VALUES: Map<Char, Int> =
    listOf('零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '俩' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9).toMap()

/**
 * Signs a Chinese transcription or keyboard writes where the templates expect a word: 22℃ and
 * 22° must read as 二十二度, and 50% / 50％ as 百分之五十. Full-width digits would otherwise split
 * into one token each instead of staying a single number.
 */
private val ZH_DEGREE = Regex("°\\s*[cC]?|℃")

private fun zhUnits(text: String): String {
    val words = text
        .replace(ZH_DEGREE, "度")
        .replace("%", " 百分之 ")
        .replace("％", " 百分之 ")
    return buildString(words.length) {
        for (c in words) {
            if (c in '０'..'９') append(('0'.code + (c.code - '０'.code)).toChar()) else append(c)
        }
    }
}

/**
 * [text] folded (punctuation becomes a boundary) and cut into one token per character, keeping a
 * run of ASCII digits whole. That lets a template line stay ordinary readable Chinese while the
 * matcher remains a plain token-sequence comparison.
 */
internal fun zhTokens(text: String): List<String> {
    val out = mutableListOf<String>()
    for (chunk in VoiceText.fold(zhUnits(text)).split(' ').filter { it.isNotEmpty() }) {
        out.addAll(zhChunk(chunk))
    }
    return out
}

/** One stretch of characters without a space: [chunk] split per character, digits kept together. */
private fun zhChunk(chunk: String): List<String> {
    val out = ArrayList<String>(chunk.length)
    var i = 0
    while (i < chunk.length) {
        val end = if (chunk[i] in '0'..'9') zhDigitRunEnd(chunk, i) else i + 1
        out.add(chunk.substring(i, end))
        i = end
    }
    return out
}

private fun zhDigitRunEnd(chunk: String, from: Int): Int {
    var end = from
    while (end < chunk.length && chunk[end] in '0'..'9') end++
    return end
}

/**
 * Collapses a Mandarin numeral into one ASCII number ("二十二" -> 22, "十" -> 10, "一百" -> 100).
 * Anything that is not a well-formed number stays as its characters.
 */
internal fun zhDigits(tokens: List<String>): List<String> {
    val out = ArrayList<String>(tokens.size)
    var i = 0
    while (i < tokens.size) {
        if (matchesAt(tokens, i, ZH_PERCENT_RUN)) {
            i += ZH_PERCENT_RUN.size
        } else {
            val end = zhNumeralEnd(tokens, i)
            val value = if (end > i) zhNumber(tokens.subList(i, end)) else null
            if (value != null) {
                out.add(value.toString())
                i = end
            } else {
                out.add(tokens[i])
                i++
            }
        }
    }
    return out
}

/** The index just past the Mandarin numeral starting at [i], or [i] when none starts there. */
private fun zhNumeralEnd(tokens: List<String>, i: Int): Int {
    var end = i
    while (end < tokens.size && isNumeralChar(tokens[end])) end++
    return end
}

private fun isNumeralChar(token: String): Boolean {
    val c = token.singleOrNull() ?: return false
    return c in ZH_DIGIT_CHARS || c in ZH_MARK_CHARS
}

/** The value of a numeral run like 五, 十, 二十三, 一百, or null when the run is not a number. */
private fun zhNumber(run: List<String>): Int? {
    var total = 0
    var digit = -1
    for (token in run) {
        val c = token.singleOrNull() ?: return null
        val value = ZH_NUM_VALUES[c]
        when {
            value != null -> digit = value
            c == '十' -> { total += (if (digit >= 0) digit else 1) * 10; digit = -1 }
            c == '廿' -> { total += (if (digit >= 0) digit else 1) * 20; digit = -1 }
            c == '百' -> { total += (if (digit >= 0) digit else 1) * 100; digit = -1 }
            else -> return null
        }
    }
    val value = total + digit.coerceAtLeast(0)
    return value.takeIf { it in 0..999 }
}

/**
 * Politeness, pronouns and structural particles a car command does not need. Every entry is a
 * single character, because [zhTokens] splits Mandarin that way. 上 is deliberately absent: it
 * belongs to 上锁. 能 is absent too, since 节能 and 智能 name drive modes; the polite frames around
 * it are dropped as runs below. Words like 马上 and 麻烦 are handled the same way.
 */
internal val ZH_SINGLE_FILLERS: Set<String> = setOf(
    "请", "谢", "您", "你", "我", "帮", "让", "给", "把", "将", "要", "想", "可", "以", "不",
    "现", "在", "就", "都", "是", "好", "啦", "吧", "呢", "嘛", "啊", "呀", "哦", "嗯", "哈",
    "的", "了", "吗",
)

/** Multi-character fillers, written as character runs because [zhTokens] splits them apart.
 *  Only fillers whose characters are not dropped on their own belong here. */
internal val ZH_FILLER_SEQUENCES: List<List<String>> = listOf(
    listOf("能", "不", "能"),
    listOf("能", "不"),
    listOf("不", "能"),
    listOf("麻", "烦"),
    listOf("马", "上"),
    listOf("一", "下"),
    listOf("一", "会", "儿"),
)

/** "A 然后 B", "A 再 B", "A 和 B": every part must be a command of its own. */
internal val ZH_JOINERS: List<List<String>> = listOf(
    listOf("然", "后", "再"),
    listOf("顺", "便"),
    listOf("并", "且"),
    listOf("同", "时"),
    listOf("还", "有"),
    listOf("然", "后"),
    listOf("再"),
    listOf("和"),
)
