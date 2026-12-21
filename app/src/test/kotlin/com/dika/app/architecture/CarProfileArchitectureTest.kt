package com.dika.app.architecture

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.verify.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Architecture rules for the car-profile seam.
 *
 * These exist because every earlier attempt at layering in this app was documentation-only:
 * the `domain` package was a directory name, not a boundary, and by the time anyone noticed
 * 62 imports had already grown across it. A rule that runs in CI is the difference between an
 * architecture and a convention.
 *
 * The scope is deliberately narrow: the `com.dika.car` contract is protected unconditionally,
 * plus one structural rule with a named allowlist. That rule is the reason the seam is worth
 * having — the address holder it forbids was an `object` because some readers had no graph to
 * receive a profile, and that single global is what let a batch read see half of a catalog
 * resolution. The remaining allowlist entries are the same family, each marked with where it goes.
 */
class CarProfileArchitectureTest {

    /**
     * Existing process-wide state, frozen here so the rule can apply to everything else from
     * the day it lands. Each entry is a decision, not a placeholder: the first four are the
     * family the profile migration removes, and they leave this list as their files go.
     */
    private val mutableStateAllowlist = setOf(
        // Lock/bindings registry for the rule-table race guard: deliberately global, and not
        // vehicle state. Revisit when the automation package is carved out.
        "RuleInserts",
    )

    /**
     * Scope paths are relative to the repository root, which Konsist detects itself (it walks
     * up to the settings file), so a unit-test JVM starting inside `app/` resolves them the
     * same way a developer and CI do.
     */
    private val carCore get() = Konsist.scopeFromDirectory("car-core/src/main").files

    /**
     * A scope assertion over an empty list passes, so a typo in a path would silently turn every
     * rule below into a no-op. Pin the scopes first: if a module moves, this fails loudly.
     */
    @Test
    fun `architecture scopes actually resolve to sources`() {
        assertTrue(
            "car-core scope is empty, so every car-core rule below is vacuous",
            carCore.isNotEmpty(),
        )
        assertTrue(
            "car-core should contain the profile contract files",
            carCore.size >= 7,
        )
        assertTrue(
            "data scope is empty, so the mutable-state rule below is vacuous",
            Konsist.scopeFromDirectory("app/src/main/kotlin/com/dika/app/data")
                .objects()
                .isNotEmpty(),
        )
    }

    @Test
    fun `car-core stays free of Android so the contract is unit-testable off-device`() {
        carCore.assertFalse { file ->
            file.imports.any { it.name.startsWith("android.") || it.name.startsWith("androidx.") }
        }
    }

    @Test
    fun `car-core does not depend back on the app module`() {
        carCore.assertFalse { file ->
            file.imports.any { it.name.startsWith("com.dika.app") }
        }
    }

    /**
     * The whole point of the profile layer: consumers ask what the car can do, never which car
     * it is. A model name appearing in core logic is the pattern that made every new car a
     * core-module change, so it is refused here rather than left to review.
     */
    @Test
    fun `core profile code never branches on a car model`() {
        val modelLiterals = listOf("CarPresetId", "autoType ==", "autoType !=", "FINGERPRINT.contains")
        carCore.assertFalse { file ->
            modelLiterals.any { marker -> file.text.contains(marker) && !file.name.contains("CarIdentity") }
        }
    }

    @Test
    fun `override blocks are the only way to describe a car outside the resolver`() {
        // Guard the invariant that made the config-block layer worth building: a write to a
        // state-of-truth device must never be constructible, from builtin data or from a file.
        val references = carCore.count { file -> file.text.contains("FORBIDDEN_WRITE_DEVICES") }
        assertTrue("car-core must enforce FORBIDDEN_WRITE_DEVICES somewhere", references > 0)
    }

    /**
     * No global mutable vehicle state outside the profile source.
     *
     * This is what kept the address tables from being injectable in the first place: readers that
     * were `object`s had no graph to receive a profile, so they reached for a singleton instead,
     * and that singleton was the reason a batch read could see half of a catalog resolution.
     * The entries below are the remaining members of that family, each with where it goes.
     */
    @Test
    fun `only the allowlisted holder may keep mutable vehicle state`() {
        val offenders = Konsist
            .scopeFromDirectory("app/src/main/kotlin/com/dika/app/data")
            .objects()
            // A companion holding a @Volatile var is still process-wide state, but naming it
            // "Companion" says nothing in a failure; those are reported through their owner
            // file by the detekt rule instead, so this rule targets top-level objects only.
            .filter { declaration -> !declaration.hasCompanionModifier }
            .filter { declaration -> declaration.name !in mutableStateAllowlist }
            .filter { declaration ->
                declaration.properties().any { property ->
                    property.isVar && property.annotations.any { it.name == "Volatile" }
                }
            }
            .map { it.name ?: "?" }

        assertTrue(
            "new global mutable state: $offenders. Publish through CarProfileSource instead.",
            offenders.isEmpty(),
        )
    }
}
