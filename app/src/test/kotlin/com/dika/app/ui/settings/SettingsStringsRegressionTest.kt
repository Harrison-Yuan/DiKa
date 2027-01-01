package com.dika.app.ui.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SettingsStringsRegressionTest {

    private val resRoot: File by lazy {
        listOf(
            File("src/main/res"),
            File("app/src/main/res"),
        ).firstOrNull { it.isDirectory }
            ?: error("Could not locate app res root from user.dir=${System.getProperty("user.dir")}")
    }

    private val settingsAppearanceFile: File by lazy {
        listOf(
            File("src/main/kotlin/com/dika/app/ui/settings/SettingsAppearance.kt"),
            File("app/src/main/kotlin/com/dika/app/ui/settings/SettingsAppearance.kt"),
        ).firstOrNull { it.isFile }
            ?: error("Could not locate SettingsAppearance.kt from user.dir=${System.getProperty("user.dir")}")
    }

    private fun parseStringsXml(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>(nodes.length)
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val name = el.getAttribute("name")
            if (name.isNotBlank()) {
                map[name] = el.textContent ?: ""
            }
        }
        return map
    }

    private fun assertKeyPresentInAllLocales(key: String) {
        for (dir in LOCALE_DIRS) {
            val file = File(resRoot, "$dir/strings.xml")
            assertTrue("Missing $dir/strings.xml", file.isFile)
            val value = parseStringsXml(file)[key]
            assertTrue("Missing or blank '$key' in $dir/strings.xml", !value.isNullOrBlank())
        }
        val ruValue = parseStringsXml(File(resRoot, "values/strings.xml"))[key].orEmpty()
        assertFalse("Russian '$key' must not contain em dash", ruValue.contains('—'))
    }

    @Test
    fun `#348 settings_car_custom_photo_hint exists in every locale and is wired in SettingsAppearance`() {
        assertKeyPresentInAllLocales("settings_car_custom_photo_hint")
        val source = settingsAppearanceFile.readText()
        assertTrue(
            "SettingsAppearance.kt must reference R.string.settings_car_custom_photo_hint",
            source.contains("R.string.settings_car_custom_photo_hint"),
        )
    }

    @Test
    fun `#285 gate_frunk_not_parked exists in every locale without em dash in Russian`() {
        assertKeyPresentInAllLocales("gate_frunk_not_parked")
    }

    @Test
    fun `DeepSeek intro card strings exist in every locale`() {
        listOf(
            "assistant_deepseek_intro_title",
            "assistant_deepseek_intro_body",
            "assistant_deepseek_intro_connect",
            "assistant_deepseek_intro_later",
        ).forEach { key -> assertKeyPresentInAllLocales(key) }
    }

    @Test
    fun `DeepSeek intro is shown only before a connection is configured and until dismissed`() {
        assertTrue(shouldShowDeepSeekIntro(agentConnConfigured = false, dismissed = false))
        assertFalse(shouldShowDeepSeekIntro(agentConnConfigured = true, dismissed = false))
        assertFalse(shouldShowDeepSeekIntro(agentConnConfigured = false, dismissed = true))
    }

    private companion object {
        // Interface languages are Chinese and English only; values/ keeps the Russian default.
        val LOCALE_DIRS = listOf(
            "values",
            "values-en",
            "values-zh",
        )
    }
}
