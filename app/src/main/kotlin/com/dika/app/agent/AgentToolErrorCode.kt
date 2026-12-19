package com.dika.app.agent

import org.json.JSONObject

/**
 * Fixed code of a tool's error for the trace. The error texts are Russian or Chinese, written for
 * the model and the driver, and some quote a name the driver said, so the text itself never goes
 * into the trace: the first rule whose fragment it contains names it, [OTHER] when none does.
 */
internal object AgentToolErrorCode {

    const val OTHER = "other"

    // Most specific first: "сервис поиска зарядок недоступен" must not read as "поиск недоступен";
    // "没有车辆数据" must not read as "数据不足". Russian fragments are kept verbatim.
    private val RULES = listOf(
        "нет данных с машины" to "no_vehicle_data",
        "没有车辆数据" to "no_vehicle_data",
        "неизвестный инструмент" to "unknown_tool",
        "未知工具" to "unknown_tool",
        "запущенной автоматизацией" to "not_in_automation",
        "自动化运行会话" to "not_in_automation",
        "внутренняя ошибка" to "internal",
        "工具内部错误" to "internal",
        "сервис карт недоступен" to "maps_unavailable",
        "地图服务不可用" to "maps_unavailable",
        "поиск населённых пунктов недоступен" to "settlements_unavailable",
        "居民点搜索服务不可用" to "settlements_unavailable",
        "сервис поиска зарядок недоступен" to "chargers_unavailable",
        "充电站搜索服务不可用" to "chargers_unavailable",
        "поиск недоступен" to "search_unavailable",
        "搜索不可用" to "search_unavailable",
        "погода недоступна" to "weather_unavailable",
        "天气不可用" to "weather_unavailable",
        "город не найден" to "city_not_found",
        "未找到城市" to "city_not_found",
        "нет GPS" to "no_gps",
        "没有 GPS" to "no_gps",
        "GPS 定位" to "no_gps",
        "не нашёл такую точку" to "place_not_found",
        "未找到该地点" to "place_not_found",
        "скорость неизвестна" to "speed_unknown",
        "车速未知" to "speed_unknown",
        "только на паркинге" to "park_required",
        "仅可在驻车时执行" to "park_required",
        "часть действий не выполнилась" to "partial",
        "部分动作未执行" to "partial",
        "автоматизация не найдена" to "automation_not_found",
        "未找到该自动化" to "automation_not_found",
        "未找到自动化" to "automation_not_found",
        "подтверждение на экране" to "needs_confirmation",
        "屏幕确认" to "needs_confirmation",
        "нет доступа" to "no_permission",
        "悬浮窗权限" to "no_permission",
        "没有权限" to "no_permission",
        "无权限" to "no_permission",
        "Навигатор" to "navigator",
        "导航" to "navigator",
        "сплит не запущен" to "split_not_running",
        "分屏未启动" to "split_not_running",
        "разделение экрана" to "split_unavailable",
        "分屏" to "split_unavailable",
        "данных" to "not_enough_data",
        "数据不足" to "not_enough_data",
        "没有续航数据" to "not_enough_data",
        "уже существует" to "exists",
        "已存在" to "exists",
        "достигнут предел" to "limit",
        "已达到" to "limit",
        "некорректн" to "bad_args",
        "参数不正确" to "bad_args",
        "坐标不正确" to "bad_args",
        "描述不正确" to "bad_args",
        "电话号码不正确" to "bad_args",
        "状态不正确" to "bad_args",
        "не указан" to "missing_args",
        "未指定" to "missing_args",
        "请指定" to "missing_args",
        "请同时指定" to "missing_args",
        "需要指定" to "missing_args",
        "需要同时提供" to "missing_args",
        "需要提供" to "missing_args",
        "укажи" to "missing_args",
        "нужны обе" to "missing_args",
        "нужен либо" to "missing_args",
        "неизвестн" to "unknown_value",
        "未知" to "unknown_value",
        "не удалось" to "failed",
        "не получилось" to "failed",
        "не выполнено" to "failed",
        "失败" to "failed",
        "未执行" to "failed",
        "没能" to "failed",
        "无法打开 YouTube" to "failed",
        "无法启动" to "failed",
        "无法从仪表盘" to "failed",
        "无法读取" to "failed",
        "无法创建" to "failed",
        "无法修改" to "failed",
    )

    /** The code of [result]'s `error`, null when the tool did not fail. */
    fun of(result: String): String? {
        val error = runCatching { JSONObject(result).optString("error") }.getOrNull()
        if (error.isNullOrEmpty()) return null
        return RULES.firstOrNull { (fragment, _) -> error.contains(fragment, ignoreCase = true) }?.second ?: OTHER
    }
}
