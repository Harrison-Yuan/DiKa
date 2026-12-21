package com.dika.app.data.nativestack

import com.dika.app.data.autoservice.SentinelDecoder
import com.dika.car.AddressNote
import com.dika.car.AddressSource
import com.dika.car.AddressTable
import com.dika.car.FidAddress
import com.dika.car.ReadTarget
import com.dika.car.TpmsSourceStrategy
import kotlinx.coroutines.CancellationException

/**
 * The address and note types this resolver produces live in `:car-core`
 * ([AddressTable], [AddressNote], [FidAddress], [ReadTarget]) so the resolved view of the car
 * is one value with one definition, shared with the profile layer that publishes it.
 */

/** One read the resolver wants to make before trusting a catalog fid. */
data class FidProbeRequest(val device: Int, val fid: Int, val transact: Int)

/**
 * Reads candidate addresses on the live car. Returns one raw autoservice word per
 * request, in the same order; null where the read itself failed (no answer, transport
 * down) as opposed to answering a sentinel.
 */
fun interface FidProbe {
    suspend fun read(requests: List<FidProbeRequest>): List<Int?>
}

/**
 * Picks the READ address of every [FidEntry] for the car the app is running on.
 *
 * The BYD SDK computes fid values per platform at class-init time, so our Leopard 3
 * constants are wrong on most other head units while the *symbol* behind them is the
 * same everywhere. Given the firmware's own catalog, this maps each entry's primary
 * [FidEntry.symbol] back to the number this car uses. An entry may also name a
 * [FidEntry.preferredSymbol] as a fallback source when its primary source fails, answers a
 * sentinel, or reads out of range (e.g. corrupted Tyre high-byte words on Di150VCP, #513),
 * without preempting a healthy primary source (e.g. PSI/bar clusters where Instrument reports
 * non-kPa units, #539). Every step is conservative: anything unclear keeps the constant.
 */
@Suppress("TooManyFunctions") // cohesive resolver surface; strategy adaptation is one more pure helper
object FidResolver {

    /**
     * Nested SDK class prefix → `BYDAUTO_DEVICE_*` name. Uppercasing the prefix covers
     * almost all of them; the exceptions are spelled out.
     *
     * Only consulted for an entry whose fid the catalog actually moved: on Leopard 3 two
     * entries sit on a device their symbol's prefix does not name (autoWipers is a
     * `Setting.` symbol read from dev 1046, compressorW a `Power.` symbol read from dev
     * 1000), and re-deriving their device from the prefix would break a working read.
     */
    private val PREFIX_DEVICE: Map<String, String> = mapOf(
        "Ac" to "AC",
        "Adas" to "ADAS",
        "Bodywork" to "BODYWORK",
        "Charging" to "CHARGING",
        "Door" to "DOOR_LOCK",
        "Energy" to "ENERGY",
        "Engine" to "ENGINE",
        "Gb" to "GB",
        "Gearbox" to "GEARBOX",
        "Instrument" to "INSTRUMENT",
        "Light" to "LIGHT",
        "Ota" to "OTA",
        "Power" to "POWER",
        "Safety" to "SAFETY_BELT",
        "Sensor" to "SENSOR",
        "Setting" to "SETTING",
        "Speed" to "SPEED",
        "Statistic" to "STATISTIC",
        "Tyre" to "TYRE",
        "Wiper" to "WIPER",
    )

    /**
     * Physical envelope of a decoded probe reading, for the decoders whose own decode
     * step does not already enforce one (INT_PERCENT, INT_TEMP_C and INT_TEMP_C_OFS40
     * reject out-of-range values themselves).
     */
    private val INT_RANGES: Map<Decoder, IntRange> = mapOf(
        Decoder.INT_KPA to 0..600,
    )

    /**
     * Stricter probe envelope applied to Instrument tyre symbols wherever the TPMS strategy
     * puts them (primary under INSTRUMENT_PREFERRED, fallback under TYRE_PREFERRED):
     * `Instrument.INSTRUMENT_2IN1_*_TYRE_PRESSURE` reports decibars (`24..27`) or
     * unpopulated `0` on DiLink 5.0 while DiLink 150 (#513) reports kPa (`257..262`),
     * whereas normal `Tyre` symbols always report kPa (`0..600`, including flat tyres).
     */
    private val PREFERRED_INT_RANGES: Map<Decoder, IntRange> = mapOf(
        Decoder.INT_KPA to 100..600,
    )

