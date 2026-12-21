package com.dika.app.data.nativestack

import javax.inject.Inject
import javax.inject.Singleton

/**
 * The per-field values the last poll tick decoded, kept so the dump can put the poll and the
 * push channel side by side (`poll≠push`).
 *
 * Written from the map [NativeParsReader] has already built for the snapshot — nothing here
 * reads anything from the car. An injected singleton rather than a top-level object: the two
 * users ([NativeParsReader] and [com.dika.app.data.push.FidPushChannel]) share one instance
 * through the graph, and a test can hand each its own.
 */
@Singleton
class PollFieldValues @Inject constructor() {

    @Volatile
    private var values: Map<String, Any?> = emptyMap()

    fun record(decoded: Map<String, Any?>) {
        values = decoded
    }

    fun latest(): Map<String, Any?> = values
}
