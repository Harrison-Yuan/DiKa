package com.dika.voice.tts.online


import com.dika.voice.core.VoiceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dika.voice.core.VoiceGender

class OnlineVoiceCatalogTest {

    // Missing or misspelled Gemini voice ids would break the 30-voice picker or change defaults for existing users.
    @Test
    fun `gemini exposes 30 voices split by gender with null labelRes and Charon Kore defaults`() {
        val expectedMale = setOf(
            "Achird", "Algenib", "Algieba", "Alnilam", "Charon", "Enceladus", "Fenrir", "Iapetus",
            "Orus", "Puck", "Rasalgethi", "Sadachbia", "Sadaltager", "Schedar", "Umbriel", "Zubenelgenubi",
        )
        val expectedFemale = setOf(
            "Achernar", "Aoede", "Autonoe", "Callirrhoe", "Despina", "Erinome", "Gacrux", "Kore",
            "Laomedeia", "Leda", "Pulcherrima", "Sulafat", "Vindemiatrix", "Zephyr",
        )

        val all = OnlineVoiceCatalog.voices(OnlineVoiceCatalog.GEMINI)
        val male = OnlineVoiceCatalog.voices(OnlineVoiceCatalog.GEMINI, VoiceGender.MALE)
        val female = OnlineVoiceCatalog.voices(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE)

        assertEquals(30, all.size)
        assertEquals(expectedMale, male.map { it.id }.toSet())
        assertEquals(expectedFemale, female.map { it.id }.toSet())
        assertTrue(all.all { it.labelRes == null })
        assertEquals("Charon", OnlineVoiceCatalog.defaultVoice(OnlineVoiceCatalog.GEMINI, VoiceGender.MALE).id)
        assertEquals("Kore", OnlineVoiceCatalog.defaultVoice(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE).id)
    }

