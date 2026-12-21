package com.dika.car

/**
 * One writable action on this car: where to write it, what range is sane, and whether the
 * address has actually been confirmed on a real vehicle.
 *
 * [validated] distinguishes "somebody's firmware declares this" from "we watched it move
 * something". A source should never offer an unvalidated address as though it were proven.
 */
data class WriteAction(
    val actionName: String,
    val address: FidAddress,
    /** Address that reports the resulting state, when the firmware has one. */
    val readback: FidAddress? = null,
    val valueMin: Int = 0,
    val valueMax: Int = 0,
    val category: String = "",
    val validated: Boolean = false,
    /** Provenance string, so a dump can say where this entry came from. */
    val source: String = "builtin",
) {
    /** Convenience constructor for the flat `(dev, fid)` shape most builtin tables are written in. */
    constructor(
        actionName: String,
        dev: Int,
        writeFid: Int,
        readbackFid: Int? = null,
        valueMin: Int = 0,
        valueMax: Int = 0,
        category: String = "",
        validated: Boolean = false,
        source: String = "builtin",
    ) : this(
        actionName = actionName,
        address = FidAddress(dev, writeFid),
        readback = readbackFid?.let { FidAddress(dev, it) },
        valueMin = valueMin,
        valueMax = valueMax,
        category = category,
        validated = validated,
        source = source,
    )

    val dev: Int get() = address.device
    val writeFid: Int get() = address.fid
    val readbackFid: Int? get() = readback?.fid

    /** Range parameters carry no fixed value; a min==max==0 entry is variable. */
    val isVariable: Boolean get() = valueMin == 0 && valueMax == 0
}

/**
 * Device namespaces that must never be written, whatever a catalog, builtin table or user
 * override claims.
 *
 * These are the car's own state-of-truth modules. Writing them can put the vehicle in a
 * state the driver did not ask for: 1011 is gear, 1013 vehicle speed, 1014 BMS statistics,
 * 1009 charging, 1032 door lock. The rule is enforced here, at the profile boundary, rather
 * than only in the shipped builtin table, because the profile can now also be assembled from
 * a user-supplied override block — and an override must not be able to widen what is writable.
 */
val FORBIDDEN_WRITE_DEVICES: Set<Int> = setOf(1004, 1006, 1007, 1009, 1011, 1012, 1013, 1014, 1016, 1023, 1032)

/** An action that would have violated [FORBIDDEN_WRITE_DEVICES] while a profile was being built. */
class ForbiddenWriteActionException(actionName: String, device: Int) :
    IllegalArgumentException(
        "write action '$actionName' targets forbidden device $device; " +
            "comfort-tier devices only, see FORBIDDEN_WRITE_DEVICES",
    )

/**
 * The writable action set in force for one car, as a single immutable value.
 *
 * Every entry is checked against [WritePolicy] on construction (forbidden devices, carve-outs
 * and restricted values), so there is no way to build a table that permits a dangerous write —
 * including from an override block.
 */
class WriteTable private constructor(private val actions: Map<String, WriteAction>) {

    val size: Int get() = actions.size
    val entries: Collection<WriteAction> get() = actions.values

    fun find(actionName: String): WriteAction? = actions[actionName.lowercase()]

    companion object {
        /**
         * @param rejected callback invoked for each dropped action, so the caller can log or
         *   surface it; the entry is never installed regardless of what the callback does.
         */
        fun build(
            actions: List<WriteAction>,
            rejected: (WriteAction, Int) -> Unit = { _, _ -> },
        ): WriteTable {
            val kept = LinkedHashMap<String, WriteAction>()
            for (action in actions) {
                val device = action.address.device
                // The readback address is deliberately unchecked: it is a read, and reading
                // 1014/1009 to confirm a write is both harmless and the point of the field.
                if (!WritePolicy.admits(action)) {
                    rejected(action, device)
                    continue
                }
                kept[action.actionName.lowercase()] = action
            }
            return WriteTable(kept)
        }

        val EMPTY: WriteTable = WriteTable(emptyMap())
    }
}

/**
 * Everything the app needs to know about the specific car it is running on.
 *
 * One immutable value assembled by the profile resolver from three inputs — compiled
 * defaults, a per-model override block, and what the firmware's own catalog plus a live
 * probe actually answered. Replacing the global mutable address holder with this value is
 * what makes the car injectable: a test constructs a [CarProfile] instead of arranging
 * framework fakes or reading addresses back out of logcat.
 *
 * [revision] bumps every time the resolver swaps the profile. A consumer that must keep one
 * consistent view across an operation (a batch read, a push re-subscribe) compares revisions
 * instead of hoping the global did not move underneath it.
 */
data class CarProfile(
    val identity: CarIdentity = CarIdentity(),
    val reads: AddressTable = AddressTable.of(emptyList()),
    /**
     * The DM-i fuel/odometer table (#394), resolved apart from [reads] so an EV's readings never
     * move with a hybrid pass that found nothing.
     *
     * Always published as resolved, including on a car that is not a hybrid: the detector that
     * decides the powertrain has to read these addresses before it knows the answer, so hiding
     * the table behind the answer would be circular. Consumers that poll it gate on
     * `supports(Capability.HYBRID_POWERTRAIN)` instead.
     */
    val hybrid: AddressTable = AddressTable.of(emptyList()),
    val writes: WriteTable = WriteTable.EMPTY,
    val capabilities: Set<Capability> = emptySet(),
    val strategies: ChannelStrategies = ChannelStrategies(),
    val revision: Long = 0L,
) {

    fun supports(capability: Capability): Boolean = capability in capabilities

    /** Read target for [field]; throws when this car has no such field. */
    fun read(field: String): ReadTarget = reads.target(field)

    fun write(actionName: String): WriteAction? = writes.find(actionName)

    /** True when the app may offer this action to the user at all. */
    fun canWrite(actionName: String): Boolean = writes.find(actionName) != null

    companion object {
        /**
         * Before anything has been resolved: no addresses, no capabilities, everything that
         * depends on the car reports "cannot" rather than guessing. Consumers must treat this
         * as "not yet known", which the empty capability set expresses directly.
         */
        val UNKNOWN: CarProfile = CarProfile()
    }
}

/**
 * The injection seam for the current car.
 *
 * Replaces the global mutable address holder. Deliberately an interface so that a test, a
 * diagnostic screen and the daemon-facing resolver all talk to the same contract, and so the
 * Konsist rule can require that nothing outside the resolver mutates address state.
 */
interface CarProfileSource {
    /** The profile in force right now. Cheap: it is an immutable reference. */
    val profile: CarProfile

    /** True once the resolver has finished; false while [profile] is still [CarProfile.UNKNOWN]. */
    val resolved: Boolean
}
