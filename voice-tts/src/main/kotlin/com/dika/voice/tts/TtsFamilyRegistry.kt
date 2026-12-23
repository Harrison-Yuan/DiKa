package com.dika.voice.tts

/**
 * 模型族插件表。新增模型族 = 实现 [TtsModelFamily] 并 [register]；引擎与模型管理只查表。
 */
class TtsFamilyRegistry(families: Iterable<TtsModelFamily> = DEFAULT_FAMILIES) {
    private val byKind: MutableMap<TtsModelKind, TtsModelFamily> =
        families.associateBy { it.kind }.toMutableMap()

    fun register(family: TtsModelFamily) {
        byKind[family.kind] = family
    }

    fun find(kind: TtsModelKind): TtsModelFamily? = byKind[kind]

    fun familyFor(kind: TtsModelKind): TtsModelFamily =
        byKind[kind] ?: error("Unregistered TTS model family: ${kind.id}")

    companion object {
        private val DEFAULT_FAMILIES: List<TtsModelFamily> = listOf(VitsLexiconFamily())

        val Default: TtsFamilyRegistry = TtsFamilyRegistry()
    }
}
