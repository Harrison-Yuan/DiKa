package com.dika.car

/** What happened to one field when the firmware catalog and the profile override were applied. */
enum class AddressSource {
    /** No catalog symbol and no override: the compiled constant is used. */
    CONSTANT,

    /** The catalog knows the symbol under a different address and that address answered plausibly. */
    CATALOG,

    /** A per-model override block pinned this address deliberately, bypassing the probe. */
    OVERRIDE,

    /** The catalog offered a different address and it was refused — the constant stays. */
    REJECTED,
    ;
}

/**
 * One line of how a field reached its address, kept for the diagnostic dump.
 *
 * [render] lives here rather than in the app's dump writer so the wording of a resolved
 * address cannot drift from the data that produced it.
 */
data class AddressNote(
    val field: String,
    val symbol: String?,
    val constant: FidAddress,
    val used: FidAddress,
    /** Address the candidate source pointed at, null when there was nothing to consider. */
    val candidate: FidAddress?,
    val source: AddressSource,
    /** Rendered probe reading, null when no probe was needed. */
    val probe: String? = null,
    /** Why a candidate was refused, null otherwise. */
    val reason: String? = null,
) {
    /**
     * `param symbol dev const→used fid catalog probe outcome`, one line per moved field.
     *
     * The wording is load-bearing: the diagnostic dump carries these lines and the debug site
     * reads them, so the format is kept byte-for-byte as it was while living in the app's
     * resolver.
     */
    fun render(): String = buildString {
        append(field)
        append(' ')
        append(symbol ?: "(no symbol)")
        append(" dev=${constant.device}")
        if (used.device != constant.device) append("→${used.device}")
        append(" fid=${constant.fid}")
        if (used.fid != constant.fid) append("→${used.fid}")
        if (candidate != null && candidate != used) append(" catalog=${candidate.fid}")
        if (probe != null) append(" probe=$probe")
        append(' ')
        append(
            when (source) {
                AddressSource.CONSTANT -> "const"
                AddressSource.CATALOG -> "catalog"
                AddressSource.OVERRIDE -> "override (${reason ?: "?"})"
                AddressSource.REJECTED -> "rejected (${reason ?: "?"})"
            }
        )
    }
}

/**
 * The read addresses in force for one car, as a single immutable value.
 *
 * This replaces the three separate `@Volatile` tables the old global holder kept (main,
 * hybrid, theme). Merging them is not just tidiness: the old lookup routed a field by
 * asking whether the theme table happened to declare that name, so a field present in two
 * tables resolved by table membership rather than by intent. One flat map keyed by field
 * makes every address a single, checkable fact, and makes the whole view injectable — the
 * reason the global holder existed at all was that some readers had no graph to inject into.
 *
 * A table is a value, so a caller that needs a consistent set of addresses across one
 * operation just holds the reference it was given. That is what the old code had to do by
 * hand ("one snapshot per fetch") to avoid seeing the global swap underneath it mid-batch.
 */
class AddressTable(
    private val targets: Map<String, ReadTarget>,
    val notes: List<AddressNote> = emptyList(),
    /** `constants` before any catalog arrived, else the catalog source plus fingerprint. */
    val origin: String = "constants",
) {

    /** Fully resolved read target for [field]. Throws for a name this car has no entry for. */
    fun target(field: String): ReadTarget =
        targets[field] ?: throw IllegalArgumentException("no read address for field: $field")

    fun address(field: String): FidAddress = target(field).address
    fun fid(field: String): Int = target(field).address.fid
    fun device(field: String): Int = target(field).address.device
    fun transact(field: String): Int = target(field).transact
    fun scale(field: String): Double = target(field).scale

    /** True when this car can read [field] at all — an override may remove a field entirely. */
    fun supports(field: String): Boolean = targets.containsKey(field)

    fun fieldNames(): Set<String> = targets.keys

    /**
     * The same table with one field rewritten. Used by the late tyre re-probe, which must
     * move one wheel's address without disturbing the rest of the live table.
     */
    fun withTarget(target: ReadTarget, note: AddressNote): AddressTable {
        val nextTargets = LinkedHashMap(targets).apply { put(target.field, target) }
        val nextNotes = if (notes.any { it.field == target.field }) {
            notes.map { if (it.field == target.field) note else it }
        } else {
            notes + note
        }
        return AddressTable(nextTargets, nextNotes, origin)
    }

    val catalogCount: Int get() = notes.count { it.source == AddressSource.CATALOG }
    val overrideCount: Int get() = notes.count { it.source == AddressSource.OVERRIDE }
    val rejectedCount: Int get() = notes.count { it.source == AddressSource.REJECTED }
    val constantCount: Int get() = notes.count { it.source == AddressSource.CONSTANT }
    val noSymbolCount: Int get() = notes.count { it.symbol == null }

    fun summary(): String = buildString {
        append("resolved: ").append(constantCount).append(" const, ").append(catalogCount).append(" catalog")
        if (overrideCount > 0) append(", ").append(overrideCount).append(" override")
        append(", ").append(rejectedCount).append(" rejected, ").append(noSymbolCount).append(" no-symbol")
    }

    companion object {
        /** The table implied by a field list before any catalog or override has been applied. */
        fun of(targets: List<ReadTarget>, origin: String = "constants"): AddressTable =
            AddressTable(targets.associateBy { it.field }, emptyList(), origin)
    }
}
