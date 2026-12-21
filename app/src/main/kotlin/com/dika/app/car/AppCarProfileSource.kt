package com.dika.app.car

import android.os.Build
import android.util.Log
import com.dika.app.data.nativestack.FidMap
import com.dika.app.data.nativestack.FidResolver
import com.dika.car.AddressNote
import com.dika.car.AddressTable
import com.dika.car.CarCapabilities
import com.dika.car.CarIdentity
import com.dika.car.CarProfile
import com.dika.car.CarProfileMerge
import com.dika.car.CarProfileSource
import com.dika.car.Powertrain
import com.dika.car.ProfileBlocks
import com.dika.car.ReadTarget
import com.dika.car.WriteTable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The single owner of "what this car is", replacing the process-wide mutable address holder.
 *
 * Three tables arrive at different times — the main read table, the theme table, and the hybrid
 * table the DM-i pass resolves — and are folded into one immutable [CarProfile] on every change.
 * Consumers see only the folded value, so there is no window in which one part of a batch
 * describes the pre-resolution car and another describes the resolved one.
 *
 * Two faults the old holder could not express go away with this folding:
 *
 *  - `of(field)` consulted the theme table whenever it declared the name, while `fid`, `device`
 *    and `scale` consulted only the main table. A field the theme table declares alone
 *    (lightDayNightMode) therefore resolved to the theme address through one accessor and to a
 *    lookup failure through another. Merging removes the disagreement by construction.
 *
 *  - every reader had to arrange its own consistency against a global that could swap underneath
 *    it. The poll took "one snapshot per fetch" by hand, and the push channel had to notice that
 *    the table moved mid-call and re-subscribe (#518). Holding a [CarProfile] reference *is* that
 *    snapshot, and [CarProfile.revision] turns "did it move" into an explicit question instead of
 *    a race somebody has to remember to defend against.
 *
 * Publish-only in, read-only out. Nothing else in the app holds mutable vehicle state, which is
 * what `CarProfileArchitectureTest` enforces.
 */
@Singleton
@Suppress("TooManyFunctions") // one publish method per input table; collapsing them loses the fold order
class AppCarProfileSource @Inject constructor(
    /** The builtin write table, provided by the app module from [com.dika.car.BuiltinWrites]. */
    private val baselineWrites: WriteTable,
    /** Configuration blocks loaded from assets and the owner directory, applied on every change. */
    private val profileBlocks: ProfileBlocks.Loaded,
) : CarProfileSource {

    /** Test seam: a source with no writes or blocks until the test publishes one. */
    constructor() : this(WriteTable.EMPTY, ProfileBlocks.Loaded.EMPTY)

    /**
     * The halves of [CarProfile.reads], kept apart because each is re-resolved on its own
     * schedule. They are not reconstructed from the folded value: folding one half back out would
     * let a field the new pass dropped survive in the merged view.
     *
     * Seeded with the compiled constants at construction rather than by whoever resolves the
     * catalog first — the holder this replaces was an `object` and answered from class-load
     * onward, so a reader that runs before the resolver exists must still get an address. The
     * resolver's whole retry design depends on that ("staying on constants" is a safe outcome).
     */
    private var main: AddressTable = FidResolver.constants(FidMap.all)
    private var theme: AddressTable = FidResolver.constants(FidMap.theme)
    private var hybrid: AddressTable = FidResolver.constants(FidMap.hybrid)

    /**
     * The identity fields the process can know without talking to the car.
     *
     * The firmware fingerprint is what the catalog cache is already keyed by; keeping it in the
     * identity means a configuration block can later match on it without asking the resolver.
     */
    private val baseIdentity: CarIdentity =
        CarIdentity(firmwareFingerprint = Build.FINGERPRINT ?: "")

    /**
     * The runtime-resolved car before configuration blocks: what the resolver and probes know.
     *
     * Kept apart from the published profile because blocks match on identity, whose halves
     * (autoType, powertrain) arrive after construction, and their effects are recomputed from
     * this base on every change — never stacked onto the previous merge result.
     */
    private var base: CarProfile = CarProfile(
        identity = baseIdentity,
        reads = fold(main, theme),
        hybrid = hybrid,
        writes = baselineWrites,
    )

    /** Guards [base] and [merged]; publishes read the immutable [state] value. */
    private val lock = Any()

    /** The latest merge result (applied/skipped blocks), for the diagnostic dump. */
    @Volatile
    private var merged: CarProfileMerge.Merged = compose(derived(base))

    /** Last block outcome logged, so an unchanged outcome does not repeat on every publish. */
    private var loggedOutcome: String? = null

    private val state = MutableStateFlow(merged.profile)

    init {
        synchronized(lock) { logBlockOutcome(base, merged) }
    }

    override val profile: CarProfile get() = state.value

    /** Applied block ids, in merge order. */
    val appliedBlocks: List<String> get() = merged.applied

    /** Blocks that did not match this car's identity, with the reason. */
    val skippedBlocks: List<CarProfileMerge.Skip> get() = merged.skipped

    /** Block files refused while loading, with the parser's reason. */
    val rejectedBlocks: List<ProfileBlocks.Rejected> get() = profileBlocks.rejected

    /** Lines for the diagnostic dump's `car profile` section. */
    fun overrideDumpLines(): List<String> {
        val current = merged
        return buildList {
            add("override applied: " + current.applied.joinToString(",").ifEmpty { "(none)" })
            add(
                "override skipped: " + current.skipped.joinToString(",") { "${it.id} (${it.reason})" }
                    .ifEmpty { "(none)" },
            )
            add(
                "override rejected: " + rejectedBlocks.joinToString(",") { "${it.name} (${it.reason})" }
                    .ifEmpty { "(none)" },
            )
        }
    }

    /**
     * True once a firmware catalog has actually been installed.
     *
     * Not derived from [CarProfile.revision], which also moves when the constants are seeded:
     * callers use this to tell "these addresses describe this car" apart from "these are the
     * Leopard 3 constants the SDK was built against".
     */
    @Volatile
    override var resolved: Boolean = false
        private set

    /** Emitters that must react to the tables moving (push re-subscription) observe this. */
    val updates: StateFlow<CarProfile> = state.asStateFlow()

    /**
     * The main table without the theme fields folded in.
     *
     * The surgical re-probe needs it: its collision check asks which *other* fields already read
     * the candidate address, and a theme field that happens to share a device is not a conflict
     * the main pass should refuse over.
     */
    val mainTable: AddressTable get() = main

    /** Publishes a resolved main table. [fromCatalog] is false only for the constant seed. */
    fun publishMain(table: AddressTable, fromCatalog: Boolean = true) = synchronized(lock) {
        main = table
        if (fromCatalog) resolved = true
        republish()
    }

    fun publishTheme(table: AddressTable) = synchronized(lock) {
        theme = table
        republish()
    }

    fun publishHybrid(table: AddressTable) = synchronized(lock) {
        hybrid = table
        republish()
    }

    /** The BYD AutoType model code as read from the car, or null while it is not known yet. */
    fun publishAutoType(autoType: Int?) = mutate { it.copy(identity = it.identity.copy(autoType = autoType)) }

    /** The drivetrain the car type detector confirmed. */
    fun publishPowertrain(powertrain: Powertrain) =
        mutate { it.copy(identity = it.identity.copy(powertrain = powertrain)) }

    fun publishStrategies(strategies: com.dika.car.ChannelStrategies) = mutate { it.copy(strategies = strategies) }

    /** Replaces the writable action table (e.g. after merging the user's profile block). */
    fun publishWrites(writes: WriteTable) = mutate { it.copy(writes = writes) }

    /** Rewrites one field's read target (the late out-of-range tyre re-probe). */
    fun repin(target: ReadTarget, note: AddressNote) = synchronized(lock) {
        main = main.withTarget(target, note)
        republish()
    }

    /**
     * Back to the initial state: compiled constants, no identity, no capabilities.
     *
     * Everything is reset, not just the tables — a test that calls this between scenarios would
     * otherwise inherit the previous car's capabilities and see a field it just removed.
     */
    fun resetToConstants() = synchronized(lock) {
        main = FidResolver.constants(FidMap.all)
        theme = FidResolver.constants(FidMap.theme)
        hybrid = FidResolver.constants(FidMap.hybrid)
        resolved = false
        base = CarProfile(
            identity = baseIdentity,
            reads = fold(main, theme),
            hybrid = hybrid,
            writes = baselineWrites,
        )
        merged = compose(derived(base))
        state.value = merged.profile
    }

    private fun mutate(transform: (CarProfile) -> CarProfile) {
        synchronized(lock) {
            base = transform(base)
            publishBase()
        }
    }

    /**
     * Recomputes the published profile from the runtime base plus every matching block, and
     * bumps the revision once per publish. The merge result carries its own revision counter
     * for blocks applied; the published revision stays the profile source's publish counter so
     * consumers still see one monotonic number regardless of how many blocks match.
     */
    private fun publishBase() {
        val next = base.copy(revision = base.revision + 1L)
        base = next
        val result = compose(derived(next))
        merged = result
        state.value = result.profile.copy(revision = next.revision)
        logBlockOutcome(next, result)
    }

    /**
     * One logcat line per change of the block outcome (applied/skipped/rejected), so the recorded
     * log shows which configuration block described this car without dumping the whole profile.
     */
    private fun logBlockOutcome(profile: CarProfile, result: CarProfileMerge.Merged) {
        val outcome = result.applied.joinToString(",") + "|" +
            result.skipped.joinToString(",") { it.id } + "|" +
            profileBlocks.rejected.joinToString(",") { it.name }
        if (outcome == loggedOutcome) return
        loggedOutcome = outcome
        Log.i(
            TAG,
            "profile: applied=${result.applied} skipped=${result.skipped.map { it.id }} " +
                "rejected=${profileBlocks.rejected.map { it.name }} ${CarProfileFormat.summary(result.profile)}",
        )
    }

    /**
     * The base profile with the capabilities its own facts imply. Blocks are applied on top,
     * so a block may add or override an optional capability; the derived subset always
     * reflects the current powertrain/reads/writes/strategies instead of going stale.
     */
    private fun derived(profile: CarProfile): CarProfile = profile.copy(
        capabilities = CarCapabilities.derive(profile.identity, profile.reads, profile.writes, profile.strategies),
    )

    private fun compose(profile: CarProfile): CarProfileMerge.Merged =
        CarProfileMerge.applyAll(profile, profileBlocks.blocks)

    /**
     * Main plus theme. Theme wins on a name collision because the theme pass exists precisely to
     * correct the fields it declares.
     */
    private fun republish() = mutate { it.copy(reads = fold(main, theme), hybrid = hybrid) }

    private companion object {

        const val TAG = "CarProfile"

        /**
         * Main plus theme.
         *
         * Only the *targets* merge. The notes and the origin stay exactly those of the main
         * pass, because they are what the `--- fid resolve ---` dump prints: the theme table was
         * always resolved and reported separately, and folding its notes into the main view would
         * change every diagnostic archive ever collected (`source=constants+theme`, one extra
         * resolved line) for no lookup benefit.
         */
        private fun fold(primary: AddressTable, secondary: AddressTable): AddressTable {
            if (secondary.fieldNames().isEmpty()) return primary
            if (primary.fieldNames().isEmpty()) return secondary
            val targets = LinkedHashMap<String, ReadTarget>()
            primary.fieldNames().forEach { targets[it] = primary.target(it) }
            secondary.fieldNames().forEach { targets[it] = secondary.target(it) }
            return AddressTable(targets, primary.notes, primary.origin)
        }
    }

    /** One line for the diagnostic dump: what the profile currently holds. */
    fun dumpState(): String =
        "reads: ${profile.reads.summary()} origin=${profile.reads.origin} " +
            "hybrid: ${profile.hybrid.summary()} writes=${profile.writes.size}"
}
