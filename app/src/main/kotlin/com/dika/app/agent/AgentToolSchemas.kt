@file:Suppress("TooManyFunctions") // Russian and Chinese schema tables are kept side by side per group
package com.dika.app.agent

import com.dika.app.data.charging.ChargeConnector
import com.dika.app.data.charging.ChargerWhere
import com.dika.voice.core.VoiceLanguage
import org.json.JSONArray
import org.json.JSONObject
import com.dika.voice.agent.DriverMemory

internal val VEHICLE_DEVICES = listOf(
    "window", "sunroof", "sunshade", "climate", "seat", "steering", "light",
    "trunk", "locks", "drive_mode", "fridge", "spoiler", "wiper", "hud", "battery_preheat",
)

internal val AUTOMATION_TRIGGER_KINDS = listOf(
    "param", "place_enter", "place_exit", "time_of_day", "time_range",
    "service_start", "network_available", "voice", "button_press",
)

internal val AUTOMATION_ACTION_KINDS = listOf(
    "param", "delay", "media_volume", "notification", "call", "navigate", "url",
    "yandex_music", "sentry", "hotspot", "screen", "app_launch", "app_close", "media_key",
    "cluster_projection", "speak", "agent_query", "split_screen", "split_screen_close",
    "split_screen_toggle", "youtube", "go_home", "go_back",
)

/**
 * Static tool schemas for the voice agent. Byte-identical across turns and rule edits so
 * LLM prompt caching stays warm; total serialized size stays compact (<= 15 KB).
 *
 * Chinese is the assistant's default and the build's target language, so it gets its own
 * Chinese descriptions (and no China-unavailable YouTube tool). Other languages keep the
 * original Russian schema for compatibility with the upstream test corpus.
 */
internal fun agentToolSchemas(
    includeAutomationTools: Boolean,
    language: VoiceLanguage = VoiceLanguage.RU,
): JSONArray = if (language == VoiceLanguage.ZH) {
    chineseToolSchemas(includeAutomationTools)
} else {
    russianToolSchemas(includeAutomationTools)
}

private fun russianToolSchemas(includeAutomationTools: Boolean): JSONArray = JSONArray().apply {
    addVehicleAndStatsSchemas()
    addControlSchemas()
    addMediaAndAppSchemas()
    addNavigationSchemas()
    addInfoSchemas()
    addAutomationSchemas(includeAutomationTools)
    addPlaceAndMemorySchemas(includeAutomationTools)
}

private fun chineseToolSchemas(includeAutomationTools: Boolean): JSONArray = JSONArray().apply {
    addZhVehicleAndStatsSchemas()
    addZhControlSchemas()
    addZhMediaAndAppSchemas()
    addZhNavigationSchemas()
    addZhInfoSchemas()
    addZhAutomationSchemas(includeAutomationTools)
    addZhPlaceAndMemorySchemas(includeAutomationTools)
}

private fun JSONArray.addVehicleAndStatsSchemas() {
    val range = JSONObject()
        .put("period", prop("string", "day/week/month", listOf("day", "week", "month")))
        .put("from", prop("string", "ГГГГ-ММ-ДД"))
        .put("to", prop("string", "ГГГГ-ММ-ДД"))
    val tripProps = JSONObject()
        .put("mode", prop("string", "summary/recent/counters/tariffs", listOf("summary", "recent", "counters", "tariffs")))
        .put("limit", prop("integer", "1..5"))
        .put("period", prop("string", "day/week/month", listOf("day", "week", "month")))
        .put("from", prop("string", "ГГГГ-ММ-ДД"))
        .put("to", prop("string", "ГГГГ-ММ-ДД"))
    put(tool("get_vehicle_state", "Состояние авто: SOC, зарядка (кВт/V/I), запас, климат, окна, двери, багажники, шины, свет, GPS, Место. age_s>60 — устарели.", JSONObject(), emptyList()))
    put(tool(
        "get_car_health",
        "Диагностика (только чтение): ТО, ошибки приборки, сохранённый DTC-скан, TPMS, изоляция/калибровка батареи, t° моторов, PM2.5.",
        JSONObject().put("section", prop("string", enum = listOf("all", "maintenance", "dtc", "tpms", "battery", "motors", "air"))),
        emptyList(),
    ))
    put(tool("query_trips", "Поездки: итог за период (summary), последние (recent), TRIP 1/2 (counters), тарифы (tariffs).", tripProps, emptyList()))
    put(tool("query_charges", "Статистика зарядок (AC/DC) за период или даты from/to.", range, emptyList()))
    put(tool(
        "add_charge",
        "Записать зарядку: soc_start+soc_end или kwh. Прочитай итог.",
        JSONObject()
            .put("type", prop("string", "AC (умолч.) / DC", listOf("AC", "DC")))
            .put("soc_start", prop("integer"))
            .put("soc_end", prop("integer"))
            .put("kwh", prop("number"))
            .put("tariff", prop("number"))
            .put("date", prop("string", "ГГГГ-ММ-ДД")),
        emptyList(),
    ))
    put(tool(
        "get_stats_summary",
        "Динамика расхода и поездок (текущий период к прошлому) + выводы локальных инсайтов.",
        JSONObject().put("period", prop("string", "week=7д, month=30д", listOf("week", "month"))),
        emptyList(),
    ))
}

