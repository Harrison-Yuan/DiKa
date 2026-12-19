package com.dika.app.agent

import com.dika.app.data.local.dao.RuleDao
import com.dika.app.data.nativestack.VehicleKind
import com.dika.app.data.nativestack.VehicleKindMonitor
import com.dika.app.data.remote.DiParsData
import com.dika.app.data.repository.PlaceRepository
import com.dika.app.data.repository.SettingsRepository
import com.dika.app.voice.VoiceGate
import com.dika.app.voice.VoiceLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stable, slow-changing vehicle profile for the voice agent's System[1] message.
 * Carries NO live telemetry (no SOC, speed, or clock time) so prompt caching stays intact.
 */
data class CarPassportInput(
    val modelName: String? = null,
    val isHybrid: Boolean = false,
    val motorCount: Int? = null,
    val missingOptions: List<String> = emptyList(),
    val distanceUnit: String = "км",
    val pressureUnit: String = "бар",
    val currency: String = "¥",
    val placeNames: List<String> = emptyList(),
    val enabledAutomationNames: List<String> = emptyList(),
)

/**
 * Builds the compact deterministic Car Passport (~50 tokens, <= [MAX_CHARS] chars) and the
 * per-turn live micro-tag (`[P, 68%]`, `[D, 45 км/ч, 68%]`, `[P, 68%, зарядка]`).
 */
object CarPassportBuilder {

    const val MAX_CHARS = 350
    private const val MAX_PLACES = 6
    private const val MAX_AUTOMATIONS = 6
    private const val MAX_MISSING_OPTIONS = 5
    private const val MIN_CLIP_TAIL = 8
    private val PERSONAL_SEGMENT_PREFIXES = listOf("места:", "правила:", "地点:", "规则:")
    private val VEHICLE_SEGMENT_PREFIXES = listOf("авто:", "нет:", "единицы:", "车辆:", "无:", "单位:")

    @Suppress("CyclomaticComplexMethod") // each segment has a Russian and a Chinese form
    fun build(input: CarPassportInput, language: VoiceLanguage = VoiceLanguage.RU): String {
        val zh = language == VoiceLanguage.ZH
        val parts = mutableListOf<String>()
        val powertrain = if (input.isHybrid) {
            if (zh) "混动" else "гибрид"
        } else {
            "EV"
        }
        val motorText = when (input.motorCount) {
            1 -> if (zh) "1 个电机" else "1 мотор"
            2 -> if (zh) "2 个电机" else "2 мотора"
            null -> null
            else -> if (zh) "${input.motorCount} 个电机" else "${input.motorCount} мотора"
        }
        val spec = listOfNotNull(powertrain, motorText).joinToString(", ")
        val model = input.modelName?.trim()?.takeIf { it.isNotEmpty() }
        val autoLabel = if (zh) "车辆" else "АВТО"
        parts += if (model != null) "$autoLabel: $model ($spec)" else "$autoLabel: BYD ($spec)"

        val missing = input.missingOptions.map(String::trim).filter(String::isNotEmpty)
            .distinct().take(MAX_MISSING_OPTIONS)
        if (missing.isNotEmpty()) {
            parts += (if (zh) "无: " else "нет: ") + missing.joinToString(", ")
        }

        val units = listOf(input.distanceUnit, input.pressureUnit, input.currency)
            .map(String::trim).filter(String::isNotEmpty)
            .map { unit ->
                if (!zh) unit else when (unit) {
                    "км" -> "公里"
                    "мили" -> "英里"
                    "бар" -> "巴"
                    else -> unit
                }
            }
        if (units.isNotEmpty()) {
            parts += (if (zh) "单位: " else "единицы: ") + units.joinToString(", ")
        }

        val places = input.placeNames.map(String::trim).filter(String::isNotEmpty).distinct()
        if (places.isNotEmpty()) parts += formatList(if (zh) "地点" else "места", places, MAX_PLACES)

        val rules = input.enabledAutomationNames.map(String::trim).filter(String::isNotEmpty).distinct()
        if (rules.isNotEmpty()) parts += formatList(if (zh) "规则" else "правила", rules, MAX_AUTOMATIONS)

        val joined = parts.joinToString("; ") + "."
        return if (joined.length <= MAX_CHARS) joined else clipToBudget(parts)
    }

    private fun formatList(label: String, items: List<String>, cap: Int): String {
        val shown = items.take(cap)
        val extra = items.size - shown.size
        val suffix = if (extra > 0) " (+$extra)" else ""
        return "$label: ${shown.joinToString(", ")}$suffix"
    }

