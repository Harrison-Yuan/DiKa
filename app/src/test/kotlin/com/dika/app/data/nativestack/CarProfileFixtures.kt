package com.dika.app.data.nativestack

import com.dika.app.car.AppCarProfileSource
import com.dika.car.AddressTable
import com.dika.car.FidAddress
import com.dika.car.ReadTarget

/**
 * Test-side helpers for building the address tables the production code reads.
 *
 * The tables used to be installed into a process-wide holder, which a test reached for directly
 * and reset in `@After`. They are now values owned by an [AppCarProfileSource] the test creates
 * and passes to the class under test, so "which car am I pretending to be" is a parameter rather
 * than a global that leaks into the next test in the same JVM.
 */

/**
 * A source holding the compiled [FidMap] constants — the state production code starts in, and the
 * right default for a test that does not care about catalog resolution.
 */
 fun profileWithConstants(): AppCarProfileSource = AppCarProfileSource()

/**
 * Builds a table from `field -> address` pairs, taking transact and scale from [FidMap] the same
 * way the resolver does for a field the catalog did not move.
 *
 * Use [tableWithTargets] when a test needs to assert that a resolution *changed* transact or
 * scale as well as the address.
 */
fun tableOf(vararg pairs: Pair<String, FidAddress>, origin: String = "test"): AddressTable =
    tableWithTargets(
        *pairs.map { (field, address) ->
            val entry = FidMap.byField.getValue(field)
            ReadTarget(field, address, entry.transact, entry.scale)
        }.toTypedArray(),
        origin = origin,
    )

fun tableWithTargets(vararg targets: ReadTarget, origin: String = "test"): AddressTable =
    AddressTable(targets.associateBy { it.field }, emptyList(), origin)

/** The compiled constants for the main polling set, as a table. */
fun constantTable(): AddressTable = FidResolver.constants(FidMap.all)
