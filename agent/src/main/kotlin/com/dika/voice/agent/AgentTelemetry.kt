package com.dika.voice.agent

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Diagnostics hook for the agent stack; the app bridges it into its trace journal. */
interface AgentTelemetry {
    /** Records one event; returns its id for a later event's `by`, or 0 when nothing recorded it. */
    fun event(what: String, fields: List<Pair<String, Any?>>, by: Long? = null): Long

    /** Records one LLM call with its host, outcome and duration. */
    suspend fun call(what: String, host: String, tookMs: Long, error: Throwable? = null)

    /** Id of the event the calling coroutine runs for, if any. */
    suspend fun cause(): Long?

    /** Coroutine context that makes [id] the cause of nested calls. */
    fun causedBy(id: Long): CoroutineContext

    companion object {
        const val SLOW_CALL_MS = 5_000L

        val NONE: AgentTelemetry = object : AgentTelemetry {
            override fun event(what: String, fields: List<Pair<String, Any?>>, by: Long?): Long = 0L
            override suspend fun call(what: String, host: String, tookMs: Long, error: Throwable?) = Unit
            override suspend fun cause(): Long? = null
            override fun causedBy(id: Long): CoroutineContext = EmptyCoroutineContext
        }
    }
}
