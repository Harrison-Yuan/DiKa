package com.dika.app.diagnostics

import com.dika.voice.agent.AgentTelemetry
import kotlin.coroutines.CoroutineContext

/** Bridges [AgentTelemetry] into the app trace journal. */
object TraceAgentTelemetry : AgentTelemetry {
    @Suppress("SpreadOperator") // bridge list-typed payload into the trace journal's vararg API
    override fun event(what: String, fields: List<Pair<String, Any?>>, by: Long?): Long =
        Trace.event(TraceArea.AGENT, what, *fields.toTypedArray(), by = by)

    override suspend fun call(what: String, host: String, tookMs: Long, error: Throwable?) {
        Trace.call(what, host, tookMs, error)
    }

    override suspend fun cause(): Long? = Trace.cause()

    override fun causedBy(id: Long): CoroutineContext = Trace.causedBy(id)
}
