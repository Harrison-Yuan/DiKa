package com.dika.app.ui.docs

import com.dika.app.ui.settings.SettingsDestination
import com.dika.app.ui.settings.SettingsSearchIndex
import com.dika.app.ui.settings.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocsDestinationMapperTest {

    @Test
    fun `resolve maps automation to a tab and tech to the settings status section`() {
        assertEquals(
            DocsNavigationTarget.OpenTab("automation"),
            DocsDestinationMapper.resolve("automation"),
        )
        // The tech tab was deleted; its diagnostics live under Settings → Status.
        assertEquals(
            DocsNavigationTarget.OpenSettings(SettingsDestination(SettingsSection.STATUS)),
            DocsDestinationMapper.resolve("tech"),
        )
    }

    @Test
    fun `resolve maps screens and widget subpage destinations`() {
        val expectedByDestinationId = mapOf(
            "cluster" to SettingsSearchIndex.SUBPAGE_CLUSTER,
            "hud" to SettingsSearchIndex.SUBPAGE_HUD,
            "blind_spot" to SettingsSearchIndex.SUBPAGE_BLIND_SPOT,
            "widget" to SettingsSearchIndex.SUBPAGE_WIDGET,
            "split" to SettingsSearchIndex.SUBPAGE_SPLIT,
        )

        expectedByDestinationId.forEach { (destinationId, subpage) ->
            assertEquals(
                DocsNavigationTarget.OpenSettings(
                    SettingsDestination(SettingsSection.SCREENS_WIDGET, subpage),
                ),
                DocsDestinationMapper.resolve(destinationId),
            )
        }
    }

    @Test
    fun `resolve maps top-level settings sections`() {
        assertEquals(
            DocsNavigationTarget.OpenSettings(SettingsDestination(SettingsSection.ASSISTANT)),
            DocsDestinationMapper.resolve("assistant"),
        )
        assertEquals(
            DocsNavigationTarget.OpenSettings(SettingsDestination(SettingsSection.STATUS)),
            DocsDestinationMapper.resolve("status"),
        )
        assertEquals(
            DocsNavigationTarget.OpenSettings(SettingsDestination(SettingsSection.DATA_SERVICES)),
            DocsDestinationMapper.resolve("data_services"),
        )
    }

    @Test
    fun `resolve maps tariff periods target`() {
        assertEquals(
            DocsNavigationTarget.OpenTariffPeriods,
            DocsDestinationMapper.resolve("tariffs"),
        )
    }

    @Test
    fun `resolve returns null for null empty and unknown destinationIds`() {
        assertNull(DocsDestinationMapper.resolve(null))
        assertNull(DocsDestinationMapper.resolve(""))
        assertNull(DocsDestinationMapper.resolve("unknown"))
    }

    @Test
    fun `settingsSearchIndex exposes changelog and guide subpages in HELP_ABOUT`() {
        assertTrue(SettingsSearchIndex.SUBPAGE_CHANGELOG.isNotBlank())
        assertTrue(SettingsSearchIndex.SUBPAGE_GUIDE.isNotBlank())

        val changelogDest = SettingsDestination(
            section = SettingsSection.HELP_ABOUT,
            subpage = SettingsSearchIndex.SUBPAGE_CHANGELOG,
        )
        val guideDest = SettingsDestination(
            section = SettingsSection.HELP_ABOUT,
            subpage = SettingsSearchIndex.SUBPAGE_GUIDE,
        )

        assertTrue(SettingsSearchIndex.search("更新日志").any { it.destination == changelogDest })
        assertTrue(SettingsSearchIndex.search("changelog").any { it.destination == changelogDest })
        assertTrue(SettingsSearchIndex.search("使用指南").any { it.destination == guideDest })
        assertTrue(SettingsSearchIndex.search("guide").any { it.destination == guideDest })
    }
}
