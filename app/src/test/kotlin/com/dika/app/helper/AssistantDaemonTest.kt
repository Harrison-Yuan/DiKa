package com.dika.app.helper

import com.dika.app.data.vehicle.NativeAssistant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The daemon side of the wake takeover: which packages it may ever name, what it gates success on, and
 * that a package name only ever travels as argv, never inside the shell script.
 */
class AssistantDaemonTest {

    private val family = listOf(
        NativeAssistant.AUTOVOICE,
        NativeAssistant.AUTOVOICE_ENGINE,
        NativeAssistant.AUTOVOICE_TTS,
        NativeAssistant.VRASSISTANT,
    )

    @Test fun `a system-uid assistant is never hot-disabled, restore stays allowed`() {
        assertFalse(hotDisableAllowed(hidden = true, systemUid = true))
        assertTrue(hotDisableAllowed(hidden = true, systemUid = false))
        // restore (hidden=false) is safe either way — a left-disabled car must come back
        assertTrue(hotDisableAllowed(hidden = false, systemUid = true))
    }

    @Test fun `kill stops the launcher and the wake engine, not only the launcher`() {
        val stopped = mutableListOf<String>()

        val ok = killAssistantFamily(stop = { pkg, _ -> stopped.add(pkg) })

        assertTrue(ok)
        assertEquals(family, stopped)
    }

    @Test fun `a missing tts or vrassistant never fails the kill`() {
        val ok = killAssistantFamily(stop = { pkg, _ ->
            if (pkg == NativeAssistant.AUTOVOICE_TTS || pkg == NativeAssistant.VRASSISTANT) {
                error("Package $pkg not installed")
            }
        })

        assertTrue(ok)
    }

    @Test fun `the wake engine surviving is a failed kill`() {
        // Half a killed assistant is an assistant that still answers its own wake word over ours,
        // which is the one state the takeover is not allowed to leave behind.
        val ok = killAssistantFamily(stop = { pkg, _ ->
            if (pkg != NativeAssistant.AUTOVOICE) error("not running")
        })

        assertFalse(ok)
    }

    // ATTO3 / DiLink 3.0 (car log 2026-12-19): the wake engine is NOT installed there. The throwing
    // force-stop of the absent package used to fail the whole takeover and kept DiKa's wake word
    // silent — exactly the firmware the feature shipped for. Absent siblings gate nothing.
    // Song Pro DM-i (car log 2026-12-19): com.byd.autovoice runs there as android.uid.system
    // (appid=1000), and every explicit force-stop of it took DiKa's own process down ~2 s later.
    // A system-uid sibling is disabled (TX_SET_APP_HIDDEN did that already), never killed.
    @Test fun `a system-uid launcher is never force-stopped and does not fail the kill`() {
        val stopped = mutableListOf<String>()

        val ok = killAssistantFamily(
            stop = { pkg, _ -> stopped.add(pkg) },
            systemUid = { it == NativeAssistant.AUTOVOICE },
        )

        assertTrue(ok)
        assertEquals(
            listOf(NativeAssistant.AUTOVOICE_ENGINE, NativeAssistant.AUTOVOICE_TTS, NativeAssistant.VRASSISTANT),
            stopped,
        )
    }

    @Test fun `a system-uid engine is skipped even when killing it would throw`() {
        val stopped = mutableListOf<String>()

        val ok = killAssistantFamily(
            stop = { pkg, _ ->
                stopped.add(pkg)
                if (pkg == NativeAssistant.AUTOVOICE_ENGINE) error("would take us down")
            },
            systemUid = { it == NativeAssistant.AUTOVOICE_ENGINE },
        )

        assertTrue(ok)
        assertFalse(NativeAssistant.AUTOVOICE_ENGINE in stopped)
    }

    @Test fun `an engine that is not installed does not fail the kill`() {
        val ok = killAssistantFamily(
            stop = { pkg, _ ->
                if (pkg != NativeAssistant.AUTOVOICE) error("Package $pkg not installed")
            },
            installed = { it != NativeAssistant.AUTOVOICE_ENGINE },
        )

        assertTrue(ok)
    }

    @Test fun `an installed engine still has to die for the kill to count`() {
        val ok = killAssistantFamily(
            stop = { pkg, _ -> if (pkg != NativeAssistant.AUTOVOICE) error("not running") },
            installed = { true },
        )

        assertFalse(ok)
    }

    @Test fun `an engine that is not installed does not fail the restore`() {
        val ok = restoreAssistantFamily(
            exec = { _, pkg -> if (pkg == NativeAssistant.AUTOVOICE_ENGINE) 1 else 0 },
            installed = { it != NativeAssistant.AUTOVOICE_ENGINE },
        )

        assertTrue(ok)
    }

    @Test fun `restore enables the whole family so the stock voice can start again`() {
        val seen = mutableListOf<Pair<String, String>>()

        val ok = restoreAssistantFamily(exec = { script, pkg -> seen.add(script to pkg); 0 })

        assertTrue(ok)
        assertEquals(family, seen.map { it.second })
    }

    @Test fun `restore passes every package as argv, never inside the script`() {
        val seen = mutableListOf<String>()

        restoreAssistantFamily(exec = { script, _ -> seen.add(script); 0 })

        assertEquals(4, seen.size)
        // An interpolated package would make the shell re-parse whatever a caller managed to name.
        seen.forEach { script ->
            assertTrue("script has no argv placeholder: $script", "\$1" in script)
            assertFalse("script interpolates a package: $script", "com.byd" in script)
        }
    }

    @Test fun `a launcher pm cannot enable fails the restore`() {
        val ok = restoreAssistantFamily(exec = { _, pkg -> if (pkg == NativeAssistant.AUTOVOICE) 1 else 0 })

        assertFalse(ok)
    }

    @Test fun `one throwing enable does not skip the rest of the family`() {
        val seen = mutableListOf<String>()

        val ok = restoreAssistantFamily(exec = { _, pkg ->
            seen.add(pkg)
            if (pkg == NativeAssistant.AUTOVOICE) error("sh unavailable") else 0
        })

        assertFalse(ok)
        assertEquals(family, seen)
    }

    @Test fun `the guard restores the assistant once the client dies`() {
        var restored = 0

        val ok = restoreGuardedAssistant { restored++; true }

        assertTrue(ok)
        assertEquals(1, restored)
    }

    @Test fun `a guard whose restore throws never escapes the death callback`() {
        // Throwing out of a binder death recipient would kill the daemon process, and with it the
        // vehicle-side channel every other feature depends on.
        val ok = restoreGuardedAssistant { error("sh unavailable") }

        assertFalse(ok)
    }
}
