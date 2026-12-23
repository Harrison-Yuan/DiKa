package com.dika.voice.tts.pack

/**
 * MultiTTS 的 `config.yaml` / `engines.yaml` 是 SnakeYAML 输出，带 `!!` 全局标签、块标量和
 * 可能的 inline flow。这里只解析包声明所需的 YAML 子集，不引 YAML 库——`!!` 全局标签会让
 * 通用解析器直接抛错（SnakeYAML 2.x 默认拒绝全局标签）。
 */
internal object MultiTtsYaml {
    fun parse(text: String): Any? {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        return Parser(lines).parseDocument()
    }

    private class Parser(private val lines: List<String>) {
        private var pos = 0

        fun parseDocument(): Any? {
            skipIgnorable()
            if (pos >= lines.size) return null
            return parseBlock(indentOf(lines[pos]))
        }

        private fun indentOf(line: String): Int = line.takeWhile { it == ' ' }.length

        private fun skipIgnorable() {
            while (pos < lines.size) {
                val line = lines[pos]
                val trimmed = line.trim()
                val ignorable = trimmed.isEmpty() ||
                    trimmed.startsWith("#") ||
                    trimmed.startsWith("%") ||
                    (trimmed.startsWith("!!") && !trimmed.contains(": "))
                if (!ignorable) return
                pos++
            }
        }

        private fun parseBlock(indent: Int): Any? {
            skipIgnorable()
            if (pos >= lines.size) return null
            val line = lines[pos]
            if (indentOf(line) < indent) return null
            val content = line.trimStart()
            return if (content == "-" || content.startsWith("- ")) {
                parseSequence(indent)
            } else {
                parseMapping(indent)
            }
        }

        private fun parseSequence(indent: Int): List<Any?> {
            val list = mutableListOf<Any?>()
            while (true) {
                skipIgnorable()
                if (pos >= lines.size) break
                val line = lines[pos]
                if (indentOf(line) != indent) break
                val content = line.trimStart()
                if (!(content == "-" || content.startsWith("- "))) break
                pos++
                val rawItem = content.removePrefix("-").trim()
                val item = stripTag(rawItem)
                when {
                    item.isEmpty() -> list.add(parseNestedBlock(indent))
                    isBlockScalarMarker(item) -> list.add(parseBlockScalar(indent, item))
                    isInlineMappingStart(item) -> list.add(parseInlineMapping(indent, item))
                    else -> list.add(parseScalar(item))
                }
            }
            return list
        }

        private fun parseInlineMapping(parentIndent: Int, first: String): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            val kv = splitKeyValue(first)
            if (kv != null) {
                map[unquoteKey(kv.first)] = parseValue(parentIndent + 2, kv.second.trim())
            }
            skipIgnorable()
            if (pos < lines.size) {
                val nextIndent = indentOf(lines[pos])
                if (nextIndent > parentIndent) {
                    map.putAll(parseMapping(nextIndent))
                }
            }
            return map
        }

