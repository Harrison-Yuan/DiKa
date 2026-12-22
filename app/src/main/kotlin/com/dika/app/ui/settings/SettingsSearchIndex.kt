package com.dika.app.ui.settings

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.ui.graphics.vector.ImageVector
import com.dika.app.R
import java.util.Locale

/** Top-level Settings sections, all of them visible in the rail. */
enum class SettingsSection(@StringRes val labelRes: Int, val icon: ImageVector) {
    STATUS(R.string.settings_section_status_title, Icons.Outlined.MonitorHeart),
    APPEARANCE(R.string.settings_section_appearance_title, Icons.Outlined.Palette),
    CAR_TARIFFS(R.string.settings_section_car_tariffs_title, Icons.Outlined.DirectionsCar),
    ASSISTANT(R.string.settings_section_assistant_title, Icons.Outlined.Mic),
    SCREENS_WIDGET(R.string.settings_section_screens_widget_title, Icons.Outlined.Widgets),
    DATA_SERVICES(R.string.settings_section_data_services_title, Icons.Outlined.CloudSync),
    HELP_ABOUT(R.string.settings_section_help_about_title, Icons.Outlined.Info),
}

/** Target location inside Settings, optionally deep-linking into a subpage. */
data class SettingsDestination(
    val section: SettingsSection,
    val subpage: String? = null,
)

/**
 * One searchable setting entry mapped to its [SettingsDestination].
 *
 * [titleRes] is the localized label shown in results; [titleZh]/[titleEn] mirror the Chinese and
 * English resources so matching works without a Context.
 */
data class SettingsSearchEntry(
    val id: String,
    val destination: SettingsDestination,
    @StringRes val titleRes: Int,
    val titleZh: String,
    val titleEn: String,
    val keywords: List<String>,
)

/**
 * Static in-memory search index across every Settings section and their subpages.
 */
object SettingsSearchIndex {

    const val SUBPAGE_WIDGET = "widget"
    const val SUBPAGE_CLUSTER = "cluster"
    const val SUBPAGE_HUD = "hud"
    const val SUBPAGE_BLIND_SPOT = "blind_spot"
    const val SUBPAGE_SPLIT = "split"
    const val SUBPAGE_WEBHOOK = "webhook"
    const val SUBPAGE_BACKUP = "backup"
    const val SUBPAGE_CHANGELOG = "changelog"
    const val SUBPAGE_GUIDE = "guide"
    const val SUBPAGE_YEAR_IN_REVIEW = "year_in_review_2026"

    private const val SCORE_EXACT_TITLE = 100
    private const val SCORE_PREFIX_TITLE = 80
    private const val SCORE_CONTAINS_TITLE = 60
    private const val SCORE_EXACT_KEYWORD = 50
    private const val SCORE_PREFIX_KEYWORD = 40
    private const val SCORE_CONTAINS_KEYWORD = 25
    private const val SCORE_MULTI_TOKEN = 15

