package com.dika.app.voice

import android.content.res.AssetFileDescriptor
import android.content.res.AssetManager
import com.dika.voice.tts.online.OnlineVoiceCatalog
import com.dika.voice.tts.online.TtsRouter
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.tts.TtsEngine

class VoiceSamplesTest {

    private class QueuedExecutor : AbstractExecutorService() {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks.addLast(command) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
        override fun shutdown() = Unit
        override fun shutdownNow(): List<Runnable> = emptyList()
        override fun isShutdown(): Boolean = false
        override fun isTerminated(): Boolean = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
    }

    // The Chinese pair ships without a recording: Settings falls back to synthesizing the preview
    // line through the offline engine, and an asset path into the Russian folder would be a lie.
    @Test
    fun `chinese voices resolve to no russian sample and to a chinese path with no asset`() {
        for (id in listOf("aishell3-f", "aishell3-m")) {
            assertNull(VoiceSamples.assetPath(TtsRouter.OFFLINE, id, VoiceLanguage.RU))
            val path = VoiceSamples.assetPath(TtsRouter.OFFLINE, id, VoiceLanguage.ZH)
            assertEquals("voice_samples/zh/offline/$id.ogg", path)
            assertFalse(File("src/main/assets", path!!).isFile)
        }
    }

    // Missing online voice sample leaves the Gemini or Seed «Прослушать» button silent.
    @Test
    fun `every Gemini and Seed catalog voice has a non-empty sample asset`() {
        for (source in listOf(OnlineVoiceCatalog.GEMINI, OnlineVoiceCatalog.SEED)) {
            for (voice in OnlineVoiceCatalog.voices(source)) {
                val path = VoiceSamples.assetPath(source, voice.id, VoiceLanguage.RU)
                assertNotNull("Missing assetPath for $source/${voice.id}", path)
                val file = File("src/main/assets", path!!)
                assertTrue("Sample missing or empty for $source/${voice.id}: ${file.path}", file.isFile && file.length() > 0)
            }
        }
    }

    // Wrong assetPath mapping would play the wrong file or try to load a non-existent MiniMax asset.
    @Test
    fun `assetPath maps known sources to ogg paths and returns null for minimax or unknown`() {
        assertNull(VoiceSamples.assetPath("minimax", "x", VoiceLanguage.RU))
        assertNull(VoiceSamples.assetPath("garbage", "x", VoiceLanguage.RU))
        assertNull(VoiceSamples.assetPath("offline", "mark", VoiceLanguage.RU))
        assertNull(VoiceSamples.assetPath("offline", "aishell3-m", VoiceLanguage.RU))
        assertEquals(
            "voice_samples/seed/multi_male_pavel_v3_uranus_bigtts.ogg",
            VoiceSamples.assetPath("seed", "multi_male_pavel_v3_uranus_bigtts", VoiceLanguage.RU),
        )
    }

    @Test
    fun `Russian assetPath stays unchanged for online sources`() {
        assertEquals("voice_samples/gemini/Kore.ogg", VoiceSamples.assetPath("gemini", "Kore", VoiceLanguage.RU))
        assertEquals(
            "voice_samples/seed/multi_male_pavel_v3_uranus_bigtts.ogg",
            VoiceSamples.assetPath("seed", "multi_male_pavel_v3_uranus_bigtts", VoiceLanguage.RU),
        )
    }

    @Test
    fun `assetPath returns null when voice or source has no sample for the language`() {
        assertNull(VoiceSamples.assetPath("offline", "dmitri", VoiceLanguage.EN))
        assertNull(VoiceSamples.assetPath("offline", "mark", VoiceLanguage.KK))
        assertNull(VoiceSamples.assetPath("offline", "aishell3-m", VoiceLanguage.EN))
        assertNull(VoiceSamples.assetPath("gemini", "Kore", VoiceLanguage.EN))
        assertNull(VoiceSamples.assetPath("seed", "multi_male_pavel_v3_uranus_bigtts", VoiceLanguage.DE))
        assertNull(VoiceSamples.assetPath("minimax", "x", VoiceLanguage.RU))
    }

    @Test
    fun `stop before executor runs decode prevents playPcm`() {
        val afd = mockk<AssetFileDescriptor>(relaxed = true)
        val assets = mockk<AssetManager> {
            every { openFd("voice_samples/gemini/Kore.ogg") } returns afd
        }
        val ttsEngine = mockk<TtsEngine>(relaxed = true)
        val executor = QueuedExecutor()
        val samples = AssetVoiceSamples(assets, ttsEngine, executor)

        assertTrue(samples.play(OnlineVoiceCatalog.GEMINI, "Kore", VoiceLanguage.RU))
        assertEquals(1, executor.tasks.size)

        samples.stop()
        executor.drain()

        verify(exactly = 0) { ttsEngine.playPcm(any(), any()) }
        verify(exactly = 0) { afd.fileDescriptor }
        verify(exactly = 1) { afd.close() }
    }
}