        private fun parseMapping(indent: Int): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            while (true) {
                skipIgnorable()
                if (pos >= lines.size) break
                val line = lines[pos]
                if (indentOf(line) != indent) break
                val content = line.trimStart()
                if (content == "-" || content.startsWith("- ")) break
                val kv = splitKeyValue(content)
                if (kv == null) {
                    pos++
                    continue
                }
                pos++
                val key = unquoteKey(kv.first)
                map[key] = parseValue(indent, kv.second.trim())
            }
            return map
        }

        private fun parseValue(parentIndent: Int, rawValue: String): Any? {
            val value = stripTag(rawValue)
            return when {
                value.isEmpty() -> parseNestedBlock(parentIndent)
                isBlockScalarMarker(value) -> parseBlockScalar(parentIndent, value)
                else -> parseScalar(value)
            }
        }

        /** Mapping/sequence value on following lines. YAML allows a sequence at the same indent as its key. */
        private fun parseNestedBlock(parentIndent: Int): Any? {
            skipIgnorable()
            if (pos >= lines.size) return null
            val next = lines[pos]
            val nextIndent = indentOf(next)
            val nextContent = next.trimStart()
            val isSequence = nextContent == "-" || nextContent.startsWith("- ")
            return when {
                nextIndent > parentIndent -> parseBlock(nextIndent)
                nextIndent == parentIndent && isSequence -> parseBlock(nextIndent)
                else -> null
            }
        }

        private fun isBlockScalarMarker(value: String): Boolean =
            value == "|" || value == ">" || value.startsWith("|") && value.drop(1).all { it in "+-0123456789" } ||
                value.startsWith(">") && value.drop(1).all { it in "+-0123456789" }

        private fun parseBlockScalar(parentIndent: Int, marker: String): String {
            val folded = marker.startsWith(">")
            val collected = mutableListOf<String>()
            var contentIndent = -1
            while (pos < lines.size) {
                val line = lines[pos]
                if (line.isBlank()) {
                    collected.add("")
                    pos++
                    continue
                }
                val indent = indentOf(line)
                if (indent <= parentIndent) break
                if (contentIndent < 0) contentIndent = indent
                collected.add(line.drop(minOf(indent, contentIndent)))
                pos++
            }
            while (collected.isNotEmpty() && collected.last().isEmpty()) collected.removeAt(collected.lastIndex)
            return if (folded) collected.joinToString(" ") else collected.joinToString("\n")
        }

        private fun stripTag(value: String): String {
            var current = value.trim()
            while (current.startsWith("!!")) {
                val space = current.indexOf(' ')
                current = if (space < 0) "" else current.substring(space + 1).trim()
            }
            return current
        }

        private fun isInlineMappingStart(value: String): Boolean =
            !value.startsWith("{") && !value.startsWith("[") && splitKeyValue(value) != null

        private fun splitKeyValue(text: String): Pair<String, String>? {
            var quote: Char? = null
            for (i in text.indices) {
                val ch = text[i]
                if (quote != null) {
                    if (ch == quote) quote = null
                    continue
                }
                if (ch == '\'' || ch == '"') {
                    quote = ch
                    continue
                }
                if (ch == ':' && (i + 1 == text.length || text[i + 1] == ' ')) {
                    return text.substring(0, i) to text.substring(i + 1)
                }
            }
            return null
        }

        private fun unquoteKey(raw: String): String = parseScalar(raw.trim())?.toString() ?: ""

        private fun parseScalar(raw: String): Any? {
            val value = raw.trim()
            if (value.isEmpty()) return null
            return when {
                value.startsWith("[") && value.endsWith("]") -> parseFlowSequence(value)
                value.startsWith("{") && value.endsWith("}") -> parseFlowMapping(value)
                value.length >= 2 && value.startsWith("\"") && value.endsWith("\"") ->
                    unescapeDouble(value.substring(1, value.length - 1))
                value.length >= 2 && value.startsWith("'") && value.endsWith("'") ->
                    value.substring(1, value.length - 1).replace("''", "'")
                value == "null" || value == "~" -> null
                else -> stripInlineComment(value)
            }
        }

        private fun parseFlowSequence(value: String): List<Any?> =
            splitTopLevel(value.substring(1, value.length - 1))
                .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                .map { parseScalar(it) }

        private fun parseFlowMapping(value: String): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            splitTopLevel(value.substring(1, value.length - 1)).forEach { part ->
                val kv = splitKeyValue(part.trim()) ?: return@forEach
                map[unquoteKey(kv.first)] = parseScalar(kv.second.trim())
            }
            return map
        }

        private fun splitTopLevel(text: String): List<String> {
            val parts = mutableListOf<String>()
            var depth = 0
            var quote: Char? = null
            var start = 0
            for (i in text.indices) {
                val ch = text[i]
                if (quote != null) {
                    if (ch == quote) quote = null
                    continue
                }
                when (ch) {
                    '\'', '"' -> quote = ch
                    '[', '{' -> depth++
                    ']', '}' -> depth--
                    ',' -> if (depth == 0) {
                        parts.add(text.substring(start, i))
                        start = i + 1
                    }
                }
            }
            if (start <= text.length) parts.add(text.substring(start))
            return parts
        }

        private fun stripInlineComment(value: String): String {
            val idx = value.indexOf(" #")
            return if (idx >= 0) value.substring(0, idx).trimEnd() else value
        }

        private fun unescapeDouble(text: String): String {
            val out = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                if (ch == '\\' && i + 1 < text.length) {
                    when (val next = text[i + 1]) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        else -> out.append(next)
                    }
                    i += 2
                } else {
                    out.append(ch)
                    i++
                }
            }
            return out.toString()
        }
    }
}