private fun JSONArray.addZhVehicleAndStatsSchemas() {
    val range = JSONObject()
        .put("period", prop("string", "day/week/month", listOf("day", "week", "month")))
        .put("from", prop("string", "YYYY-MM-DD"))
        .put("to", prop("string", "YYYY-MM-DD"))
    val tripProps = JSONObject()
        .put("mode", prop("string", "summary/recent/counters/tariffs", listOf("summary", "recent", "counters", "tariffs")))
        .put("limit", prop("integer", "1..5"))
        .put("period", prop("string", "day/week/month", listOf("day", "week", "month")))
        .put("from", prop("string", "YYYY-MM-DD"))
        .put("to", prop("string", "YYYY-MM-DD"))
    put(tool("get_vehicle_state", "车辆状态：SOC 电量、充电（kW/V/I）、续航、空调、车窗、车门、后备箱、胎压、灯光、GPS、地点。age_s>60 表示数据已过期。", JSONObject(), emptyList()))
    put(tool(
        "get_car_health",
        "车辆诊断（只读）：保养、仪表故障、已保存的 DTC 扫描、胎压 TPMS、电池绝缘/校准、电机温度、PM2.5。",
        JSONObject().put("section", prop("string", enum = listOf("all", "maintenance", "dtc", "tpms", "battery", "motors", "air"))),
        emptyList(),
    ))
    put(tool("query_trips", "行程：按周期汇总（summary）、最近行程（recent）、TRIP 1/2（counters）、电价（tariffs）。", tripProps, emptyList()))
    put(tool("query_charges", "按周期或 from/to 日期统计充电记录（AC/DC）。", range, emptyList()))
    put(tool(
        "add_charge",
        "记录一次充电：soc_start+soc_end 或 kwh。请读出结果。",
        JSONObject()
            .put("type", prop("string", "AC（默认）/ DC", listOf("AC", "DC")))
            .put("soc_start", prop("integer"))
            .put("soc_end", prop("integer"))
            .put("kwh", prop("number"))
            .put("tariff", prop("number"))
            .put("date", prop("string", "YYYY-MM-DD")),
        emptyList(),
    ))
    put(tool(
        "get_stats_summary",
        "能耗与行程趋势（本期与上期对比）+ 本地洞察结论。",
        JSONObject().put("period", prop("string", "week=近 7 天，month=近 30 天", listOf("week", "month"))),
        emptyList(),
    ))
}

