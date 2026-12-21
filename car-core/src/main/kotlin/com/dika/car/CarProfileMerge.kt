package com.dika.car

/**
 * Combines a resolved base profile with the configuration blocks that apply to this car.
 *
 * The order matters and is the whole point: a block is an assertion about a specific head
 * unit, so it wins over what the generic probe guessed. Blocks are applied in ascending
 * [ProfileOverride.priority], so a broad family block can be narrowed by a firmware-specific
 * one without either of them knowing about the other.
 *
 * Merge is total rather than partial for reads: a pinned field replaces its [ReadTarget]
 * wholesale (device, fid, transact and scale together). Half-overriding an address — a new
 * fid with the old transact — is the kind of combination nobody has ever tested on a real
 * car, so the schema does not allow it.
 */
object CarProfileMerge {

    /** Why a block was not applied, or was only partly applied. */
    data class Skip(val id: String, val reason: String)

    /** The merged profile plus everything that was dropped, for the diagnostic dump. */
    data class Merged(val profile: CarProfile, val applied: List<String>, val skipped: List<Skip>)

    fun applyAll(base: CarProfile, blocks: List<ProfileOverride>): Merged {
        val ordered = blocks.sortedBy { it.priority }
        val applied = mutableListOf<String>()
        val skipped = mutableListOf<Skip>()
        var profile = base
        for (block in ordered) {
            if (!block.match.appliesTo(profile.identity)) {
                skipped += Skip(block.id, "does not match ${profile.identity.autoType}/${profile.identity.firmwareFingerprint}")
                continue
            }
            profile = apply(profile, block)
            applied += block.id
        }
        return Merged(profile, applied, skipped)
    }

    fun apply(base: CarProfile, block: ProfileOverride): CarProfile {
        val readTargets = LinkedHashMap(base.reads.fieldNames().associateWith { base.reads.target(it) })
        val notes = base.reads.notes.toMutableList()

        for (field in block.readsToRemove) {
            val previous = readTargets.remove(field) ?: continue
            notes += AddressNote(
                field = field,
                symbol = previous.field,
                constant = previous.address,
                used = previous.address,
                candidate = null,
                source = AddressSource.OVERRIDE,
                reason = "removed by ${block.id}",
            )
        }
        for ((field, target) in block.reads) {
            val previous = readTargets[field]
            readTargets[field] = target
            notes += AddressNote(
                field = field,
                symbol = previous?.field,
                constant = previous?.address ?: target.address,
                used = target.address,
                candidate = previous?.address,
                source = AddressSource.OVERRIDE,
                reason = "pinned by ${block.id}",
            )
        }
        val strategies = base.strategies.copy(
            windows = block.windowStrategy ?: base.strategies.windows,
            windowEncoding = block.windowEncoding ?: base.strategies.windowEncoding,
            tpms = block.tpmsStrategy ?: base.strategies.tpms,
            seatHeat = block.seatHeatStrategy ?: base.strategies.seatHeat,
            hvCurrent = block.hvCurrentStrategy ?: base.strategies.hvCurrent,
        )
        // "No usable pressure source" means pressures must not be polled at all, not merely
        // displayed as absent: drop the tyre targets so the poll never asks for them.
        if (strategies.tpms == TpmsSourceStrategy.UNAVAILABLE) {
            dropTyrePressures(readTargets, notes, block.id)
        }
        val reads = AddressTable(readTargets, notes, "${base.reads.origin}+${block.id}")

        val droppedWrites = mutableListOf<Pair<WriteAction, Int>>()
        val writes = WriteTable.build(
            base.writes.entries.filterNot { entry -> block.writes.any { it.actionName == entry.actionName } } + block.writes,
            rejected = { action, _ -> droppedWrites += action to action.address.device },
        )

        var capabilities = base.capabilities - block.capabilitiesToRemove + block.capabilitiesToAdd

        // A capability that contradicts what the car can address is a configuration bug, and
        // fixing it here keeps every consumer from having to re-derive the same guard.
        if (!reads.supports("speed")) {
            capabilities = capabilities - Capability.DRIVE_MODE
        }
        // Window capability and window strategy are one fact: never leave the pair contradicting.
        capabilities = (capabilities - WINDOW_CAPABILITIES) +
            CarCapabilities.windowCapabilities(strategies.windows, reads)

        return base.copy(
            identity = base.identity.copy(
                overrideId = listOfNotNull(base.identity.overrideId, block.id).joinToString(","),
            ),
            reads = reads,
            writes = writes,
            capabilities = capabilities,
            strategies = strategies,
            revision = base.revision + 1,
        )
    }

    private val TYRE_PRESSURE_FIELDS = setOf("tirePressFL", "tirePressFR", "tirePressRL", "tirePressRR")

    private val WINDOW_CAPABILITIES = setOf(Capability.WINDOW_FID_POSITION, Capability.WINDOW_METHOD_CHANNEL)

    private fun dropTyrePressures(
        readTargets: LinkedHashMap<String, ReadTarget>,
        notes: MutableList<AddressNote>,
        blockId: String,
    ) {
        for (field in TYRE_PRESSURE_FIELDS) {
            val previous = readTargets.remove(field) ?: continue
            notes += AddressNote(
                field = field,
                symbol = previous.field,
                constant = previous.address,
                used = previous.address,
                candidate = null,
                source = AddressSource.OVERRIDE,
                reason = "tpms unavailable by $blockId",
            )
        }
    }
}