    private val FLOAT_RANGES: Map<Decoder, ClosedFloatingPointRange<Double>> = mapOf(
        Decoder.FLOAT_PERCENT to 0.0..100.0,
        Decoder.FLOAT_VOLT to 0.0..60.0,
    )

    private val TYRE_PRESSURE_FIELDS = setOf("tirePressFL", "tirePressFR", "tirePressRL", "tirePressRR")

    /**
     * Applies the car's TPMS source strategy to the entries before resolution.
     *
     * [TpmsSourceStrategy.INSTRUMENT_PREFERRED] swaps each tyre entry's primary and fallback
     * symbols, so the Instrument module becomes the primary probe and the Tyre module the
     * fallback; the strict probe envelope follows the Instrument symbol itself
     * (see [judge]), not the primary/fallback position. [TpmsSourceStrategy.UNAVAILABLE]
     * drops the tyre entries so they are never probed.
     */
    fun withTpmsSource(entries: List<FidEntry>, strategy: TpmsSourceStrategy): List<FidEntry> = when (strategy) {
        TpmsSourceStrategy.TYRE_PREFERRED -> entries
        TpmsSourceStrategy.INSTRUMENT_PREFERRED -> entries.map { entry ->
            if (entry.field in TYRE_PRESSURE_FIELDS && entry.preferredSymbol != null) {
                entry.copy(symbol = entry.preferredSymbol, preferredSymbol = entry.symbol)
            } else {
                entry
            }
        }
        TpmsSourceStrategy.UNAVAILABLE -> entries.filterNot { it.field in TYRE_PRESSURE_FIELDS }
    }

    /** Table that uses the compiled constant for everything — the state before a catalog arrives. */
    fun constants(entries: List<FidEntry>): AddressTable = AddressTable(
        targets = entries.associate { entry ->
            entry.field to ReadTarget(
                field = entry.field,
                address = FidAddress(entry.device, entry.fid),
                transact = entry.transact,
                scale = entry.scale,
            )
        },
        notes = entries.map {
            val address = FidAddress(it.device, it.fid)
            AddressNote(it.field, it.symbol, address, address, null, AddressSource.CONSTANT)
        },
        origin = "constants",
    )

    /**
     * Result of one resolution pass. [probeTransportDead] is true when every probe read failed
     * (including any fallback round), so the answer says nothing about the candidates.
     * [preferredTransportSilent] is true when the primary round timed out on every probe while a
     * secondary fallback round ran.
     */
    class Outcome(
        val table: AddressTable,
        val probeTransportDead: Boolean,
        val preferredTransportSilent: Boolean = false,
    )