private fun JSONArray.addControlSchemas() {
    put(tool(
        "vehicle_control",
        "Управление авто. Окна: open/half/vent (без %). " +
            "window(all/front/rear/driver/passenger/rear_left/rear_right, open/close/half/vent); " +
            "sunroof/sunshade(open/close/half/vent/stop/comfort); " +
            "climate(on/off/set_temp 16..33/fan 1..7, target: mirror/defrost_front/recirc/wind_*/auto/flow); " +
            "seat(driver/passenger heat/vent 0..5; rear_left/rear_right heat 0..2); steering(heat 0..5/off); " +
            "light(ambient/drl/interior/hazard/rear_logo, on/off); trunk(rear/front, open/close); locks(lock/unlock); " +
            "drive_mode(eco/normal/sport/snow/sand/mud/mountain/rock/smart); fridge(cool -6..6/heat 35..50/off); " +
            "spoiler(up/down/auto); wiper(up/park); hud/battery_preheat(on/off).",
        JSONObject()
            .put("device", prop("string", enum = VEHICLE_DEVICES))
            .put("target", prop("string", "Зона/элемент"))
            .put("action", prop("string", "Действие или режим"))
            .put("value", prop("integer", "Числовое значение")),
        listOf("device", "action"),
    ))
    put(tool(
        "headunit_control",
        "ГУ: home, back, sentry (охрана), hotspot (Wi-Fi), screen (экран), cluster_projection (приборка), set_theme (тема auto/dark/light).",
        JSONObject()
            .put("action", prop("string", enum = listOf("home", "back", "sentry", "hotspot", "screen", "cluster_projection", "set_theme")))
            .put("on", prop("boolean", "вкл/выкл"))
            .put("theme", prop("string", enum = listOf("auto", "dark", "light"))),
        listOf("action"),
    ))
    put(tool("media_volume", "Громкость: число, +N/-N, mute, unmute.", JSONObject().put("op", prop("string")), listOf("op")))
    put(tool(
        "media_control",
        "Медиаплеер: play, pause, next, previous, now_playing (что сейчас играет).",
        JSONObject().put("action", prop("string", enum = listOf("play", "pause", "next", "previous", "now_playing"))),
        listOf("action"),
    ))
}

private fun JSONArray.addZhControlSchemas() {
    put(tool(
        "vehicle_control",
        "车辆控制。车窗：open/half/vent（不带百分比）。" +
            "window(all/front/rear/driver/passenger/rear_left/rear_right, open/close/half/vent)；" +
            "sunroof/sunshade(open/close/half/vent/stop/comfort)；" +
            "climate(on/off/set_temp 16..33/fan 1..7, target: mirror/defrost_front/recirc/wind_*/auto/flow)；" +
            "seat(driver/passenger heat/vent 0..5; rear_left/rear_right heat 0..2)；steering(heat 0..5/off)；" +
            "light(ambient/drl/interior/hazard/rear_logo, on/off)；trunk(rear/front, open/close)；locks(lock/unlock)；" +
            "drive_mode(eco/normal/sport/snow/sand/mud/mountain/rock/smart)；fridge(cool -6..6/heat 35..50/off)；" +
            "spoiler(up/down/auto)；wiper(up/park)；hud/battery_preheat(on/off)。",
        JSONObject()
            .put("device", prop("string", enum = VEHICLE_DEVICES))
            .put("target", prop("string", "区域或部件"))
            .put("action", prop("string", "动作或模式"))
            .put("value", prop("integer", "数值")),
        listOf("device", "action"),
    ))
    put(tool(
        "headunit_control",
        "车机：home、back、sentry（哨兵）、hotspot（Wi-Fi 热点）、screen（屏幕）、cluster_projection（仪表投射）、set_theme（主题 auto/dark/light）。",
        JSONObject()
            .put("action", prop("string", enum = listOf("home", "back", "sentry", "hotspot", "screen", "cluster_projection", "set_theme")))
            .put("on", prop("boolean", "开/关"))
            .put("theme", prop("string", enum = listOf("auto", "dark", "light"))),
        listOf("action"),
    ))
    put(tool("media_volume", "音量：数字、+N/-N、mute、unmute。", JSONObject().put("op", prop("string")), listOf("op")))
    put(tool(
        "media_control",
        "媒体播放器：play、pause、next、previous、now_playing（当前播放内容）。",
        JSONObject().put("action", prop("string", enum = listOf("play", "pause", "next", "previous", "now_playing"))),
        listOf("action"),
    ))
}

