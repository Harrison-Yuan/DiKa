package com.dika.voice.tts.online

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class OnlineTtsFailureTest {

    private fun failure(cause: Throwable?, backendId: String = "minimax") =
        OnlineTtsFailure(backendId, cause, spokenOffline = true)

    @Test
    fun `the notifier shows a failure once per backend`() {
        val shown = mutableListOf<Boolean>()
        val notifier = OnlineTtsFailureNotifier { offline -> shown += offline }

        notifier.onFailure(failure(IOException("HTTP 500")))
        assertEquals(listOf(true), shown)

        notifier.onFailure(failure(IOException("HTTP 503")))
        assertEquals(1, shown.size)

        notifier.onFailure(failure(IOException("HTTP 500"), backendId = "other"))
        assertEquals(2, shown.size)
    }
}
