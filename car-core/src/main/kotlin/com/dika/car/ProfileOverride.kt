package com.dika.car

import org.json.JSONArray
import org.json.JSONObject

/**
 * A per-model configuration block: data that describes one head unit, shipped built-in and
 * overridable by the owner without touching core code.
 *
 * This is the extension point the project was missing. Supporting a car whose firmware moves
 * an address, lacks a capability, or needs a different control mechanism used to mean editing
 * a Kotlin table in the native stack. It now means adding one JSON block:
 *
 * ```json
 * {
 *   "id": "song-pro-dmi",
 *   "match": { "autoTypes": [162, 173, 243, 330] },
 *   "capabilities": { "add": ["WINDOW_METHOD_CHANNEL"], "remove": ["WINDOW_FID_POSITION"] },
 *   "strategies": { "windows": "METHOD_AREA" },
 *   "reads": { "mileage": { "device": 1014, "fid": 86357, "transact": 5, "scale": 1.0 } },
 *   "writes": [ { "action": "window_rear_left", "device": 1000, "writeFid": 123, "validated": true } ]
 * }
 * ```
 *
 * Everything is optional except `id` and `match`. Parsing is strict on purpose: a typo in an
 * owner-supplied block must be reported as a named error and never silently dropped, because
 * the failure mode of a wrong address is the app writing something the driver did not ask for.
 */