    /**
     * Resolves [entries] against [catalog], probing the candidates through [probe].
     *
     * Rules, in order: the primary pass always resolves [FidEntry.symbol] first. No symbol /
     * symbol absent from the catalog / catalog value equal to the constant → constant, unless
     * the entry declares an eligible [FidEntry.preferredSymbol] fallback, in which case the
     * compiled primary address is probed in the primary round and stays `CONST` when plausible.
     * A moved value becomes a candidate, which is dropped on collision or failed probe. Any
     * entry with an eligible [FidEntry.preferredSymbol] whose primary source failed (no answer,
     * sentinel, out of range, or collision) then enters a secondary fallback pass probing
     * [FidEntry.preferredSymbol] under [PREFERRED_INT_RANGES].
     *
     * [onlyWhereConstantFails] (the DM-i hybrid set, #394): the compiled address of every
     * candidate is probed as well, and the candidate is only considered when that read fails
     * (no answer or an error sentinel). A compiled address answering anything else, the words
     * an EV gives for an absent signal included, is alive and keeps the field on it, so every
     * car that reads its hybrid fids today keeps reading exactly those.
     */
    suspend fun resolve(
        entries: List<FidEntry>,
        catalog: FidCatalog,
        probe: FidProbe,
        source: String,
        onlyWhereConstantFails: Boolean = false,
    ): Outcome {
        val constant = entries.associate { it.field to FidAddress(it.device, it.fid) }
        val symbols = entries.associateTo(HashMap()) { it.field to it.symbol }
        val plan = buildPrimaryPlan(entries, catalog, constant)
        val candidates = plan.candidates

        // Collision guard. An address another entry already reads means something else on
        // this car, so the candidate cannot be this entry's fid. Entries that share a symbol
        // are aliases of one address by construction and never collide with each other.
        val initialAddresses = entries.associate { it.field to (candidates[it.field] ?: constant.getValue(it.field)) }
        val rejected = findCollisions(entries, candidates, initialAddresses, symbols)

        // One primary probe round for moved primary candidates + compiled primary health checks.
        val toProbe = candidates.keys.filter { it !in rejected }.map { field -> entries.first { it.field == field } }
        val ctx = ProbeContext(probe, onlyWhereConstantFails)
        val round = probeCandidates(toProbe, candidates, ctx, healthChecks = plan.constantHealthChecks)
        rejected.putAll(round.rejected)

        val state = ResolutionState(
            constant = constant,
            symbols = symbols,
            candidates = candidates,
            rejected = rejected,
            probeText = HashMap(round.probeText),
        )
        state.rejectPrimaryCollisions(entries, toProbe)

        val fallbackNeeded = buildFallbackNeeded(entries, candidates, rejected, round.failedHealthChecks)
        val fallbackDead = resolvePreferredFallbacks(entries, catalog, ctx, fallbackNeeded, state)
        val primaryProbed = toProbe.isNotEmpty() || plan.constantHealthChecks.isNotEmpty()
        val transportDead = combinedTransportDead(primaryProbed, round.transportDead, fallbackDead)
        val preferredTransportSilent = fallbackDead != null && primaryProbed && round.transportDead
        return Outcome(state.toTable(entries, source), transportDead, preferredTransportSilent)
    }

