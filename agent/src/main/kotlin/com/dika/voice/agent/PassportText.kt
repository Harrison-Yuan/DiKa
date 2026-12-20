package com.dika.voice.agent

import java.util.Locale

/** Pure helpers for stripping personal list segments from a Car Passport string. */
object PassportText {
    private val PERSONAL_SEGMENT_PREFIXES = listOf("места:", "правила:", "地点:", "规则:")
    private val VEHICLE_SEGMENT_PREFIXES = listOf("авто:", "нет:", "единицы:", "车辆:", "无:", "单位:")

    /**
     * Drops personal list segments (`места:` and `правила:`) from a built passport while
     * keeping vehicle identity, powertrain, motor count, missing options, and units intact.
     * Used by detached automation sessions so saved places and active automations never leak.
     */
    fun stripPersonalLists(passport: String): String {
        if (passport.isBlank()) return ""
        return passport.lines().mapNotNull(::stripPersonalSegments).joinToString("\n")
    }

    private fun stripPersonalSegments(rawLine: String): String? {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) return null
        val hadPeriod = trimmed.endsWith(".")
        val body = if (hadPeriod) trimmed.dropLast(1) else trimmed
        val kept = mutableListOf<String>()
        var inPersonal = false
        for (segment in body.split(";")) {
            val clean = segment.trim()
            if (clean.isEmpty()) continue
            val lower = clean.lowercase(Locale.ROOT)
            when {
                PERSONAL_SEGMENT_PREFIXES.any { lower.startsWith(it) } -> inPersonal = true
                VEHICLE_SEGMENT_PREFIXES.any { lower.startsWith(it) } -> {
                    inPersonal = false
                    kept += clean
                }
                !inPersonal -> kept += clean
            }
        }
        if (kept.isEmpty()) return null
        val joined = kept.joinToString("; ")
        return if (hadPeriod && !joined.endsWith(".")) "$joined." else joined
    }
}