    // Missing Seed labels or duplicate names would show raw API ids or ambiguous rows in the settings picker.
    @Test
    fun `seed exposes 9 male and 8 female voices with distinct non-null labels and Pavel Olena defaults`() {
        val expectedMale = setOf(
            "vlad", "pavel", "m11", "vadim", "newstamer",
            "cstamer", "audiobooktamerl", "ben", "audiobookmale602",
        ).map { "multi_male_${it}_v3_uranus_bigtts" }.toSet()
        val expectedFemale = setOf(
            "irinae", "audiobookolen", "csirina", "liveolena",
            "af07", "emoserafima", "cs902", "natasha",
        ).map { "multi_female_${it}_v3_uranus_bigtts" }.toSet()

        val all = OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED)
        val male = OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.MALE)
        val female = OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE)

        assertEquals(17, all.size)
        assertEquals(expectedMale, male.map { it.id }.toSet())
        assertEquals(expectedFemale, female.map { it.id }.toSet())
        assertTrue(all.all { it.labelRes != null })
        assertEquals(all.size, all.map { it.labelRes }.toSet().size)
        assertEquals(
            "multi_male_pavel_v3_uranus_bigtts",
            OnlineVoiceCatalog.defaultVoice(OnlineVoiceCatalog.SEED, VoiceGender.MALE).id,
        )
        assertEquals(
            "multi_female_audiobookolen_v3_uranus_bigtts",
            OnlineVoiceCatalog.defaultVoice(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE).id,
        )
    }

    // Corrupted, unknown, or wrong-gender stored voice ids must fall back to the gender default instead of failing synthesis.
    @Test
    fun `resolve returns valid matching-gender voice or falls back to default`() {
        val seedMaleDefault = OnlineVoiceCatalog.defaultVoice(OnlineVoiceCatalog.SEED, VoiceGender.MALE)

        val fromNull: OnlineVoice = OnlineVoiceCatalog.resolve(OnlineVoiceCatalog.SEED, VoiceGender.MALE, null)
        val fromValid: OnlineVoice = OnlineVoiceCatalog.resolve(
            OnlineVoiceCatalog.SEED,
            VoiceGender.MALE,
            "multi_male_vlad_v3_uranus_bigtts",
        )
        val fromOtherGender: OnlineVoice = OnlineVoiceCatalog.resolve(
            OnlineVoiceCatalog.SEED,
            VoiceGender.MALE,
            "multi_female_natasha_v3_uranus_bigtts",
        )
        val fromUnknown: OnlineVoice = OnlineVoiceCatalog.resolve(OnlineVoiceCatalog.SEED, VoiceGender.MALE, "garbage")

        assertEquals(seedMaleDefault, fromNull)
        assertEquals("multi_male_vlad_v3_uranus_bigtts", fromValid.id)
        assertEquals(VoiceGender.MALE, fromValid.gender)
        assertEquals(seedMaleDefault, fromOtherGender)
        assertEquals(seedMaleDefault, fromUnknown)
    }

    // Sources without a selectable online catalog must return an empty list so the UI does not show bogus voice chips.
    @Test
    fun `voices returns empty list for minimax and offline sources`() {
        assertTrue(OnlineVoiceCatalog.voices("minimax").isEmpty())
        assertTrue(OnlineVoiceCatalog.voices("offline").isEmpty())
    }

    // Preference keys must stay stable across releases so saved voice selections survive app updates.
    @Test
    fun `prefKey formats source and gender suffix`() {
        assertEquals("tts_online_voice_seed_m", OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.SEED, VoiceGender.MALE))
        assertEquals("tts_online_voice_gemini_f", OnlineVoiceCatalog.prefKey(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE))
    }

    @Test
    fun `every Gemini voice speaks all supported language codes`() {
        val allCodes = VoiceLanguage.entries.map { it.code }.toSet()
        for (voice in OnlineVoiceCatalog.voices(OnlineVoiceCatalog.GEMINI)) {
            assertEquals(voice.id, allCodes, voice.languages)
        }
    }

    @Test
    fun `seed voices filter by language with only Pavel and Olena speaking non-Russian supported languages`() {
        assertEquals(
            OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.MALE),
            OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.MALE, VoiceLanguage.RU),
        )
        assertEquals(
            OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE),
            OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE, VoiceLanguage.RU),
        )
        val nonRuSupported = listOf(
            VoiceLanguage.ZH,
            VoiceLanguage.EN, VoiceLanguage.ES, VoiceLanguage.PL, VoiceLanguage.RO, VoiceLanguage.UK,
            VoiceLanguage.AR, VoiceLanguage.DE, VoiceLanguage.TR,
        )
        for (lang in nonRuSupported) {
            assertEquals(
                lang.name,
                listOf("multi_male_pavel_v3_uranus_bigtts"),
                OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.MALE, lang).map { it.id },
            )
            assertEquals(
                lang.name,
                listOf("multi_female_audiobookolen_v3_uranus_bigtts"),
                OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE, lang).map { it.id },
            )
        }
        assertTrue(OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.MALE, VoiceLanguage.KK).isEmpty())
        assertTrue(OnlineVoiceCatalog.voices(OnlineVoiceCatalog.SEED, VoiceGender.FEMALE, VoiceLanguage.UZ).isEmpty())
    }

    @Test
    fun `supports reports language availability per TTS source`() {
        for (lang in VoiceLanguage.entries) {
            assertTrue(lang.name, OnlineVoiceCatalog.supports(OnlineVoiceCatalog.GEMINI, lang))
            assertFalse(lang.name, OnlineVoiceCatalog.supports("offline", lang))
            assertFalse(lang.name, OnlineVoiceCatalog.supports("nope", lang))
        }
        assertFalse(OnlineVoiceCatalog.supports(OnlineVoiceCatalog.SEED, VoiceLanguage.KK))
        assertFalse(OnlineVoiceCatalog.supports(OnlineVoiceCatalog.SEED, VoiceLanguage.UZ))
        (VoiceLanguage.entries - setOf(VoiceLanguage.KK, VoiceLanguage.UZ)).forEach { lang ->
            assertTrue(lang.name, OnlineVoiceCatalog.supports(OnlineVoiceCatalog.SEED, lang))
        }
        assertTrue(OnlineVoiceCatalog.supports("minimax", VoiceLanguage.RU))
        VoiceLanguage.entries.filter { it != VoiceLanguage.RU }.forEach { lang ->
            assertFalse(lang.name, OnlineVoiceCatalog.supports("minimax", lang))
        }
    }

    @Test
    fun `resolve with language picks stored voice when it speaks language, else default for language or null`() {
        val pavel = OnlineVoiceCatalog.findById(OnlineVoiceCatalog.SEED, "multi_male_pavel_v3_uranus_bigtts")
        val vlad = OnlineVoiceCatalog.findById(OnlineVoiceCatalog.SEED, "multi_male_vlad_v3_uranus_bigtts")
        val geminiFemaleDefault = OnlineVoiceCatalog.defaultVoice(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE)

        assertEquals(
            pavel,
            OnlineVoiceCatalog.resolve(
                OnlineVoiceCatalog.SEED,
                VoiceGender.MALE,
                "multi_male_vlad_v3_uranus_bigtts",
                VoiceLanguage.DE,
            ),
        )
        assertEquals(
            vlad,
            OnlineVoiceCatalog.resolve(
                OnlineVoiceCatalog.SEED,
                VoiceGender.MALE,
                "multi_male_vlad_v3_uranus_bigtts",
                VoiceLanguage.RU,
            ),
        )
        assertNull(OnlineVoiceCatalog.resolve(OnlineVoiceCatalog.SEED, VoiceGender.MALE, null, VoiceLanguage.KK))
        assertEquals(
            "Kore",
            OnlineVoiceCatalog.resolve(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE, "Kore", VoiceLanguage.AR)?.id,
        )
        assertEquals(
            geminiFemaleDefault,
            OnlineVoiceCatalog.resolve(OnlineVoiceCatalog.GEMINI, VoiceGender.FEMALE, "Puck", VoiceLanguage.AR),
        )
    }
}
