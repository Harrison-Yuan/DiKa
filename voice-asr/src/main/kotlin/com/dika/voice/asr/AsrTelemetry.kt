package com.dika.voice.asr

/** Diagnostic sink for ASR engine events; the app wires it to its trace journal. */
fun interface AsrTelemetry {
    fun event(what: String, fields: List<Pair<String, Any?>>)

    companion object {
        val NONE = AsrTelemetry { _, _ -> }
    }
}
