package com.dika.voice.agent

import org.json.JSONArray

/** App-side capability surface offered to the agent loop: tool schemas + execution. */
interface AgentToolbox {
    /** Set by [AgentOrchestrator]: called when `forget_fact(all=true)` drops active history. */
    var onForgetAllHistory: (() -> Unit)?

    suspend fun schemas(includeAutomationTools: Boolean = true): JSONArray

    suspend fun execute(call: AgentToolCall, allowAutomationTools: Boolean = true): String
}