    val entries: List<SettingsSearchEntry> = listOf(
        // STATUS
        SettingsSearchEntry(
            id = "status_services",
            destination = SettingsDestination(SettingsSection.STATUS),
            titleRes = R.string.settings_status_services_header,
            titleZh = "服务状态",
            titleEn = "Service status",
            keywords = listOf("状态", "服务", "自启动", "在线", "status", "autostart", "services"),
        ),
        SettingsSearchEntry(
            id = "status_hu_monitor",
            destination = SettingsDestination(SettingsSection.STATUS),
            titleRes = R.string.settings_hu_monitor_header,
            titleZh = "车机资源监控",
            titleEn = "Head-unit monitor",
            keywords = listOf(
                "监控",
                "处理器",
                "cpu",
                "ram",
                "内存",
                "温度",
                "进程",
                "monitor",
                "memory",
                "temperature",
            ),
        ),
        SettingsSearchEntry(
            id = "status_adb",
            destination = SettingsDestination(SettingsSection.STATUS),
            titleRes = R.string.settings_car_system_header,
            titleZh = "车机系统",
            titleEn = "Car system",
            keywords = listOf(
                "adb",
                "恢复",
                "云端",
                "wi-fi",
                "时区",
                "旋钮",
                "音量按钮",
                "车机系统",
                "重启",
                "cloud",
                "timezone",
                "notification",
            ),
        ),
        SettingsSearchEntry(
            id = "status_logs_support",
            destination = SettingsDestination(SettingsSection.STATUS),
            titleRes = R.string.settings_log_recording_start_button,
            titleZh = "录制日志",
            titleEn = "Record logs",
            keywords = listOf(
                "日志",
                "录制",
                "摘要",
                "支持",
                "诊断",
                "qr",
                "fid",
                "转储",
                "log",
                "logs",
                "diagnostics",
                "support",
            ),
        ),

        // APPEARANCE
        SettingsSearchEntry(
            id = "appearance_theme",
            destination = SettingsDestination(SettingsSection.APPEARANCE),
            titleRes = R.string.settings_theme_header,
            titleZh = "外观主题",
            titleEn = "Theme",
            keywords = listOf("主题", "日间", "夜间", "深色", "浅色", "外观", "theme", "dark", "light", "auto"),
        ),
        SettingsSearchEntry(
            id = "appearance_car_visual",
            destination = SettingsDestination(SettingsSection.APPEARANCE),
            titleRes = R.string.settings_car_visual_header,
            titleZh = "主页车型展示",
            titleEn = "Car on Dashboard",
            keywords = listOf(
                "汽车",
                "车型",
                "模型",
                "轮廓",
                "背景",
                "照片",
                "car",
                "model",
                "silhouette",
                "background",
                "photo",
            ),
        ),
        SettingsSearchEntry(
            id = "appearance_language_font",
            destination = SettingsDestination(SettingsSection.APPEARANCE),
            titleRes = R.string.settings_language_title,
            titleZh = "语言",
            titleEn = "Language",
            keywords = listOf("语言", "字体", "大小", "文字", "文本", "language", "font", "scale"),
        ),
        SettingsSearchEntry(
            id = "appearance_units_currency",
            destination = SettingsDestination(SettingsSection.APPEARANCE),
            titleRes = R.string.settings_app_units_header,
            titleZh = "单位与货币",
            titleEn = "Units & currency",
            keywords = listOf(
                "单位",
                "公里",
                "英里",
                "bar",
                "psi",
                "压力",
                "货币",
                "units",
                "currency",
                "pressure",
            ),
        ),

        // CAR_TARIFFS
        SettingsSearchEntry(
            id = "car_battery_connector",
            destination = SettingsDestination(SettingsSection.CAR_TARIFFS),
            titleRes = R.string.settings_battery_section_header,
            titleZh = "电池与电价",
            titleEn = "Battery and tariffs",
            keywords = listOf("电池", "容量", "接口", "充电", "充电口", "battery", "capacity", "connector", "gbt", "ccs"),
        ),
        SettingsSearchEntry(
            id = "car_tariffs",
            destination = SettingsDestination(SettingsSection.CAR_TARIFFS),
            titleRes = R.string.settings_tariff_periods_title,
            titleZh = "电价与时段",
            titleEn = "Tariffs and periods",
            keywords = listOf("电价", "时段", "价格", "油价", "损耗", "tariff", "tariffs", "price", "fuel"),
        ),
        SettingsSearchEntry(
            id = "car_consumption_range",
            destination = SettingsDestination(SettingsSection.CAR_TARIFFS),
            titleRes = R.string.settings_consumption_section_header,
            titleZh = "能耗阈值",
            titleEn = "Consumption thresholds",
            keywords = listOf("能耗", "续航", "里程", "表格", "计算", "consumption", "range"),
        ),

        // ASSISTANT
        SettingsSearchEntry(
            id = "assistant_voice",
            destination = SettingsDestination(SettingsSection.ASSISTANT),
            titleRes = R.string.settings_section_assistant_title,
            titleZh = "语音助手",
            titleEn = "Voice assistant",
            keywords = listOf(
                "语音",
                "助手",
                "助理",
                "麦克风",
                "播报",
                "识别",
                "openrouter",
                "模型",
                "voice",
                "assistant",
                "tts",
                "asr",
            ),
        ),

        // SCREENS_WIDGET
        SettingsSearchEntry(
            id = "screens_widget",
            destination = SettingsDestination(SettingsSection.SCREENS_WIDGET, SUBPAGE_WIDGET),
            titleRes = R.string.settings_widget_section_header,
            titleZh = "悬浮小组件",
            titleEn = "Floating widget",
            keywords = listOf(
                "小组件",
                "悬浮窗",
                "白名单",
                "黑名单",
                "隐藏",
                "透明度",
                "缩放",
                "youtube",
                "点击",
                "widget",
                "whitelist",
                "blacklist",
                "overlay",
            ),
        ),
        SettingsSearchEntry(
            id = "screens_cluster",
            destination = SettingsDestination(SettingsSection.SCREENS_WIDGET, SUBPAGE_CLUSTER),
            titleRes = R.string.settings_screens_tile_cluster,
            titleZh = "仪表盘",
            titleEn = "Cluster",
            keywords = listOf(
                "仪表",
                "仪表盘",
                "导航",
                "音乐",
                "星标",
                "cluster",
                "mirror",
                "music",
            ),
        ),
        SettingsSearchEntry(
            id = "screens_hud",
            destination = SettingsDestination(SettingsSection.SCREENS_WIDGET, SUBPAGE_HUD),
            titleRes = R.string.settings_screens_tile_hud,
            titleZh = "HUD 抬头显示",
            titleEn = "HUD projection",
            keywords = listOf("hud", "投影", "挡风玻璃", "标志", "限速", "检测", "projection", "glass", "speed sign"),
        ),
        SettingsSearchEntry(
            id = "screens_blind_spot",
            destination = SettingsDestination(SettingsSection.SCREENS_WIDGET, SUBPAGE_BLIND_SPOT),
            titleRes = R.string.settings_screens_tile_blind_spot,
            titleZh = "盲区影像",
            titleEn = "Blind spot",
            keywords = listOf("盲区", "盲区影像", "摄像头", "转向灯", "blind", "blind spot", "camera"),
        ),
        SettingsSearchEntry(
            id = "screens_split",
            destination = SettingsDestination(SettingsSection.SCREENS_WIDGET, SUBPAGE_SPLIT),
            titleRes = R.string.settings_screens_tile_split,
            titleZh = "分屏",
            titleEn = "Split screen",
            keywords = listOf("分屏", "分割屏幕", "应用对", "split", "freeform"),
        ),

        // DATA_SERVICES
        SettingsSearchEntry(
            id = "data_webhook",
            destination = SettingsDestination(SettingsSection.DATA_SERVICES, SUBPAGE_WEBHOOK),
            titleRes = R.string.settings_data_tile_webhook,
            titleZh = "Webhook",
            titleEn = "Webhook",
            keywords = listOf("webhook", "url", "http", "密钥", "端点", "遥测", "endpoint", "telemetry"),
        ),
        SettingsSearchEntry(
            id = "data_backup",
            destination = SettingsDestination(SettingsSection.DATA_SERVICES, SUBPAGE_BACKUP),
            titleRes = R.string.settings_data_tile_backup,
            titleZh = "备份与预设",
            titleEn = "Backups & presets",
            keywords = listOf(
                "备份",
                "恢复",
                "预设",
                "自动保存",
                "backup",
                "restore",
                "preset",
            ),
        ),

        // HELP_ABOUT
        SettingsSearchEntry(
            id = "help_changelog",
            destination = SettingsDestination(SettingsSection.HELP_ABOUT, SUBPAGE_CHANGELOG),
            titleRes = R.string.docs_changelog_title,
            titleZh = "更新日志",
            titleEn = "What's new",
            keywords = listOf(
                "更新日志",
                "更新内容",
                "变更",
                "版本",
                "历史",
                "新功能",
                "changelog",
                "release notes",
                "history",
                "更新",
            ),
        ),
        SettingsSearchEntry(
            id = "help_guide",
            destination = SettingsDestination(SettingsSection.HELP_ABOUT, SUBPAGE_GUIDE),
            titleRes = R.string.docs_guide_title,
            titleZh = "使用指南",
            titleEn = "User guide",
            keywords = listOf(
                "指南",
                "使用指南",
                "帮助",
                "手册",
                "教程",
                "如何设置",
                "guide",
                "readme",
                "manual",
                "help",
            ),
        ),
        SettingsSearchEntry(
            id = "help_year_in_review_2026",
            destination = SettingsDestination(SettingsSection.HELP_ABOUT, SUBPAGE_YEAR_IN_REVIEW),
            titleRes = R.string.yir_settings_title,
            titleZh = "2026 年度总结",
            titleEn = "2026 Year in Review",
            keywords = listOf(
                "年度总结",
                "2026",
                "总结",
                "年度",
                "卡片",
                "year in review",
                "wrapped",
                "summary",
                "card",
            ),
        ),
        SettingsSearchEntry(
            id = "help_updates",
            destination = SettingsDestination(SettingsSection.HELP_ABOUT),
            titleRes = R.string.settings_update_dialog_title,
            titleZh = "更新",
            titleEn = "Updates",
            keywords = listOf("更新", "检查更新", "版本", "update", "updates", "version", "github"),
        ),
        SettingsSearchEntry(
            id = "help_guides_about",
            destination = SettingsDestination(SettingsSection.HELP_ABOUT),
            titleRes = R.string.settings_about_header,
            titleZh = "关于",
            titleEn = "About",
            keywords = listOf(
                "帮助",
                "指南",
                "支持",
                "关于",
                "重置",
                "诊断重置",
                "帮助与指南",
                "help",
                "guide",
                "about",
                "reset",
            ),
        ),
    )

