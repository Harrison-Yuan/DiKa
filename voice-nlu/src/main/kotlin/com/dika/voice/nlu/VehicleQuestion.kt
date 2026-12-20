package com.dika.voice.nlu

import kotlin.math.abs
import kotlin.math.roundToInt
import com.dika.voice.core.VoiceLanguage

/** Snapshot projection of the vehicle readings a dictionary question can answer from. */
data class VehicleReadings(
    val exteriorTemp: Int? = null,
    val insideTemp: Int? = null,
    val soc: Int? = null,
    val acTemp: Int? = null,
)

/**
 * A read question of the built-in dictionary (`ASK <id>`), answered from the car's own readings
 * without the agent. [answer] is the short Russian sentence to say, or null when the car does
 * not report the value: the phrase then goes to the agent like an unrecognized one. Pure.
 */
enum class VehicleQuestion(val id: String) {
    OUTSIDE_TEMP("outside_temp"),
    CABIN_TEMP("cabin_temp"),
    SOC("soc"),
    RANGE("range"),
    AC_TEMP("ac_temp");

    /** [rangeKm] is the estimate the dashboard shows: the snapshot itself holds no range. A
     *  charge or a climate setpoint of 0 is a cold-start reading, not a value. */
    fun answer(readings: VehicleReadings?, rangeKm: Double?, language: VoiceLanguage = VoiceLanguage.RU): String? =
        when (language) {
            VoiceLanguage.EN -> answerEn(readings, rangeKm)
            VoiceLanguage.ES -> answerEs(readings, rangeKm)
            VoiceLanguage.ZH -> answerZh(readings, rangeKm)
            else -> answerRu(readings, rangeKm)
        }

    private fun answerRu(readings: VehicleReadings?, rangeKm: Double?): String? = when (this) {
        OUTSIDE_TEMP -> readings?.exteriorTemp?.let { "Снаружи ${degrees(it)}." }
        CABIN_TEMP -> readings?.insideTemp?.let { "В салоне ${degrees(it)}." }
        SOC -> readings?.soc?.takeIf { it in 1..100 }?.let { "Заряд $it ${plural(it, "процент", "процента", "процентов")}." }
        RANGE -> rangeKm?.roundToInt()?.let { "Запас хода $it ${plural(it, "километр", "километра", "километров")}." }
        AC_TEMP -> readings?.acTemp?.takeIf { it > 0 }?.let { "Климат на ${degrees(it)}." }
    }

    private fun answerEn(readings: VehicleReadings?, rangeKm: Double?): String? = when (this) {
        OUTSIDE_TEMP -> readings?.exteriorTemp?.let { "It is ${enDegrees(it)} outside." }
        CABIN_TEMP -> readings?.insideTemp?.let { "It is ${enDegrees(it)} in the cabin." }
        SOC -> readings?.soc?.takeIf { it in 1..100 }?.let { "The battery is at $it percent." }
        RANGE -> rangeKm?.roundToInt()?.let { "The range is $it ${if (it == 1) "kilometer" else "kilometers"}." }
        AC_TEMP -> readings?.acTemp?.takeIf { it > 0 }?.let { "The climate is set to ${enDegrees(it)}." }
    }

    private fun answerEs(readings: VehicleReadings?, rangeKm: Double?): String? = when (this) {
        OUTSIDE_TEMP -> readings?.exteriorTemp?.let { "La temperatura exterior es de ${esDegrees(it)}." }
        CABIN_TEMP -> readings?.insideTemp?.let { "La temperatura interior es de ${esDegrees(it)}." }
        SOC -> readings?.soc?.takeIf { it in 1..100 }?.let { "La batería está al $it por ciento." }
        RANGE -> rangeKm?.roundToInt()?.let { "La autonomía es de $it ${if (it == 1) "kilómetro" else "kilómetros"}." }
        AC_TEMP -> readings?.acTemp?.takeIf { it > 0 }?.let { "El clima está en ${esDegrees(it)}." }
    }

    /**
     * Chinese keeps digits ("电量百分之72"): the zh voices normalize them at synthesis
     * (number.fst offline, natively online), which also matches the ITN'd transcripts SenseVoice
     * produces, so what is spoken back looks like what was heard.
     */
    private fun answerZh(readings: VehicleReadings?, rangeKm: Double?): String? = when (this) {
        OUTSIDE_TEMP -> readings?.exteriorTemp?.let { "车外${zhDegrees(it)}。" }
        CABIN_TEMP -> readings?.insideTemp?.let { "车内${zhDegrees(it)}。" }
        SOC -> readings?.soc?.takeIf { it in 1..100 }?.let { "电量百分之${it}。" }
        RANGE -> rangeKm?.roundToInt()?.let { "续航约${it}公里。" }
        AC_TEMP -> readings?.acTemp?.takeIf { it > 0 }?.let { "空调设在${zhDegrees(it)}。" }
    }

    companion object {
        fun of(id: String): VehicleQuestion? = entries.firstOrNull { it.id == id }

        private fun degrees(t: Int): String {
            val n = abs(t)
            val said = "$n ${plural(n, "градус", "градуса", "градусов")}"
            return if (t < 0) "минус $said" else said
        }

        private fun enDegrees(t: Int): String {
            val n = abs(t)
            val said = "$n ${if (n == 1) "degree" else "degrees"}"
            return if (t < 0) "minus $said" else said
        }

        private fun esDegrees(t: Int): String {
            val n = abs(t)
            val said = "$n ${if (n == 1) "grado" else "grados"}"
            return if (t < 0) "menos $said" else said
        }

        /** Chinese temperature: 零下5度 / 5度. No unit word after the digit, no plural. */
        private fun zhDegrees(t: Int): String = if (t < 0) "零下${abs(t)}度" else "${t}度"

        /** The Russian form of a noun after [n] >= 0: 1 градус, 2 градуса, 5 градусов, 11 градусов. */
        internal fun plural(n: Int, one: String, few: String, many: String): String = when {
            n % 100 in 11..14 -> many
            n % 10 == 1 -> one
            n % 10 in 2..4 -> few
            else -> many
        }
    }
}
