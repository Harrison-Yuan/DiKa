package com.dika.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogcatWindowTest {

    /**
     * The boot report's logcat window had to be split in two. On Song Pro RAGJ76 (2026-12-23) the wake
     * spotter killed three processes in a row, and every boot report that followed carried only the new
     * pid's start-up chatter: one filtered window of 40 lines, taken a second after the death, is filled
     * by the restart before the `F libc` line that names the signal reaches it.
     */
    @Test fun `native fatal lines survive a restarted process flooding the window`() {
        val fatal = "12-23 23:32:29.001 F/libc    ( 8640): Fatal signal 11 (SIGSEGV), code 1, tid 8640"
        // The wake loop's own last words, which name no package and are only findable by pid.
        val ours = List(LogcatWindow.APP_TAIL_LINES + 20) {
            "12-23 23:32:28.${(it % 1000).toString().padStart(3, '0')} I/WakeWord( 8640): wake: frame ${"%04d".format(it)}"
        }
        // What the fresh process writes in the same second: not ours, and not what the report is for.
        val noise = List(60) { "12-23 23:32:30.$it D/WindowManager( 1582): debug_draw addWindow $it" }

        val kept = LogcatWindow.lines((noise + fatal + noise + ours + noise).asSequence(), pid = 8640)

        assertTrue("the fatal line came first: ${kept.first()}", kept.first().contains("Fatal signal"))
        assertEquals(1, kept.count { "Fatal signal" in it })
        assertEquals(LogcatWindow.APP_TAIL_LINES, kept.count { "I/WakeWord" in it })
        assertEquals(0, kept.count { "debug_draw" in it })
    }

    /** The wake loop's own last words name no package, so only the id column of the dead process finds them. */
    @Test fun `the dead process speaks through its id column`() {
        val lines = listOf(
            "12-23 23:32:27.042 I/WakeWord( 8640): wake: spotter build start phrase=name-11c0b7 mode=asset",
            "12-23 23:32:27.100 I/SomeOtherApp( 9999): nothing to see here",
            "12-23 23:32:28.564 I/NluParser( 8640): dictionary loaded (zh): templates=196",
            "12-23 23:32:29.012 I/ActivityManager( 1582): Process com.dika.app (pid 8640) has died: fore TOP",
            "12-23 23:32:29.200 E/AndroidRuntime( 8640): FATAL EXCEPTION: main",
        )

        val kept = LogcatWindow.lines(lines.asSequence(), pid = 8640)

        assertEquals(
            listOf(
                "12-23 23:32:29.200 E/AndroidRuntime( 8640): FATAL EXCEPTION: main",
                "12-23 23:32:27.042 I/WakeWord( 8640): wake: spotter build start phrase=name-11c0b7 mode=asset",
                "12-23 23:32:28.564 I/NluParser( 8640): dictionary loaded (zh): templates=196",
                "12-23 23:32:29.012 I/ActivityManager( 1582): Process com.dika.app (pid 8640) has died: fore TOP",
            ),
            kept,
        )
    }

    @Test fun `the pid column is the five characters logcat prints`() {
        assertEquals("( 8640)", LogcatWindow.pidTag(8640))
        assertEquals("(12345)", LogcatWindow.pidTag(12345))
        assertFalse("an unstamped pid matches nothing", LogcatWindow.isOurLine("I/WakeWord( 8640): wake: hit", 0))
    }

    @Test fun `the oldest fatal lines give way to the newest ones`() {
        val lines = (1..20).map { "F DEBUG   (  684): frame $it" }

        val kept = LogcatWindow.lines(lines.asSequence())

        assertEquals(lines.takeLast(LogcatWindow.FATAL_TAIL_LINES), kept)
    }

    /**
     * A window command leaves this process for the helper daemon, so neither the dead app's pid nor the
     * "dika" package names the line that explains the refusal. Without a third bucket the report can only
     * ever show our own side of a conversation whose other half is the actual answer.
     */
    @Test fun `the helper daemon's rejection survives a window that never held our pid`() {
        val refusal = "12-24 08:11:02.318 E/bydauto (  684): write fid=0x102f rejected: vehicle state 3"
        val ours = "12-24 08:11:02.400 W/VehicleApiImpl( 8640): doWrite: action=window_open helper.write returned false"

        val kept = LogcatWindow.lines(listOf(refusal, ours).asSequence(), pid = 8640)

        assertTrue("domain line dropped: $kept", refusal in kept)
        assertTrue(ours in kept)
        // The domain slice is read before our own tail, so the service's reason is not the last thing.
        assertTrue(kept.indexOf(refusal) < kept.indexOf(ours))
    }

    /** A line that is both ours and a domain tag must not occupy both buckets: the report is a few KB. */
    @Test fun `our own audio line is not counted twice`() {
        val line = "12-24 08:11:02.318 E/AudioTrack( 8640): getNextWritingBuffer failed"

        val kept = LogcatWindow.lines(listOf(line).asSequence(), pid = 8640)

        assertEquals(1, kept.count { it == line })
        assertEquals(1, kept.size)
    }

    @Test fun `the oldest domain lines give way to the newest ones`() {
        val lines = (1..LogcatWindow.DOMAIN_TAIL_LINES + 10).map {
            "12-24 08:11:02.$it I/HelperClient(  684): rpc write seq $it"
        }

        val kept = LogcatWindow.lines(lines.asSequence(), domainKeep = LogcatWindow.DOMAIN_TAIL_LINES)

        assertEquals(lines.takeLast(LogcatWindow.DOMAIN_TAIL_LINES), kept.filter { "rpc write" in it })
    }

    /** The domain tags are a deliberate list, not a "everything that is not us" rule: WindowManager and
     *  ResourcesManager are exactly what filled the 2026-12-23 window with useless lines. */
    @Test fun `ordinary framework chatter is not a fault domain`() {
        assertFalse(LogcatWindow.isDomainLine("D/WindowManager( 1582): debug_draw addWindow 3"))
        assertFalse(LogcatWindow.isDomainLine("I/ResourcesManager( 1582): load overlay"))
        assertTrue(LogcatWindow.isDomainLine("W/AudioFlinger(  700): bad frame count"))
    }

    /** A full ring dump held the spotter build for 14-20 s on the 2026-12 fleet; a bounded capture asks
     *  logcat for its tail only, while the boot report keeps the complete dump. */
    @Test fun `a bounded capture asks logcat for its tail only`() {
        assertEquals(listOf("logcat", "-d", "-v", "time"), LogcatWindow.logcatCommand(tailLines = 0))
        assertEquals(
            listOf("logcat", "-d", "-v", "time", "-t", "400"),
            LogcatWindow.logcatCommand(tailLines = 400),
        )
    }
}