    /**
     * Surgically probes only [entry]'s [FidEntry.preferredSymbol] fallback and returns a copy of
     * [current] with only [entry] updated, leaving every other field's address, scale, and note
     * untouched. Returns null on missing fallback, collision with any other active field, failed
     * probe, or rejected reading under [PREFERRED_INT_RANGES].
     */
    suspend fun resolveSingleFallback(
        current: AddressTable,
        entry: FidEntry,
        catalog: FidCatalog,
        probe: FidProbe,
    ): AddressTable? {
        val fallbackAddress = preferredFallbackAddress(entry, catalog) ?: return null
        if (hasSingleFallbackCollision(current, entry, fallbackAddress)) return null
        val request = FidProbeRequest(fallbackAddress.device, fallbackAddress.fid, entry.transact)
        val answered = runCatching { probe.read(listOf(request)) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrElse { error ->
                android.util.Log.w(TAG, "fid resolve: single fallback probe failed (${error.message})")
                return null
            }
        val word = if (answered.size == 1) answered[0] else null
        if (word == null) return null
        val verdict = judge(entry, word, probedSymbol = entry.preferredSymbol)
        if (verdict.rejection != null) return null
        val note = AddressNote(
            field = entry.field,
            symbol = entry.preferredSymbol,
            constant = FidAddress(entry.device, entry.fid),
            used = fallbackAddress,
            candidate = fallbackAddress,
            source = AddressSource.CATALOG,
            probe = verdict.rendered,
            reason = null,
        )
        android.util.Log.i(TAG, "fid resolve: ${note.render()}")
        return current.withTarget(
            ReadTarget(
                field = entry.field,
                address = fallbackAddress,
                transact = entry.transact,
                scale = entry.catalogScale ?: entry.scale,
            ),
            note,
        )
    }

    private class ProbeContext(
        val probe: FidProbe,
        val onlyWhereConstantFails: Boolean,
    )

    private class ResolutionState(
        val constant: Map<String, FidAddress>,
        val symbols: MutableMap<String, String?>,
        val candidates: MutableMap<String, FidAddress>,
        val rejected: MutableMap<String, String>,
        val probeText: MutableMap<String, String>,
    ) {
        fun isAdopted(field: String): Boolean = field in candidates && field !in rejected

        fun finalizedAddress(field: String): FidAddress =
            if (isAdopted(field)) candidates.getValue(field) else constant.getValue(field)

        fun finalizedSymbol(entry: FidEntry): String? =
            if (isAdopted(entry.field)) symbols[entry.field] else entry.symbol

        fun rejectPrimaryCollisions(entries: List<FidEntry>, probed: List<FidEntry>) {
            val surviving = probed
                .filter { it.field !in rejected }
                .associateTo(LinkedHashMap()) { it.field to candidates.getValue(it.field) }
            while (surviving.isNotEmpty()) {
                val effectiveAddresses = entries.associate { entry ->
                    entry.field to (surviving[entry.field] ?: constant.getValue(entry.field))
                }
                val collisions = findCollisions(entries, surviving, effectiveAddresses, symbols)
                if (collisions.isEmpty()) break
                for ((field, reason) in collisions) {
                    surviving.remove(field)
                    rejected[field] = reason
                }
            }
        }

        fun fallbackCollisions(
            entries: List<FidEntry>,
            fallbackCandidates: Map<String, FidAddress>,
        ): MutableMap<String, String> {
            val addresses = entries.associate { entry ->
                entry.field to (fallbackCandidates[entry.field] ?: finalizedAddress(entry.field))
            }
            val effectiveSymbols = entries.associate { entry ->
                val sym = if (entry.field in fallbackCandidates) entry.preferredSymbol else finalizedSymbol(entry)
                entry.field to sym
            }
            return findCollisions(entries, fallbackCandidates, addresses, effectiveSymbols)
        }

        fun adoptFallback(entry: FidEntry, address: FidAddress, probe: String?) {
            candidates[entry.field] = address
            symbols[entry.field] = entry.preferredSymbol
            rejected.remove(entry.field)
            if (probe != null) probeText[entry.field] = probe else probeText.remove(entry.field)
        }

        fun rejectFallback(entry: FidEntry, address: FidAddress, reason: String, probe: String?) {
            candidates[entry.field] = address
            symbols[entry.field] = entry.preferredSymbol
            rejected[entry.field] = reason
            if (probe != null) probeText[entry.field] = probe else probeText.remove(entry.field)
        }

        fun applyFallbackResults(
            entries: List<FidEntry>,
            fallbackCandidates: Map<String, FidAddress>,
            fallbackRejected: MutableMap<String, String>,
            probeTexts: Map<String, String> = emptyMap(),
        ) {
            val surviving = fallbackCandidates
                .filterKeys { it !in fallbackRejected }
                .toMutableMap()
            while (surviving.isNotEmpty()) {
                val collisions = fallbackCollisions(entries, surviving)
                if (collisions.isEmpty()) break
                for ((field, reason) in collisions) {
                    surviving.remove(field)
                    fallbackRejected[field] = reason
                }
            }
            for (entry in entries) {
                val address = fallbackCandidates[entry.field] ?: continue
                val probeValue = probeTexts[entry.field]
                if (entry.field in surviving) {
                    adoptFallback(entry, address, probeValue)
                } else {
                    rejectFallback(entry, address, fallbackRejected.getValue(entry.field), probeValue)
                }
            }
        }

        fun toTable(entries: List<FidEntry>, source: String): AddressTable {
            val targets = LinkedHashMap<String, ReadTarget>()
            val notes = ArrayList<AddressNote>(entries.size)
            for (entry in entries) {
                val base = constant.getValue(entry.field)
                val candidate = candidates[entry.field]
                val reason = rejected[entry.field]
                val onCatalogAddress = candidate != null && reason == null
                val used = if (onCatalogAddress) candidate else base
                targets[entry.field] = ReadTarget(
                    field = entry.field,
                    address = used,
                    transact = entry.transact,
                    scale = if (onCatalogAddress) entry.catalogScale ?: entry.scale else entry.scale,
                )
                notes += AddressNote(
                    field = entry.field,
                    symbol = symbols.getValue(entry.field),
                    constant = base,
                    used = used,
                    candidate = candidate,
                    source = when {
                        candidate == null -> AddressSource.CONSTANT
                        reason == null -> AddressSource.CATALOG
                        else -> AddressSource.REJECTED
                    },
                    probe = probeText[entry.field],
                    reason = reason,
                )
            }
            notes.filter { it.source != AddressSource.CONSTANT }
                .forEach { android.util.Log.i(TAG, "fid resolve: ${it.render()}") }
            return AddressTable(targets, notes, source)
        }
    }

    /**
     * Secondary pass for entries whose primary [FidEntry.symbol] source failed (no answer,
     * sentinel, out of range, or collision) while [catalog] exposes their eligible
     * [FidEntry.preferredSymbol] fallback. Returns the fallback round's `transportDead` flag,
     * or `null` when no fallback probes were sent.
     */
    private suspend fun resolvePreferredFallbacks(
        entries: List<FidEntry>,
        catalog: FidCatalog,
        ctx: ProbeContext,
        fallbackNeeded: Set<String>,
        state: ResolutionState,
    ): Boolean? {
        val fallbackCandidates = entries
            .filter { it.field in fallbackNeeded }
            .mapNotNull { entry -> preferredFallbackAddress(entry, catalog)?.let { entry.field to it } }
            .toMap(LinkedHashMap())
        if (fallbackCandidates.isEmpty()) return null

        val fallbackRejected = state.fallbackCollisions(entries, fallbackCandidates)
        val toProbe = entries.filter { it.field in fallbackCandidates && it.field !in fallbackRejected }
        if (toProbe.isEmpty()) {
            state.applyFallbackResults(entries, fallbackCandidates, fallbackRejected)
            return null
        }

        val round = probeCandidates(toProbe, fallbackCandidates, ctx, preferred = true)
        fallbackRejected.putAll(round.rejected)
        state.applyFallbackResults(entries, fallbackCandidates, fallbackRejected, round.probeText)
        return round.transportDead
    }

    /** True when [catalog] exposes an eligible [FidEntry.preferredSymbol] fallback for [entry]. */
    internal fun hasEligiblePreferredFallback(entry: FidEntry, catalog: FidCatalog): Boolean =
        preferredFallbackAddress(entry, catalog) != null

    /**
     * Address of [FidEntry.preferredSymbol] when [catalog] knows it (and carries its target
     * device id for a cross-device fallback) and it differs from the compiled constant.
     */
    internal fun preferredFallbackAddress(entry: FidEntry, catalog: FidCatalog): FidAddress? {
        val preferred = entry.preferredSymbol ?: return null
        val catalogFid = catalog.fidOf(preferred) ?: return null
        val preferredPrefix = preferred.substringBefore('.')
        val crossDeviceName = if (preferredPrefix != entry.symbol?.substringBefore('.')) {
            PREFIX_DEVICE[preferredPrefix]
        } else {
            null
        }
        if (crossDeviceName != null && catalog.deviceOf(crossDeviceName) == null) return null
        val address = FidAddress(deviceFor(entry, preferred, catalog), catalogFid)
        return address.takeIf { it != FidAddress(entry.device, entry.fid) }
    }

    private class ProbeRound(
        val rejected: Map<String, String>,
        val probeText: Map<String, String>,
        val failedHealthChecks: Set<String>,
        val transportDead: Boolean,
    )

    /**
     * Reads every candidate of [toProbe] (plus any compiled-constant [healthChecks]) once and
     * judges the answer. With [ProbeContext.onlyWhereConstantFails] the compiled address of each
     * candidate is read in the same round, and a compiled address that answers a value refuses
     * its candidate.
     */
    private suspend fun probeCandidates(
        toProbe: List<FidEntry>,
        candidates: Map<String, FidAddress>,
        ctx: ProbeContext,
        preferred: Boolean = false,
        healthChecks: List<FidEntry> = emptyList(),
    ): ProbeRound {
        val requests = toProbe.map { entry ->
            val address = candidates.getValue(entry.field)
            FidProbeRequest(address.device, address.fid, entry.transact)
        } + healthChecks.map { entry ->
            FidProbeRequest(entry.device, entry.fid, entry.transact)
        } + if (!ctx.onlyWhereConstantFails) emptyList() else toProbe.map { entry ->
            FidProbeRequest(entry.device, entry.fid, entry.transact)
        }
        val samples: List<Int?> = if (requests.isEmpty()) emptyList() else {
            val answered = runCatching { ctx.probe.read(requests) }.getOrElse { error ->
                android.util.Log.w(TAG, "fid resolve: probe failed (${error.message}), keeping constants")
                emptyList()
            }
            if (answered.size == requests.size) answered else List(requests.size) { null }
        }
        val rejected = HashMap<String, String>()
        val probeText = HashMap<String, String>()
        val constantOffset = toProbe.size + healthChecks.size
        toProbe.forEachIndexed { index, entry ->
            val word = samples.getOrNull(index)
            if (word == null) {
                rejected[entry.field] = "no answer"
                return@forEachIndexed
            }
            val verdict = judge(entry, word, probedSymbol = if (preferred) entry.preferredSymbol else entry.symbol)
            probeText[entry.field] = verdict.rendered
            verdict.rejection?.let { rejected[entry.field] = it }
            val constantWord = if (ctx.onlyWhereConstantFails) samples.getOrNull(constantOffset + index) else null
            if (constantWord != null && !constantFails(entry, constantWord)) {
                rejected[entry.field] = "constant alive: $constantWord"
            }
        }
        val failedHealthChecks = HashSet<String>()
        healthChecks.forEachIndexed { index, entry ->
            val word = samples.getOrNull(toProbe.size + index)
            if (word == null || judge(entry, word, probedSymbol = null, useCatalogScale = false).rejection != null) {
                failedHealthChecks += entry.field
            }
        }
        return ProbeRound(rejected, probeText, failedHealthChecks, requests.isNotEmpty() && samples.all { it == null })
    }

    /**
     * Device id a moved fid should be read from: the one the catalog gives for the symbol's
     * own namespace, falling back to the entry's device for a prefix we do not map or a
     * device name this firmware does not list.
     */
    internal fun deviceFor(entry: FidEntry, symbol: String, catalog: FidCatalog): Int {
        val prefix = symbol.substringBefore('.')
        val deviceName = PREFIX_DEVICE[prefix] ?: return entry.device
        return catalog.deviceOf(deviceName) ?: entry.device
    }

    /**
     * True when a compiled address answered an error rather than a value: the link, transact
     * and direction sentinels, or a float read that is not a number. The "absent" words an EV
     * answers (255, 2046, 1048575) are answers and do not count.
     */
    private fun constantFails(entry: FidEntry, word: Int): Boolean =
        word in ERROR_WORDS || (entry.transact == 7 && SentinelDecoder.parseFloatFromShellInt(word) == null)

    private val ERROR_WORDS = setOf(SentinelDecoder.FEATURE_LINK_ERROR, -10011, -10013)

    private class Verdict(val rendered: String, val rejection: String?) {
        companion object {
            fun <T : Comparable<T>> check(
                value: T?,
                raw: Int,
                nullReason: String,
                range: ClosedRange<T>?,
            ): Verdict = when {
                value == null -> Verdict(raw.toString(), nullReason)
                range != null && value !in range -> Verdict("$value", "out of range")
                else -> Verdict("$value", null)
            }
        }
    }

    /** Decodes one raw probe word exactly like the read path would, then range-checks it. */
    private fun judge(
        entry: FidEntry,
        word: Int,
        probedSymbol: String?,
        useCatalogScale: Boolean = true,
    ): Verdict = when (entry.transact) {
        5 -> when {
            SentinelDecoder.decodeInt(word) == null -> Verdict(word.toString(), "sentinel")
            entry.decoder == Decoder.INT_SCALED -> {
                val scale = if (useCatalogScale) entry.catalogScale ?: entry.scale else entry.scale
                val value = ParamDecoder.decodeScaled(word, scale)
                Verdict.check(value, word, "sentinel", range = null)
            }
            else -> {
                // The strict envelope belongs to the Instrument tyre symbol, whichever position
                // the TPMS strategy put it in (primary or fallback).
                val strict = probedSymbol?.let(::isInstrumentTyreSymbol) == true
                val range = if (strict) {
                    PREFERRED_INT_RANGES[entry.decoder] ?: INT_RANGES[entry.decoder]
                } else {
                    INT_RANGES[entry.decoder]
                }
                Verdict.check(ParamDecoder.decodeInt(word, entry.decoder), word, "out of range", range)
            }
        }
        7 -> Verdict.check(ParamDecoder.decodeFloat(word, entry.decoder), word, "sentinel", FLOAT_RANGES[entry.decoder])
        else -> Verdict(word.toString(), "unsupported transact")
    }

    private fun isInstrumentTyreSymbol(symbol: String): Boolean =
        symbol.startsWith("Instrument.") && symbol.contains("TYRE_PRESSURE")

    private const val TAG = "FidCatalog"
}

private class PrimaryPlan(
    val candidates: LinkedHashMap<String, FidAddress>,
    val constantHealthChecks: List<FidEntry>,
)

private fun buildPrimaryPlan(
    entries: List<FidEntry>,
    catalog: FidCatalog,
    constant: Map<String, FidAddress>,
): PrimaryPlan {
    val candidates = LinkedHashMap<String, FidAddress>()
    val constantHealthChecks = ArrayList<FidEntry>()
    for (entry in entries) {
        primaryCandidateAddress(entry, catalog, constant)?.let { candidates[entry.field] = it }
        // Primary symbol did not move, yet the catalog offers an eligible fallback:
        // probe the compiled primary address first so a healthy Tyre source keeps CONST.
        if (entry.field !in candidates && FidResolver.preferredFallbackAddress(entry, catalog) != null) {
            constantHealthChecks += entry
        }
    }
    return PrimaryPlan(candidates, constantHealthChecks)
}

private fun findCollisions(
    entries: List<FidEntry>,
    candidates: Map<String, FidAddress>,
    effectiveAddresses: Map<String, FidAddress>,
    effectiveSymbols: Map<String, String?>,
): MutableMap<String, String> {
    val occupied = HashMap<FidAddress, MutableSet<String?>>()
    for (entry in entries) {
        val address = effectiveAddresses.getValue(entry.field)
        occupied.getOrPut(address) { HashSet() } += effectiveSymbols[entry.field]
    }
    val rejected = HashMap<String, String>()
    for ((field, address) in candidates) {
        if (occupied[address].orEmpty().any { it != effectiveSymbols[field] }) {
            rejected[field] = "collision"
        }
    }
    return rejected
}

private fun hasSingleFallbackCollision(
    current: AddressTable,
    entry: FidEntry,
    fallbackAddress: FidAddress,
): Boolean {
    val notesByField = current.notes.associateBy { it.field }
    return current.fieldNames().any { otherField ->
        otherField != entry.field &&
            current.address(otherField) == fallbackAddress &&
            notesByField[otherField]?.symbol != entry.preferredSymbol
    }
}

private fun primaryCandidateAddress(
    entry: FidEntry,
    catalog: FidCatalog,
    constant: Map<String, FidAddress>,
): FidAddress? {
    val symbol = entry.symbol ?: return null
    val catalogFid = catalog.fidOf(symbol) ?: return null
    // The device of a primary symbol is only re-derived when the fid moved:
    // autoWipers and compressorW read a prefix-namespace device that is not their
    // own, and re-deriving it on an unchanged fid would break a working read.
    if (catalogFid == entry.fid) return null
    val address = FidAddress(FidResolver.deviceFor(entry, symbol, catalog), catalogFid)
    return address.takeIf { it != constant.getValue(entry.field) }
}

private fun buildFallbackNeeded(
    entries: List<FidEntry>,
    candidates: Map<String, FidAddress>,
    rejected: Map<String, String>,
    failedHealthChecks: Set<String>,
): Set<String> {
    val out = HashSet<String>(failedHealthChecks)
    for (entry in entries) {
        if (entry.field in candidates && entry.field in rejected) {
            out += entry.field
        }
    }
    return out
}

private fun combinedTransportDead(
    primaryProbed: Boolean,
    primaryDead: Boolean,
    fallbackDead: Boolean?,
): Boolean = when {
    fallbackDead == null -> primaryDead
    !primaryProbed -> fallbackDead
    else -> primaryDead && fallbackDead
}
