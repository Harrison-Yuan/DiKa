package com.dika.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileBlocksTest {

    private fun entry(name: String, id: String, fid: Int) = ProfileBlocks.Entry(
        name = name,
        text = """{ "id": "$id", "match": { "autoTypes": [1] }, "reads": { "gear": { "device": 1011, "fid": $fid, "transact": 5 } } }""",
    )

    @Test
    fun `parses every valid entry in input order`() {
        val loaded = ProfileBlocks.parse(listOf(entry("a.json", "a", 1), entry("b.json", "b", 2)))
        assertEquals(listOf("a", "b"), loaded.blocks.map { it.id })
        assertTrue(loaded.rejected.isEmpty())
    }

    @Test
    fun `a user block with the same id replaces the builtin block`() {
        val loaded = ProfileBlocks.parse(
            listOf(
                entry("builtin:song-pro.json", "song-pro", 1),
                entry("user:song-pro.json", "song-pro", 9),
            ),
        )
        assertEquals(1, loaded.blocks.size)
        assertEquals(9, loaded.blocks.single().reads.getValue("gear").address.fid)
        assertTrue(loaded.rejected.isEmpty())
    }

    @Test
    fun `a broken file is reported by name while its siblings still load`() {
        val loaded = ProfileBlocks.parse(
            listOf(
                ProfileBlocks.Entry("user:broken.json", """{ "id": "x", "match": {} }"""),
                ProfileBlocks.Entry("user:garbage.json", """{ not json"""),
                entry("builtin:ok.json", "ok", 3),
            ),
        )
        assertEquals(listOf("ok"), loaded.blocks.map { it.id })
        assertEquals(listOf("user:broken.json", "user:garbage.json"), loaded.rejected.map { it.name })
        assertTrue(loaded.rejected[0].reason.contains("match"))
        assertTrue(loaded.rejected[1].reason.contains("malformed JSON"))
    }
}
