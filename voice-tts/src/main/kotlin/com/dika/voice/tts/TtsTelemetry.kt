package com.dika.voice.tts

/** Diagnostics hook for the TTS stack; the app bridges it into its trace journal. */
fun interface TtsTelemetry {
    fun event(what: String, fields: List<Pair<String, Any?>>)

    companion object {
        val NONE = TtsTelemetry { _, _ -> }
    }
}