private fun JSONArray.addMediaAndAppSchemas() {
    put(tool(
        "play_music",
        "Яндекс Музыка: без query — Моя волна; с query — трек/артист.",
        JSONObject()
            .put("query", prop("string"))
            .put("mode", prop("string", enum = listOf("play", "search"))),
        emptyList(),
    ))
    put(tool(
        "youtube",
        "YouTube: включить или найти видео.",
        JSONObject()
            .put("query", prop("string"))
            .put("mode", prop("string", enum = listOf("play", "search"))),
        listOf("query"),
    ))
    put(tool("launch_app", "Запустить приложение по названию (навигатор, музыка, камера, браузер, ютуб, настройки, файлы, АБРП, телефон).", JSONObject().put("name", prop("string")), listOf("name")))
    put(tool(
        "close_app",
        "Закрыть (выйти из) приложение по названию: «退出网易云», «закрой музыку». " +
            "На «выйди/вернись» без названия приложения - headunit_control back. " +
            "Навигатор на «отмени/закрой/выйди из навигации» НЕ закрывай: отправь " +
            "headunit_control back, карта должна остаться открытой.",
        JSONObject().put("name", prop("string")),
        listOf("name"),
    ))
    put(tool(
        "split_screen",
        "Сплит 1/3+2/3: start (narrow_app+wide_app или пусто=посл. пара), mirror, swap, change(side+app), exit.",
        JSONObject()
            .put("action", prop("string", enum = listOf("start", "mirror", "swap", "change", "exit")))
            .put("narrow_app", prop("string"))
            .put("wide_app", prop("string"))
            .put("side", prop("string", enum = listOf("left", "right")))
            .put("app", prop("string")),
        listOf("action"),
    ))
    put(tool("end_conversation", "Закрыть помощника ТОЛЬКО по прямой просьбе («выключись», «хватит»). Ответь коротким прощанием.", JSONObject(), emptyList()))
}

private fun JSONArray.addZhMediaAndAppSchemas() {
    put(tool(
        "play_music",
        "播放音乐：不带 query 时打开已安装的音乐应用（优先网易云音乐、QQ 音乐、Yandex Music）；带 query 时按歌名或歌手搜索并播放。",
        JSONObject()
            .put("query", prop("string"))
            .put("mode", prop("string", "play=直接播放，search=只打开搜索", listOf("play", "search"))),
        emptyList(),
    ))
    put(tool("launch_app", "按名称启动应用（导航/高德地图、音乐、相机、浏览器、设置、文件、电话等车机应用）。", JSONObject().put("name", prop("string")), listOf("name")))
    put(tool(
        "close_app",
        "按名称关闭（退出）应用，例如「退出网易云」「关掉音乐」。没给应用名的「退出/返回」用 headunit_control back。" +
            "导航说「取消/退出导航」时不要关闭导航应用：发送 headunit_control back，让地图留在屏幕上。",
        JSONObject().put("name", prop("string")),
        listOf("name"),
    ))
    put(tool(
        "split_screen",
        "分屏 1/3+2/3：start（narrow_app+wide_app，留空=上次组合）、mirror、swap、change(side+app)、exit。",
        JSONObject()
            .put("action", prop("string", enum = listOf("start", "mirror", "swap", "change", "exit")))
            .put("narrow_app", prop("string"))
            .put("wide_app", prop("string"))
            .put("side", prop("string", enum = listOf("left", "right")))
            .put("app", prop("string")),
        listOf("action"),
    ))
    put(tool("end_conversation", "仅在用户明确要求时结束助手（如「关闭」「退出」「不用了」）。用一句简短告别回复。", JSONObject(), emptyList()))
}

private fun JSONArray.addNavigationSchemas() {
    put(tool(
        "navigate_to",
        "Маршрут (в т.ч. Дом/Работа). enough=false или charge_note — предупреди и предложи find_chargers. Без маршрута — show_on_map.",
        JSONObject()
            .put("destination", prop("string"))
            .put("lat", prop("number"))
            .put("lon", prop("number"))
            .put("go", prop("boolean", "true=поехали")),
        emptyList(),
    ))
    put(tool(
        "show_on_map",
        "Карта без маршрута: mode=search (query) или mode=point (destination или lat/lon).",
        JSONObject()
            .put("mode", prop("string", enum = listOf("search", "point")))
            .put("query", prop("string"))
            .put("destination", prop("string"))
            .put("lat", prop("number"))
            .put("lon", prop("number")),
        listOf("mode"),
    ))
    put(tool(
        "find_chargers",
        "Зарядки (РБ: BETA с живыми статусами, иначе OSM). where=ahead («по пути») или around; выбор — navigate_to(lat,lon).",
        JSONObject()
            .put("city", prop("string"))
            .put("radius_km", prop("integer", "1..100"))
            .put("connector", prop("string", enum = ChargeConnector.entries.map { it.label }))
            .put("where", prop("string", enum = ChargerWhere.entries.map { it.code })),
        emptyList(),
    ))
    put(tool("range_to_destination", "Хватит ли заряда до точки (примерно ×1.25). reserve_km<20% — предложи зарядку.", JSONObject().put("destination", prop("string")), listOf("destination")))
}