    /** Returns up to [limit] matching entries, best score first. */
    fun search(query: String, limit: Int = 12): List<SettingsSearchEntry> {
        val normalized = query.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty() || limit <= 0) return emptyList()
        val tokens = normalized.split(Regex("\\s+")).filter { it.isNotEmpty() }

        return entries
            .asSequence()
            .mapNotNull { entry ->
                val score = scoreEntry(entry, normalized, tokens)
                if (score > 0) entry to score else null
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
            .toList()
    }

    private fun scoreEntry(entry: SettingsSearchEntry, query: String, tokens: List<String>): Int {
        val titleScore = scoreTitle(
            titleZh = entry.titleZh.lowercase(Locale.ROOT),
            titleEn = entry.titleEn.lowercase(Locale.ROOT),
            query = query,
        )
        if (titleScore > 0) return titleScore

        val keywords = entry.keywords.map { it.lowercase(Locale.ROOT) }
        val keywordScore = scoreKeywords(keywords, query)
        if (keywordScore > 0) return keywordScore

        if (tokens.size > 1 && matchesAllTokens(entry, keywords, tokens)) {
            return SCORE_MULTI_TOKEN
        }
        return 0
    }

    private fun scoreTitle(titleZh: String, titleEn: String, query: String): Int = when {
        titleZh == query || titleEn == query -> SCORE_EXACT_TITLE
        titleZh.startsWith(query) || titleEn.startsWith(query) -> SCORE_PREFIX_TITLE
        titleZh.contains(query) || titleEn.contains(query) -> SCORE_CONTAINS_TITLE
        else -> 0
    }

    private fun scoreKeywords(keywords: List<String>, query: String): Int = when {
        keywords.any { it == query } -> SCORE_EXACT_KEYWORD
        keywords.any { it.startsWith(query) } -> SCORE_PREFIX_KEYWORD
        keywords.any { it.contains(query) } -> SCORE_CONTAINS_KEYWORD
        else -> 0
    }

    private fun matchesAllTokens(
        entry: SettingsSearchEntry,
        lowerKeywords: List<String>,
        tokens: List<String>,
    ): Boolean {
        val haystack = buildString {
            append(entry.titleZh.lowercase(Locale.ROOT)).append(' ')
            append(entry.titleEn.lowercase(Locale.ROOT))
            lowerKeywords.forEach { append(' ').append(it) }
        }
        return tokens.all { haystack.contains(it) }
    }
}
