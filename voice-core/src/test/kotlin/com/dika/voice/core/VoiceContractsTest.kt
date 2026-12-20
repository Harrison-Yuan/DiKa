package com.dika.voice.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceContractsTest {

    @Test
    fun `default config uses Chinese language and keeps agent identity fields`() {
        val config = VoiceConfig(
            language = LanguageCode("zh"),
            agentName = "小迪",
            personaId = "navigator",
            gender = VoiceGender.FEMALE,
        )

        assertEquals(LanguageCode("zh"), config.language)
        assertEquals("小迪", config.agentName)
        assertEquals("navigator", config.personaId)
        assertEquals(VoiceGender.FEMALE, config.gender)
        assertTrue(config.ttsEnabled)
        assertTrue(config.voiceEnabled)
        assertEquals("offline", config.onlineVoiceSource)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `language code rejects blank value`() {
        LanguageCode("  ")
    }

    @Test
    fun `synthesizer default stream forwards whole chunk`() = runBlocking {
        val synthesizer = object : SpeechSynthesizer {
            override fun isReady(): Boolean = true
            override suspend fun synthesize(text: String, language: LanguageCode): Result<AudioChunk> =
                Result.success(AudioChunk(floatArrayOf(0.1f, 0.2f), 24_000))
        }
        val chunks = mutableListOf<FloatArray>()

        val result = synthesizer.synthesizeStream("你好", LanguageCode("zh")) { chunks += it }

        assertTrue(result.isSuccess)
        assertEquals(1, chunks.size)
        assertEquals(2, chunks.single().size)
    }

    @Test
    fun `synthesizer default stream propagates synthesis failure`() = runBlocking {
        val synthesizer = object : SpeechSynthesizer {
            override fun isReady(): Boolean = false
            override suspend fun synthesize(text: String, language: LanguageCode): Result<AudioChunk> =
                Result.failure(IllegalStateException("not ready"))
        }
        val chunks = mutableListOf<FloatArray>()

        val result = synthesizer.synthesizeStream("你好", LanguageCode("zh")) { chunks += it }

        assertTrue(result.isFailure)
        assertTrue(chunks.isEmpty())
    }

    @Test
    fun `port defaults keep simple fakes usable`() {
        val player = object : AudioPlayer {
            override val speaking: StateFlow<Boolean> = MutableStateFlow(true)
            override fun play(chunk: AudioChunk): Boolean = true
            override fun stop() = Unit
        }
        val recognizer = object : SpeechRecognizer {
            override fun isReady(): Boolean = false
            override fun transcribe(frames: Flow<AudioFrame>): Flow<TranscriptEvent> = emptyFlow()
        }
        val agent = object : AgentService {
            override suspend fun isConfigured(): Boolean = false
            override suspend fun ask(
                text: String,
                onFiller: ((String) -> Unit)?,
                onSentence: ((String) -> Unit)?,
            ): AgentOutcome = AgentOutcome.Disabled
        }

        assertTrue(player.audible())
        assertFalse(recognizer.isReady())
        assertFalse(runBlocking { agent.isConfigured() })
        assertTrue(runBlocking { agent.expectsFollowUp() }.not())
    }
}
