package com.dika.app.car

import android.content.Context
import android.util.Log
import com.dika.car.ProfileBlocks
import java.io.IOException

/**
 * Loads the configuration blocks this car can be described by.
 *
 * Two sources, in increasing precedence:
 *  1. `assets/profiles/` — JSON blocks shipped with the app;
 *  2. `<external files dir>/profiles/` — owner-supplied JSON blocks (same `id` replaces the
 *     built-in one), so a new head unit or a moved address does not need a new app build.
 *
 * Only IO lives here; parsing and duplicate-id resolution are [ProfileBlocks.parse].
 */
class ProfileBlockLoader(private val context: Context) {

    fun load(): ProfileBlocks.Loaded {
        val rejections = mutableListOf<ProfileBlocks.Rejected>()
        val entries = assetEntries(rejections) + userEntries(rejections)
        val parsed = ProfileBlocks.parse(entries)
        val loaded = ProfileBlocks.Loaded(parsed.blocks, rejections + parsed.rejected)
        Log.i(
            TAG,
            "profile blocks: loaded=${loaded.blocks.map { it.id }} rejected=${loaded.rejected.map { it.name }}",
        )
        return loaded
    }

    private fun assetEntries(rejections: MutableList<ProfileBlocks.Rejected>): List<ProfileBlocks.Entry> {
        val names = runCatching { context.assets.list(ASSET_DIR)?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .filter { it.endsWith(JSON_SUFFIX) }
            .sorted()
        return names.mapNotNull { name ->
            val source = "builtin:$name"
            try {
                val text = context.assets.open("$ASSET_DIR/$name").bufferedReader().use { it.readText() }
                ProfileBlocks.Entry(source, text)
            } catch (e: IOException) {
                rejections += ProfileBlocks.Rejected(source, "unreadable: ${e.message ?: e.javaClass.simpleName}")
                null
            }
        }
    }

    private fun userEntries(rejections: MutableList<ProfileBlocks.Rejected>): List<ProfileBlocks.Entry> {
        val dir = context.getExternalFilesDir(null)?.resolve(USER_DIR) ?: return emptyList()
        val files = runCatching { dir.listFiles()?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .filter { it.isFile && it.name.endsWith(JSON_SUFFIX) }
            .sortedBy { it.name }
        return files.mapNotNull { file ->
            val source = "user:${file.name}"
            try {
                ProfileBlocks.Entry(source, file.readText())
            } catch (e: IOException) {
                rejections += ProfileBlocks.Rejected(source, "unreadable: ${e.message ?: e.javaClass.simpleName}")
                null
            }
        }
    }

    companion object {
        const val TAG = "ProfileBlocks"
        const val ASSET_DIR = "profiles"
        const val USER_DIR = "profiles"
        private const val JSON_SUFFIX = ".json"
    }
}
