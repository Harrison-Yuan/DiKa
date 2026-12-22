package com.dika.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {

    private fun assertMatchesSection(query: String, expected: SettingsSection) {
        val results = SettingsSearchIndex.search(query)
        assertTrue(
            "Expected section $expected for query '$query', got ${results.map { it.destination }}",
            results.any { it.destination.section == expected },
        )
    }

    private fun assertMatchesDestination(query: String, section: SettingsSection, subpage: String) {
        val expected = SettingsDestination(section = section, subpage = subpage)
        val results = SettingsSearchIndex.search(query)
        assertTrue(
            "Expected destination $expected for query '$query', got ${results.map { it.destination }}",
            results.any { it.destination == expected },
        )
    }

    @Test
    fun `settingsSection has exactly the seven rail sections`() {
        val expectedOrder = listOf(
            SettingsSection.STATUS,
            SettingsSection.APPEARANCE,
            SettingsSection.CAR_TARIFFS,
            SettingsSection.ASSISTANT,
            SettingsSection.SCREENS_WIDGET,
            SettingsSection.DATA_SERVICES,
            SettingsSection.HELP_ABOUT,
        )
        assertEquals(expectedOrder, SettingsSection.entries)
    }

    @Test
    fun `entries cover all sections and every section has an entry`() {
        val entries: List<SettingsSearchEntry> = SettingsSearchIndex.entries
        assertTrue(entries.isNotEmpty())

        val visibleSections = setOf(
            SettingsSection.STATUS,
            SettingsSection.APPEARANCE,
            SettingsSection.CAR_TARIFFS,
            SettingsSection.ASSISTANT,
            SettingsSection.SCREENS_WIDGET,
            SettingsSection.DATA_SERVICES,
            SettingsSection.HELP_ABOUT,
        )
        assertEquals(visibleSections, entries.map { it.destination.section }.toSet())
        assertEquals(visibleSections, SettingsSection.entries.toSet())

        val ids = entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(
            entries.all {
                it.id.isNotBlank() && it.titleRes != 0 && it.titleZh.isNotBlank() && it.titleEn.isNotBlank()
            },
        )
        assertTrue(entries.any { it.keywords.isNotEmpty() })

        val defaultDest = SettingsDestination(SettingsSection.APPEARANCE)
        assertNull(defaultDest.subpage)
    }

    @Test
    fun `blank query returns empty list and limit caps results`() {
        assertTrue(SettingsSearchIndex.search("").isEmpty())
        assertTrue(SettingsSearchIndex.search("   \t\n  ").isEmpty())
        assertTrue(SettingsSearchIndex.search("a", limit = 2).size <= 2)
        assertTrue(SettingsSearchIndex.search("a").size <= 12)
    }

    @Test
    fun `search is case-insensitive across Chinese, English, and keywords`() {
        assertMatchesSection("外观", SettingsSection.APPEARANCE)
        assertMatchesSection("Theme", SettingsSection.APPEARANCE)
        assertMatchesDestination("WEBHOOK", SettingsSection.DATA_SERVICES, "webhook")
        assertMatchesDestination("HuD", SettingsSection.SCREENS_WIDGET, "hud")
    }

    @Test
    fun `search resolves section queries for appearance, tariffs, status, assistant, and help`() {
        listOf("主题", "theme", "汽车", "轮廓", "car").forEach {
            assertMatchesSection(it, SettingsSection.APPEARANCE)
        }
        listOf("电价", "tariff").forEach {
            assertMatchesSection(it, SettingsSection.CAR_TARIFFS)
        }
        listOf("监控", "处理器", "adb", "日志").forEach {
            assertMatchesSection(it, SettingsSection.STATUS)
        }
        listOf("语音", "助手", "voice").forEach {
            assertMatchesSection(it, SettingsSection.ASSISTANT)
        }
        listOf("更新", "版本", "帮助").forEach {
            assertMatchesSection(it, SettingsSection.HELP_ABOUT)
        }
    }

    @Test
    fun `search resolves subpage queries for screens, widget, and data services`() {
        listOf("小组件", "白名单", "whitelist").forEach {
            assertMatchesDestination(it, SettingsSection.SCREENS_WIDGET, "widget")
        }
        listOf("仪表盘", "cluster").forEach {
            assertMatchesDestination(it, SettingsSection.SCREENS_WIDGET, "cluster")
        }
        listOf("hud", "投影").forEach {
            assertMatchesDestination(it, SettingsSection.SCREENS_WIDGET, "hud")
        }
        listOf("盲区", "blind").forEach {
            assertMatchesDestination(it, SettingsSection.SCREENS_WIDGET, "blind_spot")
        }
        listOf("分屏", "split").forEach {
            assertMatchesDestination(it, SettingsSection.SCREENS_WIDGET, "split")
        }
        listOf("webhook", "遥测").forEach {
            assertMatchesDestination(it, SettingsSection.DATA_SERVICES, "webhook")
        }
        listOf("备份", "预设", "backup").forEach {
            assertMatchesDestination(it, SettingsSection.DATA_SERVICES, "backup")
        }
    }
}