private fun JSONArray.addZhNavigationSchemas() {
    put(tool(
        "navigate_to",
        "规划路线（包括回家/去公司）。enough=false 或 charge_note 时先提醒并建议调用 find_chargers。不规划路线时改用 show_on_map。",
        JSONObject()
            .put("destination", prop("string"))
            .put("lat", prop("number"))
            .put("lon", prop("number"))
            .put("go", prop("boolean", "true=开始导航")),
        emptyList(),
    ))
    put(tool(
        "show_on_map",
        "只在地图查看：mode=search（query）或 mode=point（destination 或 lat/lon）。",
        JSONObject()
            .put("mode", prop("string", enum = listOf("search", "point")))
            .put("query", prop("string"))
            .put("destination", prop("string"))
            .put("lat", prop("number"))
            .put("lon", prop("number")),
        listOf("mode"),
    ))
    put(tool(
        "find_chargers",
        "查找充电站（数据来自 OpenStreetMap/Overpass）。where=ahead 表示顺路，around 表示附近；选定站点后用 navigate_to(lat,lon) 导航。",
        JSONObject()
            .put("city", prop("string"))
            .put("radius_km", prop("integer", "1..100"))
            .put("connector", prop("string", enum = ChargeConnector.entries.map { it.label }))
            .put("where", prop("string", enum = ChargerWhere.entries.map { it.code })),
        emptyList(),
    ))
    put(tool("range_to_destination", "估算到目的地的电量是否够用（约按 ×1.25 路程系数）。reserve_km<20% 时建议充电。", JSONObject().put("destination", prop("string")), listOf("destination")))
}

private fun JSONArray.addInfoSchemas() {
    // Honest about the current state: the hub has no guidance source until an AMap reader lands,
    // so this usually errors. The tool stays — it reads the hub, which is what a new source feeds.
    put(tool("get_route_info", "Ведение Навигатора: манёвр, остаток, ETA, лимит скорости, SOC, energy_estimate. Может ответить «данных нет» — ведение доступно не всегда; тогда не выдумывай маршрут, скажи как есть.", JSONObject(), emptyList()))
    put(tool("get_weather", "Погода сейчас и 3 дня. Без city — по GPS.", JSONObject().put("city", prop("string")), emptyList()))
    put(tool(
        "where_am_i",
        "Где авто: ближайшие нас. пункты (OSM) до центра. Известны центры: насколько близко, а не в каком месте она. На \"где я\"; не ищи координаты через web_search.",
        JSONObject(), emptyList(),
    ))
    put(tool("web_search", "Поиск в интернете вне других инструментов.", JSONObject().put("query", prop("string")), listOf("query")))
    put(tool(
        "get_app_status",
        "Статус служб DiKa и (include_hu_load=true) нагрузка ГУ (CPU/RAM/t°/топ-3). Только чтение.",
        JSONObject().put("include_hu_load", prop("boolean")),
        emptyList(),
    ))
    put(tool(
        "search_app_help",
        "Офлайн-поиск по справке и (include_changelog=true) списку изменений DiKa.",
        JSONObject()
            .put("query", prop("string"))
            .put("include_changelog", prop("boolean")),
        listOf("query"),
    ))
    put(tool(
        "get_app_changelog",
        "Что нового в версиях DiKa (офлайн). Без параметров — текущая/последняя версия.",
        JSONObject()
            .put("version", prop("string"))
            .put("count", prop("integer")),
        emptyList(),
    ))
}

