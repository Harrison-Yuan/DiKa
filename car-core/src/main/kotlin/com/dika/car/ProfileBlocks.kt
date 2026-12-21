package com.dika.car

import org.json.JSONException

/**
 * Parses the owner-visible configuration block files into [ProfileOverride]s.
 *
 * The loader keeps IO out of this layer: the app hands in named texts (built-in assets first,
 * then the user directory) and gets back the blocks in force plus a named reason for each file
 * that was refused. A bad block is never skipped silently — the diagnostic dump prints every
 * refusal, because a typo in an override is otherwise invisible until the wrong address writes
 * something.
 *
 * A later entry with the same `id` replaces the earlier one, which is how an owner-supplied
 * block overrides a built-in block of the same name.
 */
object ProfileBlocks {

    data class Entry(val name: String, val text: String)

    data class Rejected(val name: String, val reason: String)

    data class Loaded(
        /** Blocks in force, in the order they were first declared. */
        val blocks: List<ProfileOverride>,
        /** Files that could not be trusted, with the parser's reason. */
        val rejected: List<Rejected>,
    ) {
        companion object {
            val EMPTY = Loaded(emptyList(), emptyList())
        }
    }

    fun parse(entries: List<Entry>): Loaded {
        val byId = LinkedHashMap<String, ProfileOverride>()
        val rejected = mutableListOf<Rejected>()
        for (entry in entries) {
            val block = try {
                ProfileOverride.parse(entry.text)
            } catch (e: ProfileOverride.Invalid) {
                rejected += Rejected(entry.name, e.message ?: "invalid block")
                continue
            } catch (e: JSONException) {
                rejected += Rejected(entry.name, "malformed JSON: ${e.message ?: "syntax error"}")
                continue
            }
            byId.remove(block.id)
            byId[block.id] = block
        }
        return Loaded(byId.values.toList(), rejected)
    }
}
