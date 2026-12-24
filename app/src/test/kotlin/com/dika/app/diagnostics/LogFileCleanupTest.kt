package com.dika.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Selection rules of the recorded-log sweep. Files are real so `isFile` and `lastModified` behave as
 * they do on the device; the clock and the uploaded ledger are passed in, so no Robolectric and no
 * network are needed.
 */
class LogFileCleanupTest {

    @get:Rule val tempFolder = TemporaryFolder()

    private val now = 1_700_000_000_000L
    private val day = LogFileCleanup.RETENTION_MS

    /** A real file whose mtime is [ageMs] before [now]. */
    private fun log(name: String, ageMs: Long, bytes: Int = 8): File =
        tempFolder.newFile(name).apply {
            writeBytes(ByteArray(bytes))
            setLastModified(now - ageMs)
        }

    private fun stale(vararg files: File, uploaded: Set<String> = emptySet()) =
        LogFileCleanup.staleFiles(files.toList(), now, uploaded).map { it.name }

    // --- the one-day rule ---

    @Test
    fun `a recorded log older than a day goes and a fresh one stays`() {
        val fresh = log("dika_logs_20231114_100000.txt", 2 * 60 * 1000)
        val old = log("dika_logs_20231110_090000.txt", day + 60_000)

        assertEquals(listOf(old.name), stale(fresh, old))
    }

    @Test
    fun `a file exactly at the retention edge is still kept`() {
        val edge = log("dika_logs_20231113_090000.txt", day)

        assertTrue(stale(edge).isEmpty())
    }

    // --- uploaded files go early, but the newest one never does ---

    @Test
    fun `an uploaded log that is not the newest goes before its day is up`() {
        val uploadedOld = log("dika_logs_20231113_080000.txt", 3 * 60 * 60 * 1000)
        val newer = log("dika_logs_20231114_080000.txt", 60 * 1000)

        assertEquals(
            listOf(uploadedOld.name),
            stale(newer, uploadedOld, uploaded = setOf(uploadedOld.absolutePath)),
        )
    }

    @Test
    fun `the newest log survives even once uploaded, because it is the copy the driver hands over`() {
        val only = log("dika_logs_20231114_080000.txt", 60 * 1000)

        assertTrue(stale(only, uploaded = setOf(only.absolutePath)).isEmpty())
    }

    @Test
    fun `the shielded newest log is deleted once the shield expires`() {
        val abandoned = log("dika_logs_20231101_080000.txt", LogFileCleanup.PROTECTED_MAX_MS + 60_000)

        // Nothing newer ever arrived: an abandoned recording must not sit in Download forever.
        assertEquals(listOf(abandoned.name), stale(abandoned))
    }

    // --- families are protected independently ---

    @Test
    fun `the newest-file shield is scoped to its own family`() {
        val uploadedOld = log("dika_logs_20231113_070000.txt", 5 * 60 * 60 * 1000)
        val newestLog = log("dika_logs_20231114_080000.txt", 60_000)
        // The newest file overall, but a different family: it must not shield an uploaded log.
        val freshFid = log("dika_fidrec_20231114_090000.txt", 30_000)

        assertEquals(
            listOf(uploadedOld.name),
            stale(newestLog, uploadedOld, freshFid, uploaded = setOf(uploadedOld.absolutePath)),
        )
    }

    @Test
    fun `each family keeps its own newest`() {
        val oldLog = log("dika_logs_20231110_080000.txt", day + 60_000)
        val newLog = log("dika_logs_20231114_080000.txt", 60_000)
        val oldFid = log("dika_fidrec_20231109_080000.txt", day + 60_000)
        val newFid = log("dika_fidrec_20231114_070000.txt", 60_000)

        assertEquals(listOf(oldLog.name, oldFid.name).sorted(), stale(newLog, newFid, oldLog, oldFid).sorted())
    }

    // --- only files this app generated are candidates ---

    @Test
    fun `a foreign download is never touched no matter how old`() {
        val pdf = log("trip-plan.pdf", day * 40, bytes = 4096)
        val someoneElses = log("dika_backup_20231101.zip", day * 40)
        val ourOwn = log("dika_logs_20231101_080000.txt", day * 40)

        assertEquals(listOf(ourOwn.name), stale(pdf, someoneElses, ourOwn))
    }

    @Test
    fun `a directory named like a log is not deleted`() {
        val dir = File(tempFolder.root, "dika_logs_20231101_080000.txt").apply { mkdir() }

        // Deleting a folder the user made by that name would be far worse than leaving it.
        assertTrue(stale(dir).isEmpty())
        assertTrue(dir.exists())
    }

    @Test
    fun `a non-txt file under an owned prefix is left alone`() {
        val other = log("dika_logs_notes.md", day * 10)

        assertTrue(stale(other).isEmpty())
    }
}
