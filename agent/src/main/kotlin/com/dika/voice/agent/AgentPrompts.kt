package com.dika.voice.agent

import com.dika.voice.core.VoiceLanguage

/**
 * Static system prompts loaded from the bundled `agent/prompts/` text resources. Kept as text
 * files so wording can be tuned without touching the orchestration code; hybrid variants swap
 * only the powertrain rule.
 */
object AgentPrompts {
    val systemRu: String by lazy { load("agent/prompts/system_ru.txt") }
    val systemRuHybrid: String by lazy { load("agent/prompts/system_ru_hybrid.txt") }
    val systemZh: String by lazy { load("agent/prompts/system_zh.txt") }
    val systemZhHybrid: String by lazy { load("agent/prompts/system_zh_hybrid.txt") }

    /** Static prompt for [language] and powertrain. Non-RU/ZH languages reuse the Russian prompt
     *  with the language instruction swapped, matching the pre-resource behaviour. */
    fun system(language: VoiceLanguage, hybrid: Boolean): String = when (language) {
        VoiceLanguage.ZH -> if (hybrid) systemZhHybrid else systemZh
        VoiceLanguage.RU -> if (hybrid) systemRuHybrid else systemRu
        else -> (if (hybrid) systemRuHybrid else systemRu)
            .replace("отвечай по-русски", "отвечай на языке ${language.promptName}")
    }

    private fun load(resource: String): String {
        val stream = requireNotNull(AgentPrompts::class.java.classLoader?.getResourceAsStream(resource)) {
            "missing agent prompt resource: $resource"
        }
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
    }
}
