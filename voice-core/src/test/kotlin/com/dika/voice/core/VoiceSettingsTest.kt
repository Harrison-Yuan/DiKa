package com.dika.voice.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSettingsTest {

    private class FakeStore : VoiceKeyValueStore {
        val values = mutableMapOf<String, Any>()
        private val listeners = mutableListOf<() -> Unit>()

        override fun getBoolean(key: String, default: Boolean): Boolean = values[key] as? Boolean ?: default
        override fun getString(key: String, default: String?): String? = values[key] as? String ?: default
        override fun getFloat(key: String, default: Float): Float = values[key] as? Float ?: default
        override fun getInt(key: String, default: Int): Int = values[key] as? Int ?: default

        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun putString(key: String, value: String) = put(key, value)
        override fun putFloat(key: String, value: Float) = put(key, value)
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putRaw(key: String, value: Any) = put(key, value)

        private fun put(key: String, value: Any) {
            values[key] = value
            listeners.toList().forEach { it() }
        }

        override fun observe(onChange: () -> Unit): AutoCloseable {
            listeners += onChange
            return AutoCloseable { listeners -= onChange }
        }
    }

    @Test
    fun `bare store reads production defaults`() {
        val config = VoiceSettings(FakeStore()).read()

        assertTrue(config.voiceEnabled)
        assertTrue(config.ttsEnabled)
        assertFalse(config.closeAfterCommand)
        assertEquals(LanguageCode("zh"), config.language)
        assertEquals("", config.agentName)
        assertNull(config.personaId)
        assertEquals(VoiceGender.MALE, config.gender)
        assertNull(config.offlineVoiceId)
        assertEquals("offline", config.onlineVoiceSource)
        assertEquals(1.0f, config.speechRate)
        assertEquals(33, config.liveliness)
        assertEquals(0, config.voiceKeycode)
        assertEquals("", config.voiceCompanionsCsv)
        assertFalse(config.wakeWordEnabled)
        assertNull(config.wakeWordId)
        assertFalse(config.nativeAssistantDisabled)
    }

    @Test
    fun `legacy openai source is normalized and rewritten to offline`() {
        val store = FakeStore().apply { putString(VoiceSettingsKeys.TTS_SOURCE, "openai") }
        val settings = VoiceSettings(store)

        val config = settings.read()

        assertEquals("offline", config.onlineVoiceSource)
        assertEquals("offline", store.getString(VoiceSettingsKeys.TTS_SOURCE, null))
    }

    @Test
    fun `setters round-trip through read`() {
        val store = FakeStore()
        val settings = VoiceSettings(store)

        settings.setVoiceEnabled(false)
        settings.setTtsEnabled(false)
        settings.setCloseAfterCommand(true)
        settings.setLanguage("en")
        settings.setAgentName("小迪")
        settings.setPersonaId("navigator")
        settings.setGender(VoiceGender.FEMALE)
        settings.setOfflineVoiceId("aishell3-f")
        settings.setTtsSource("gemini")
        settings.setSpeechRate(1.25f)
        settings.setLiveliness(80)
        settings.setVoiceKeycode(320)
        settings.setVoiceCompanionsCsv("321,322")
        settings.setWakeWordEnabled(true)
        settings.setWakeWordId("xiao_di")
        settings.setNativeAssistantDisabled(true)
        settings.setOnlineVoiceId("tts_online_voice_gemini_f", "Kore")

        val config = settings.read()
        assertFalse(config.voiceEnabled)
        assertFalse(config.ttsEnabled)
        assertTrue(config.closeAfterCommand)
        assertEquals("en", config.language.value)
        assertEquals("小迪", config.agentName)
        assertEquals("navigator", config.personaId)
        assertEquals(VoiceGender.FEMALE, config.gender)
        assertEquals("aishell3-f", config.offlineVoiceId)
        assertEquals("gemini", config.onlineVoiceSource)
        assertEquals(1.25f, config.speechRate)
        assertEquals(80, config.liveliness)
        assertEquals(320, config.voiceKeycode)
        assertEquals("321,322", config.voiceCompanionsCsv)
        assertTrue(config.wakeWordEnabled)
        assertEquals("xiao_di", config.wakeWordId)
        assertTrue(config.nativeAssistantDisabled)
        assertEquals("Kore", settings.onlineVoiceId("tts_online_voice_gemini_f"))
    }

    @Test
    fun `repository emits on own writes and external store changes`() {
        val store = FakeStore()
        val repo = VoiceSettingsRepository(store)
        assertTrue(repo.config.value.voiceEnabled)

        repo.setTtsSource("gemini")
        assertEquals("gemini", repo.config.value.onlineVoiceSource)

        VoiceSettings(store).setLanguage("ru")
        assertEquals("ru", repo.config.value.language.value)

        val person = VoiceSettings(store)
        person.setAgentName("A")
        assertEquals("A", repo.config.value.agentName)
        repo.close()
    }
}