private fun JSONArray.addZhInfoSchemas() {
    put(tool("get_route_info", "导航引导信息：下一步动作、剩余距离、ETA、限速、SOC、energy_estimate。可能返回「无数据」——导航引导并非始终可用；此时不要编造路线，如实说明。", JSONObject(), emptyList()))
    put(tool("get_weather", "当前天气和未来 3 天。不带 city 时按 GPS 定位。", JSONObject().put("city", prop("string")), emptyList()))
    put(tool(
        "where_am_i",
        "车辆位置：最近的居民点（OSM）及到中心的距离。只给到中心的距离，不表示车在某个居民点内。用户问「我在哪」时调用；不要用 web_search 查坐标。",
        JSONObject(), emptyList(),
    ))
    put(tool("web_search", "联网搜索其他工具无法回答的信息（仅主连接为 OpenRouter 时可用）。", JSONObject().put("query", prop("string")), listOf("query")))
    put(tool(
        "get_app_status",
        "DiKa 服务状态；include_hu_load=true 时返回车机负载（CPU/RAM/温度/Top3）。只读。",
        JSONObject().put("include_hu_load", prop("boolean")),
        emptyList(),
    ))
    put(tool(
        "search_app_help",
        "离线搜索 DiKa 使用帮助（include_changelog=true 时包含更新日志）。",
        JSONObject()
            .put("query", prop("string"))
            .put("include_changelog", prop("boolean")),
        listOf("query"),
    ))
    put(tool(
        "get_app_changelog",
        "查看 DiKa 版本的更新内容（离线）。不带参数返回当前/最新版本。",
        JSONObject()
            .put("version", prop("string"))
            .put("count", prop("integer")),
        emptyList(),
    ))
}

private fun JSONArray.addAutomationSchemas(includeAutomationTools: Boolean) {
    if (includeAutomationTools) {
        put(tool("run_automation", "Запустить автоматизацию по имени.", JSONObject().put("name", prop("string", "Имя правила")), listOf("name")))
    }
    put(tool("list_automations", "Список автоматизаций с триггерами, действиями и последним запуском.", JSONObject(), emptyList()))
    if (!includeAutomationTools) return
    put(tool(
        "set_automation_enabled",
        "Включить/выключить автоматизацию по имени.",
        JSONObject().put("name", prop("string")).put("enabled", prop("boolean")),
        listOf("name", "enabled"),
    ))
    put(tool("get_automation_builder_guide", "Справочник param/operator/enum/actions/command_id для create_automation.", JSONObject(), emptyList()))
    put(tool(
        "create_automation",
        "Создать правило (1 триггер + действия). Для точных param/operator/actions/command_id вызови get_automation_builder_guide.",
        JSONObject()
            .put("name", prop("string"))
            .put("trigger", JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()
                    .put("kind", prop("string", enum = AUTOMATION_TRIGGER_KINDS))
                    .put("param", prop("string"))
                    .put("operator", prop("string"))
                    .put("value", JSONObject().put("anyOf", JSONArray(listOf(
                        prop("string"),
                        prop("string", enum = listOf("dawn", "day", "dusk", "night")),
                    ))))
                    .put("place_name", prop("string"))
                    .put("phrase", prop("string"))
                    .put("button", prop("integer"))
                    .put("weekdays", JSONObject().put("type", "array").put("items", prop("integer"))))
                .put("required", JSONArray(listOf("kind"))))
            .put("actions", JSONObject()
                .put("type", "array")
                .put("items", JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject().put("kind", prop("string")))
                    .put("required", JSONArray(listOf("kind")))))
            .put("cooldown_seconds", prop("integer"))
            .put("play_sound", prop("boolean")),
        listOf("name", "trigger", "actions"),
    ))
}

private fun JSONArray.addZhAutomationSchemas(includeAutomationTools: Boolean) {
    if (includeAutomationTools) {
        put(tool("run_automation", "按名称运行自动化。", JSONObject().put("name", prop("string", "规则名称")), listOf("name")))
    }
    put(tool("list_automations", "列出自动化规则及其触发器、动作和最近运行结果。", JSONObject(), emptyList()))
    if (!includeAutomationTools) return
    put(tool(
        "set_automation_enabled",
        "按名称启用/停用自动化。",
        JSONObject().put("name", prop("string")).put("enabled", prop("boolean")),
        listOf("name", "enabled"),
    ))
    put(tool("get_automation_builder_guide", "创建自动化时用的 param/operator/enum/actions/command_id 参考。", JSONObject(), emptyList()))
    put(tool(
        "create_automation",
        "创建规则（1 个触发器 + 多个动作）。准确的 param/operator/actions/command_id 请先调用 get_automation_builder_guide。",
        JSONObject()
            .put("name", prop("string"))
            .put("trigger", JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()
                    .put("kind", prop("string", enum = AUTOMATION_TRIGGER_KINDS))
                    .put("param", prop("string"))
                    .put("operator", prop("string"))
                    .put("value", JSONObject().put("anyOf", JSONArray(listOf(
                        prop("string"),
                        prop("string", enum = listOf("dawn", "day", "dusk", "night")),
                    ))))
                    .put("place_name", prop("string"))
                    .put("phrase", prop("string"))
                    .put("button", prop("integer"))
                    .put("weekdays", JSONObject().put("type", "array").put("items", prop("integer"))))
                .put("required", JSONArray(listOf("kind"))))
            .put("actions", JSONObject()
                .put("type", "array")
                .put("items", JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject().put("kind", prop("string")))
                    .put("required", JSONArray(listOf("kind")))))
            .put("cooldown_seconds", prop("integer"))
            .put("play_sound", prop("boolean")),
        listOf("name", "trigger", "actions"),
    ))
}