data class ProfileOverride(
    val id: String,
    val match: Match,
    val priority: Int = 0,
    val capabilitiesToAdd: Set<Capability> = emptySet(),
    val capabilitiesToRemove: Set<Capability> = emptySet(),
    val windowStrategy: WindowStrategy? = null,
    val windowEncoding: WindowStateEncoding? = null,
    val tpmsStrategy: TpmsSourceStrategy? = null,
    val seatHeatStrategy: SeatHeatStrategy? = null,
    val hvCurrentStrategy: HvCurrentStrategy? = null,
    /** Read fields pinned by address, replacing whatever the probe resolved. */
    val reads: Map<String, ReadTarget> = emptyMap(),
    /** Read fields this car genuinely does not have; the resolver drops them. */
    val readsToRemove: Set<String> = emptySet(),
    val writes: List<WriteAction> = emptyList(),
    val notes: String = "",
) {

    /** A block that could not be trusted, with a message naming exactly what was wrong. */
    class Invalid(reason: String) : IllegalArgumentException("car profile override: $reason")

    /**
     * Which cars a block applies to.
     *
     * Every criterion a block declares must match; values inside one list are alternatives
     * (any of the listed autoTypes, any of the listed prefixes). The model axis (`autoTypes`)
     * and the firmware axis (`fingerprints` / `fingerprintPrefixes`) are independent layers:
     * a block that names only a model applies to that model on any head unit, while a block
     * that names both applies only to that combination — the shape a quirk needs when one
     * model ships several head-unit generations.
     */
    data class Match(
        val autoTypes: Set<Int> = emptySet(),
        /** Exact `Build.FINGERPRINT` values. */
        val fingerprints: Set<String> = emptySet(),
        /** Prefix match, for a firmware family. */
        val fingerprintPrefixes: Set<String> = emptySet(),
        val powertrain: Powertrain? = null,
    ) {
        fun appliesTo(identity: CarIdentity): Boolean {
            if (autoTypes.isNotEmpty() && identity.autoType !in autoTypes) return false
            if (fingerprints.isNotEmpty() && identity.firmwareFingerprint !in fingerprints) return false
            if (fingerprintPrefixes.isNotEmpty()) {
                val firmware = identity.firmwareFingerprint
                if (firmware.isBlank() || fingerprintPrefixes.none { firmware.startsWith(it) }) return false
            }
            if (powertrain != null && identity.powertrain != powertrain) return false
            return !isEmpty
        }

        val isEmpty: Boolean
            get() = autoTypes.isEmpty() && fingerprints.isEmpty() &&
                fingerprintPrefixes.isEmpty() && powertrain == null
    }

    companion object {

        fun parse(text: String): ProfileOverride = parse(JSONObject(text))

        fun parse(json: JSONObject): ProfileOverride {
            val id = json.optString("id").takeIf { it.isNotBlank() }
                ?: throw Invalid("missing required \"id\"")
            val knownKeys = setOf("id", "match", "priority", "capabilities", "strategies", "reads", "writes", "notes")
            val unknown = json.keys().asSequence().toSet() - knownKeys
            if (unknown.isNotEmpty()) throw Invalid("$id: unknown top-level keys ${unknown.sorted()}")

            val matchObject = json.optJSONObject("match")
                ?: throw Invalid("$id: missing required \"match\" (an unconditioned block would apply to every car)")
            val match = parseMatch(id, matchObject)

            val capabilities = json.optJSONObject("capabilities")
            val strategies = json.optJSONObject("strategies")
            val unknownStrategies = strategies?.keys()?.asSequence()?.toSet()
                ?.minus(setOf("windows", "windowEncoding", "tpms", "seatHeat", "hvCurrent"))
            if (!unknownStrategies.isNullOrEmpty()) {
                throw Invalid("$id: unknown \"strategies\" keys ${unknownStrategies.sorted()}")
            }
            val (pinnedReads, removedReads) = parseReads(id, json.optJSONObject("reads"))

            return ProfileOverride(
                id = id,
                match = match,
                priority = json.optInt("priority", 0),
                capabilitiesToAdd = parseCapabilities(id, "add", capabilities?.optJSONArray("add")),
                capabilitiesToRemove = parseCapabilities(id, "remove", capabilities?.optJSONArray("remove")),
                windowStrategy = parseStrategy(id, "windows", strategies, WindowStrategy.entries),
                windowEncoding = parseStrategy(id, "windowEncoding", strategies, WindowStateEncoding.entries),
                tpmsStrategy = parseStrategy(id, "tpms", strategies, TpmsSourceStrategy.entries),
                seatHeatStrategy = parseStrategy(id, "seatHeat", strategies, SeatHeatStrategy.entries),
                hvCurrentStrategy = parseStrategy(id, "hvCurrent", strategies, HvCurrentStrategy.entries),
                reads = pinnedReads,
                readsToRemove = removedReads,
                writes = parseWrites(id, json.optJSONArray("writes")),
                notes = json.optString("notes"),
            )
        }

        private fun parseMatch(id: String, json: JSONObject): Match {
            val known = setOf("autoTypes", "fingerprints", "fingerprintPrefixes", "powertrain")
            val unknown = json.keys().asSequence().toSet() - known
            if (unknown.isNotEmpty()) throw Invalid("$id: unknown \"match\" keys ${unknown.sorted()}")

            val powertrainName = json.optString("powertrain").takeIf { it.isNotBlank() }
            val match = Match(
                autoTypes = json.optJSONArray("autoTypes").intSet(id, "match.autoTypes"),
                fingerprints = json.optJSONArray("fingerprints").stringSet(),
                fingerprintPrefixes = json.optJSONArray("fingerprintPrefixes").stringSet(),
                powertrain = powertrainName?.let {
                    runCatching { Powertrain.valueOf(it.uppercase()) }.getOrElse {
                        throw Invalid("$id: unknown powertrain \"$it\", expected one of ${Powertrain.entries.map { e -> e.name }}")
                    }
                },
            )
            if (match.isEmpty) throw Invalid("$id: \"match\" declares no criteria, refusing to apply it to all cars")
            return match
        }

        private fun parseCapabilities(id: String, field: String, array: JSONArray?): Set<Capability> {
            if (array == null) return emptySet()
            return array.stringSet().map { name ->
                runCatching { Capability.valueOf(name.uppercase()) }.getOrElse {
                    throw Invalid("$id: capabilities.$field names unknown capability \"$name\"")
                }
            }.toSet()
        }

        private fun <T : Enum<T>> parseStrategy(
            id: String,
            field: String,
            strategies: JSONObject?,
            entries: List<T>,
        ): T? {
            val name = strategies?.optString(field)?.takeIf { it.isNotBlank() } ?: return null
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: throw Invalid("$id: strategies.$field has unknown value \"$name\", expected one of ${entries.map { e -> e.name }}")
        }

        /**
         * Splits the `reads` object into pinned targets and `{"remove": true}` markers, and
         * rejects any mixture of the two on one field.
         */
        private fun parseReads(id: String, json: JSONObject?): Pair<Map<String, ReadTarget>, Set<String>> {
            if (json == null) return emptyMap<String, ReadTarget>() to emptySet()
            val pinned = LinkedHashMap<String, ReadTarget>()
            val removed = LinkedHashSet<String>()
            for (field in json.keys().asSequence().sorted()) {
                val value = json.optJSONObject(field)
                    ?: throw Invalid("$id: reads.$field must be an object with device/fid/transact, or {\"remove\": true}")
                val unknown = value.keys().asSequence().toSet() - setOf("device", "fid", "transact", "scale", "remove")
                if (unknown.isNotEmpty()) throw Invalid("$id: reads.$field has unknown keys ${unknown.sorted()}")
                if (value.optBoolean("remove", false)) {
                    if (value.has("device") || value.has("fid")) {
                        throw Invalid("$id: reads.$field sets remove=true together with an address")
                    }
                    removed += field
                    continue
                }
                val transact = value.optInt("transact", -1)
                if (transact != 5 && transact != 7) {
                    throw Invalid("$id: reads.$field.transact must be 5 (int) or 7 (float)")
                }
                pinned[field] = ReadTarget(
                    field = field,
                    address = FidAddress(
                        device = value.requireInt(id, "reads.$field.device"),
                        fid = value.requireInt(id, "reads.$field.fid"),
                    ),
                    transact = transact,
                    scale = value.optDouble("scale", 1.0),
                )
            }
            return pinned to removed
        }

        private fun parseWrites(id: String, array: JSONArray?): List<WriteAction> {
            if (array == null) return emptyList()
            return (0 until array.length()).map { index ->
                val value = array.optJSONObject(index)
                    ?: throw Invalid("$id: writes[$index] must be an object")
                val known = setOf("action", "device", "writeFid", "readbackFid", "valueMin", "valueMax", "category", "validated")
                val unknown = value.keys().asSequence().toSet() - known
                if (unknown.isNotEmpty()) throw Invalid("$id: writes[$index] has unknown keys ${unknown.sorted()}")
                val actionName = value.optString("action").takeIf { it.isNotBlank() }
                    ?: throw Invalid("$id: writes[$index] is missing \"action\"")
                val device = value.requireInt(id, "writes[$index].device")
                val writeFid = value.requireInt(id, "writes[$index].writeFid")
                val valueMin = value.optInt("valueMin", 0)
                val valueMax = value.optInt("valueMax", 0)
                // Enforced again when the WriteTable is built; rejected here too so the error
                // names the block that caused it rather than only saying "dropped".
                if (WritePolicy.isBanned(device, writeFid)) {
                    throw Invalid("$id: writes[$index] \"$actionName\" targets forbidden device $device, see FORBIDDEN_WRITE_DEVICES")
                }
                if (!WritePolicy.valuesAllowed(device, writeFid, valueMin, valueMax)) {
                    throw Invalid(
                        "$id: writes[$index] \"$actionName\" value [$valueMin..$valueMax] is not allowed on " +
                            "device $device fid $writeFid, see WritePolicy.RESTRICTED_VALUES",
                    )
                }
                val readbackFid = value.optInt("readbackFid", 0).takeIf { it != 0 }
                WriteAction(
                    actionName = actionName,
                    address = FidAddress(device, writeFid),
                    readback = readbackFid?.let { FidAddress(device, it) },
                    valueMin = valueMin,
                    valueMax = valueMax,
                    category = value.optString("category"),
                    validated = value.optBoolean("validated", false),
                    source = "override:$id",
                )
            }
        }

        private fun JSONArray?.intSet(id: String, path: String): Set<Int> {
            if (this == null) return emptySet()
            return (0 until length()).map { index ->
                (opt(index) as? Number)?.toInt()
                    ?: throw Invalid("$id: $path[$index] must be a number")
            }.toSet()
        }

        private fun JSONArray?.stringSet(): Set<String> {
            if (this == null) return emptySet()
            return (0 until length()).map { optString(it) }.filter { it.isNotBlank() }.toSet()
        }

        private fun JSONObject.requireInt(id: String, path: String): Int {
            val key = path.substringAfterLast('.')
            if (!has(key)) throw Invalid("$id: $path is required")
            return (opt(key) as? Number)?.toInt()
                ?: throw Invalid("$id: $path must be a number, got ${opt(key)}")
        }
    }
}
