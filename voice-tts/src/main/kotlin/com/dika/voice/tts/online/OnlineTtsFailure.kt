package com.dika.voice.tts.online

/** One reply the online voice failed to speak: [cause] is what the backend threw (or the
 *  timeout), [spokenOffline] whether the reply went to the local voice instead. */
class OnlineTtsFailure(val backendId: String, val cause: Throwable?, val spokenOffline: Boolean)

/** Shows a failure to the driver once per backend for the life of the object. */
class OnlineTtsFailureNotifier(private val show: (Boolean) -> Unit) {
    private val shown = mutableSetOf<String>()

    fun onFailure(failure: OnlineTtsFailure) {
        val first = synchronized(shown) { shown.add(failure.backendId) }
        if (first) show(failure.spokenOffline)
    }
}
