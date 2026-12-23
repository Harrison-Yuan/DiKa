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
        // 首装默认是微软 Edge（不需要密钥的 24 kHz 在线音色），不是 8 kHz 的离线音色。
        assertEquals("edge", config.onlineVoiceSource)
        assertEquals(1.0f, config.speechRate)
        assertEquals(50, config.liveliness)
        assertEquals(0, config.voiceKeycode)
        assertEquals("", config.voiceCompanionsCsv)
        assertFalse(config.wakeWordEnabled)
        assertNull(config.wakeWordId)
        assertTrue("改名即改唤醒词是默认行为", config.wakeWordFollowsName)
        assertFalse(config.nativeAssistantDisabled)
    }

    @Test
    fun `legacy openai, gemini and seed sources are normalized and rewritten to the default source`() {
        listOf("openai", "gemini", "seed").forEach { legacy ->
            val store = FakeStore().apply { putString(VoiceSettingsKeys.TTS_SOURCE, legacy) }
            val settings = VoiceSettings(store)

            val config = settings.read()

            assertEquals(legacy, "edge", config.onlineVoiceSource)
            assertEquals(legacy, "edge", store.getString(VoiceSettingsKeys.TTS_SOURCE, null))
        }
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
        settings.setOfflineVoiceId("aishell3-16")
        settings.setTtsSource("minimax")
        settings.setSpeechRate(1.25f)
        settings.setLiveliness(80)
        settings.setVoiceKeycode(320)
        settings.setVoiceCompanionsCsv("321,322")
        settings.setWakeWordEnabled(true)
        settings.setWakeWordPreset("xiao_di")
        settings.setNativeAssistantDisabled(true)

        val config = settings.read()
        assertFalse(config.voiceEnabled)
        assertFalse(config.ttsEnabled)
        assertTrue(config.closeAfterCommand)
        assertEquals("en", config.language.value)
        assertEquals("小迪", config.agentName)
        assertEquals("navigator", config.personaId)
        assertEquals(VoiceGender.FEMALE, config.gender)
        assertEquals("aishell3-16", config.offlineVoiceId)
        assertEquals("minimax", config.onlineVoiceSource)
        assertEquals(1.25f, config.speechRate)
        assertEquals(80, config.liveliness)
        assertEquals(320, config.voiceKeycode)
        assertEquals("321,322", config.voiceCompanionsCsv)
        assertTrue(config.wakeWordEnabled)
        assertEquals("xiao_di", config.wakeWordId)
        assertFalse("选了预设词就不再跟随名字", config.wakeWordFollowsName)
        assertTrue(config.nativeAssistantDisabled)
    }

    @Test
    fun `choosing a preset turns name-following off, and the switch turns it back on`() {
        val store = FakeStore()
        val settings = VoiceSettings(store)

        settings.setWakeWordPreset("xiao-di")
        assertFalse(settings.read().wakeWordFollowsName)

        settings.setWakeWordFollowsName(true)
        assertTrue(settings.read().wakeWordFollowsName)
        // 跟随打开不改预设 id：名字拼不出来时回退的还是他上次点的那条。
        assertEquals("xiao-di", settings.read().wakeWordId)
    }

    @Test
    fun `repository emits on own writes and external store changes`() {
        val store = FakeStore()
        val repo = VoiceSettingsRepository(store)
        assertTrue(repo.config.value.voiceEnabled)

        repo.setTtsSource("minimax")
        assertEquals("minimax", repo.config.value.onlineVoiceSource)

        VoiceSettings(store).setLanguage("ru")
        assertEquals("ru", repo.config.value.language.value)

        val person = VoiceSettings(store)
        person.setAgentName("A")
        assertEquals("A", repo.config.value.agentName)
        repo.close()
    }
}