private fun JSONArray.addPlaceAndMemorySchemas(includeAutomationTools: Boolean) {
    put(tool("list_places", "Список Мест (имя, координаты, радиус).", JSONObject(), emptyList()))
    put(tool(
        "create_place",
        "Сохранить Место (без lat/lon — текущий GPS).",
        JSONObject()
            .put("name", prop("string", "до 40 симв."))
            .put("lat", prop("number"))
            .put("lon", prop("number"))
            .put("radius_m", prop("integer", "20..500")),
        listOf("name"),
    ))
    if (!includeAutomationTools) return
    val slotEnum = DriverMemory.Slot.entries.map { it.key }
    put(tool(
        "remember_fact",
        "Запомнить факт о водителе (slot для имени/привычек, replace_id для правки).",
        JSONObject()
            .put("fact", prop("string"))
            .put("slot", prop("string", enum = slotEnum))
            .put("replace_id", prop("string", "ID, напр. f1")),
        listOf("fact"),
    ))
    put(tool(
        "forget_fact",
        "Забыть факт о водителе (id, slot, fact или all=true).",
        JSONObject()
            .put("id", prop("string"))
            .put("slot", prop("string", enum = slotEnum))
            .put("fact", prop("string"))
            .put("all", prop("boolean")),
        emptyList(),
    ))
}

private fun JSONArray.addZhPlaceAndMemorySchemas(includeAutomationTools: Boolean) {
    put(tool("list_places", "列出地点（名称、坐标、半径）。", JSONObject(), emptyList()))
    put(tool(
        "create_place",
        "保存地点（不填 lat/lon 时使用当前 GPS 位置）。",
        JSONObject()
            .put("name", prop("string", "最多 40 个字符"))
            .put("lat", prop("number"))
            .put("lon", prop("number"))
            .put("radius_m", prop("integer", "20..500")),
        listOf("name"),
    ))
    if (!includeAutomationTools) return
    val slotEnum = DriverMemory.Slot.entries.map { it.key }
    put(tool(
        "remember_fact",
        "记住关于驾驶员的事实（slot 用于姓名/习惯，replace_id 用于修改）。",
        JSONObject()
            .put("fact", prop("string"))
            .put("slot", prop("string", enum = slotEnum))
            .put("replace_id", prop("string", "ID，例如 f1")),
        listOf("fact"),
    ))
    put(tool(
        "forget_fact",
        "忘记关于驾驶员的事实（id、slot、fact 或 all=true）。",
        JSONObject()
            .put("id", prop("string"))
            .put("slot", prop("string", enum = slotEnum))
            .put("fact", prop("string"))
            .put("all", prop("boolean")),
        emptyList(),
    ))
}

private fun prop(type: String, desc: String? = null, enum: List<String>? = null): JSONObject = JSONObject().apply {
    put("type", type)
    if (enum != null) put("enum", JSONArray(enum))
    if (desc != null) put("description", desc)
}

private fun tool(
    name: String,
    description: String,
    properties: JSONObject,
    required: List<String>,
): JSONObject = JSONObject().apply {
    put("type", "function")
    put("function", JSONObject().apply {
        put("name", name)
        put("description", description)
        put("parameters", JSONObject().apply {
            put("type", "object")
            put("properties", properties)
            put("required", JSONArray(required))
        })
    })
}
