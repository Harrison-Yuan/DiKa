package com.dika.app.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/**
 * Scope for the duck's daemon calls on the test scheduler. Not backgroundScope: advanceUntilIdle()
 * does not wait for background work, and the queue worker never ends, so it must not be a child of
 * the test either.
 */
internal fun TestScope.duckScope() = CoroutineScope(StandardTestDispatcher(testScheduler))
