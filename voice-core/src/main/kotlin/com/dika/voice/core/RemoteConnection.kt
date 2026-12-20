package com.dika.voice.core

/** One cloud endpoint credential (OpenAI-compatible BYOK connection) for speech services. */
data class RemoteConnection(val baseUrl: String, val apiKey: String)

/** Resolves the current cloud connection, or null when the provider is not configured. */
fun interface RemoteConnectionProvider {
    suspend fun connection(): RemoteConnection?
}
