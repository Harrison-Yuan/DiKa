package com.dika.voice.tts.online

import com.dika.voice.core.VoiceGender
import com.dika.voice.core.VoiceLanguage
import com.dika.voice.core.WavCodec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SystemTtsBackendTest {

    @get:Rule val tmp = TemporaryFolder()

    private class FakeSystemTts(
        var identity: String? = "system|com.byd.tts|voice|zh-CN",
        var failure: IOException? = null,
        var audio: FloatArray = floatArrayOf(0.25f, -0.5f, 0.1f),
        var sampleRate: Int = 24_000,
    ) : SystemTts {
        var requested: String? = null
        var writtenTo: File? = null

        override suspend fun voiceIdentity(language: VoiceLanguage): String? = identity

        override suspend fun synthesizeToFile(text: String, language: VoiceLanguage, target: File) {
            failure?.let { throw it }
            requested = text
            writtenTo = target
            target.writeBytes(WavCodec.encodeWav(audio, sampleRate))
        }
    }

    private fun backend(speaker: SystemTts, language: VoiceLanguage = VoiceLanguage.ZH) = SystemTtsBackend(
        speaker = speaker,
        language = { language },
        workDir = { File(tmp.root, "tts") },
    )

    @Test
    fun `a synthesized wav becomes a pcm chunk and the temp file is removed`() = runTest {
        val speaker = FakeSystemTts()
        val chunk = backend(speaker).synthesize("电量百分之七十二。", VoiceGender.FEMALE)

        assertEquals("电量百分之七十二。", speaker.requested)
        assertEquals(speaker.sampleRate, chunk.sampleRate)
        assertEquals(3, chunk.samples.size)
        assertEquals(0.25f, chunk.samples[0], 1e-3f)
        assertEquals(-0.5f, chunk.samples[1], 1e-3f)
        assertFalse("the wav must be cleaned up", speaker.writtenTo!!.exists())
    }

    @Test
    fun `configured follows the engine identity and the selected language`() = runTest {
        val speaker = FakeSystemTts(identity = null)
        assertFalse(backend(speaker).configured())

        speaker.identity = "system|com.byd.tts|voice|en-US"
        assertTrue(backend(speaker, VoiceLanguage.EN).configured())
        assertEquals("system|com.byd.tts|voice|en-US", backend(speaker, VoiceLanguage.EN).voiceIdentity(VoiceGender.MALE))
    }

    @Test
    fun `an engine failure surfaces as an IOException and leaves no temp file behind`() = runTest {
        val speaker = FakeSystemTts(failure = IOException("engine died"))
        val error = runCatching { backend(speaker).synthesize("你好", VoiceGender.MALE) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is IOException)
        assertTrue(File(tmp.root, "tts").listFiles()!!.isEmpty())
    }

    @Test
    fun `the catalog lists the system engine under its own source id`() {
        val speaker = FakeSystemTts()
        assertEquals(OnlineVoiceCatalog.SYSTEM, backend(speaker).id)
    }

    @Test
    fun `every assistant language maps to a platform locale tag`() {
        VoiceLanguage.entries.forEach { language ->
            val locale = localeFor(language)
            assertEquals(language.name, language.code, locale.language)
            assertTrue(language.name, locale.toLanguageTag().isNotBlank())
        }
        assertEquals("zh-CN", localeFor(VoiceLanguage.ZH).toLanguageTag())
        assertEquals("ru-RU", localeFor(VoiceLanguage.RU).toLanguageTag())
    }
}