    private fun clipToBudget(parts: List<String>): String {
        val sb = StringBuilder()
        for (part in parts) {
            val sep = if (sb.isEmpty()) "" else "; "
            if (sb.length + sep.length + part.length + 1 <= MAX_CHARS) {
                sb.append(sep).append(part)
            } else {
                val remaining = MAX_CHARS - sb.length - sep.length - 2
                if (remaining > MIN_CLIP_TAIL) {
                    sb.append(sep).append(part.take(remaining).trimEnd(',', ' ')).append("…")
                }
                break
            }
        }
        return sb.toString().trimEnd('.') + "."
    }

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

    /**
     * Compact live telemetry micro-tag attached to the User message on each turn, e.g.
     * `[P, 68%]`, `[D, 45 км/ч, 68%]`, `[P, 68%, зарядка]`. Null when [data] is unavailable
     * or carries no recognizable live fields.
     */
    fun liveMicroTag(data: DiParsData?, language: VoiceLanguage = VoiceLanguage.RU): String? {
        data ?: return null
        val zh = language == VoiceLanguage.ZH
        val fields = mutableListOf<String>()
        when (data.gear) {
            1 -> fields += "P"
            2 -> fields += "R"
            3 -> fields += "N"
            4 -> fields += "D"
        }
        data.speed?.takeIf { it > 0 }?.let { fields += "$it " + (if (zh) "km/h" else "км/ч") }
        data.soc?.let { fields += "$it%" }
        if ((data.chargeGunState ?: 0) >= 2) {
            fields += if (zh) "充电中" else "зарядка"
        }
        if (fields.isEmpty()) return null
        return "[${fields.joinToString(", ")}]"
    }
}

/**
 * Non-blocking cache of slow-changing passport inputs observed from Room/Settings,
 * so [AgentOrchestrator] reads a fresh deterministic Car Passport synchronously with zero I/O.
 */
@Singleton
class CarPassportStore @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val placeRepository: PlaceRepository,
    private val ruleDao: RuleDao,
    private val vehicleKindMonitor: VehicleKindMonitor,
    private val gate: VoiceGate,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var modelName: String? = null
    // The observers below overwrite all three on their first emission; until then a passport built for
    // the first voice turn must not quote a currency this build never uses.
    @Volatile private var distanceUnit: String = "км"
    @Volatile private var pressureUnit: String = "бар"
    @Volatile private var currency: String = "¥"
    @Volatile private var placeNames: List<String> = emptyList()
    @Volatile private var enabledRuleNames: List<String> = emptyList()
    @Volatile private var stickyMotorCount: Int? = null

    init {
        startObservers()
    }

    private fun startObservers() {
        scope.launch {
            placeRepository.getAll()
                .catch { /* keep last known list */ }
                .collect { list -> placeNames = list.map { it.name }.sorted() }
        }
        scope.launch {
            ruleDao.getAll()
                .catch { /* keep last known list */ }
                .collect { rules -> enabledRuleNames = rules.filter { it.enabled }.map { it.name }.sorted() }
        }
        scope.launch {
            settingsRepository.observeString(SettingsRepository.KEY_UNITS)
                .catch { /* keep default */ }
                .collect { v -> distanceUnit = if (v == "miles") "мили" else "км" }
        }
        scope.launch {
            settingsRepository.observeString(SettingsRepository.KEY_PRESSURE_UNIT)
                .catch { /* keep default */ }
                .collect { v -> pressureUnit = if (v == "psi") "psi" else "бар" }
        }
        scope.launch {
            combine(
                settingsRepository.observeString(SettingsRepository.KEY_CURRENCY),
                settingsRepository.observeString(SettingsRepository.KEY_CURRENCY_CUSTOM),
            ) { code, custom ->
                SettingsRepository.resolveCurrency(
                    code ?: SettingsRepository.DEFAULT_CURRENCY,
                    custom.orEmpty(),
                ).symbol
            }.catch { /* keep default */ }
                .collect { symbol -> currency = symbol }
        }
        scope.launch {
            settingsRepository.observeString(SettingsRepository.KEY_CAR_MODEL_NAME)
                .catch { /* keep null */ }
                .collect { v -> modelName = v?.trim()?.takeIf { it.isNotEmpty() } }
        }
    }

    @JvmOverloads
    fun current(includePersonalLists: Boolean = true, language: VoiceLanguage = VoiceLanguage.RU): String {
        val snap = gate.vehicleSnapshot()
        if (stickyMotorCount == null && snap != null) {
            val count = listOfNotNull(snap.motorCurrentFront, snap.motorCurrentRear).size
            if (count > 0) stickyMotorCount = count
        }
        return CarPassportBuilder.build(
            CarPassportInput(
                modelName = modelName,
                isHybrid = vehicleKindMonitor.kind.value == VehicleKind.HYBRID,
                motorCount = stickyMotorCount,
                distanceUnit = distanceUnit,
                pressureUnit = pressureUnit,
                currency = currency,
                placeNames = if (includePersonalLists) placeNames else emptyList(),
                enabledAutomationNames = if (includePersonalLists) enabledRuleNames else emptyList(),
            ),
            language,
        )
    }
}
