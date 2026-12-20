package com.dika.app.data.repository

import com.dika.app.Region
import com.dika.app.data.backup.AutoBackupPeriod
import com.dika.app.data.backup.BackupPart
import com.dika.app.data.charging.ChargeConnector
import com.dika.app.data.local.LocalePreferences
import com.dika.app.data.local.dao.SettingsDao
import com.dika.app.data.local.entity.SettingEntity
import com.dika.app.data.trips.TripAutoResetMode
import com.dika.app.data.trips.TripResetState
import com.dika.app.ui.tech.TyrePressureUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

// Russian numeric keyboards emit "71,8" — bare toDoubleOrNull() returns null
// on the comma and we fall back to the default. That made the webhook / Charges /
// SoH read the default 72.9 instead of the user's setting (issue #19).
internal fun String.parseNumericSetting(): Double? =
    replace(',', '.').trim().toDoubleOrNull()

@Singleton
open class SettingsRepository @Inject constructor(
    private val settingsDao: SettingsDao,
    private val localePreferences: LocalePreferences,
) {
    companion object {
        const val KEY_BATTERY_CAPACITY = "battery_capacity_kwh"
        const val KEY_HOME_TARIFF = "home_tariff"
        const val KEY_DC_TARIFF = "dc_tariff"
        const val KEY_UNITS = "units" // "km" or "miles"
        const val KEY_PRESSURE_UNIT = "pressure_unit" // "bar" or "psi"
        const val KEY_CURRENCY = "currency" // "BYN", "RUB", ..., or CUSTOM_CURRENCY_CODE
        /** User-typed currency symbol when KEY_CURRENCY == CUSTOM_CURRENCY_CODE. */
        const val KEY_CURRENCY_CUSTOM = "currency_custom"
        const val CUSTOM_CURRENCY_CODE = "CUSTOM"
        const val CUSTOM_CURRENCY_MAX_CHARS = 8
        /** The car's charging connector the voice agent filters stations by (ChargeConnector.key). */
        const val KEY_CHARGE_CONNECTOR = "charge_connector"
        const val KEY_TRIP_COST_TARIFF = "trip_cost_tariff" // "home", "dc", or numeric
        const val KEY_CONSUMPTION_GOOD = "consumption_good_threshold"
        const val KEY_CONSUMPTION_BAD = "consumption_bad_threshold"
        /** "auto" (historical/live blend, default) or "manual" (user temperature table). */
        const val KEY_RANGE_CALC_METHOD = "range_calc_method"
        const val KEY_MANUAL_RANGE_TABLE = "manual_range_table_json"
        const val KEY_LAST_ENERGYDATA_IMPORT_TS = "last_energydata_import_ts"
        const val KEY_SETUP_COMPLETED = "setup_completed"
        const val KEY_DEDUP_CLEANUP_DONE = "dedup_cleanup_done"
        const val KEY_ENERGY_IDS_RECYCLED = "energy_ids_recycled"
        const val KEY_IDLE_DRAIN_CLEANUP_DONE = "idle_drain_cleanup_done"
        const val KEY_CONSUMPTION_RECALC_DONE = "consumption_recalc_done"
        const val KEY_IDLE_DRAIN_V2_CLEANUP = "idle_drain_v2_cleanup"
        /** One-time repair of trips holding an impossible energydata kWh value. */
        const val KEY_ENERGY_KWH_SANITY_DONE = "energydata_kwh_sanity_v1_done"
        /** The same repair for trips TripRecorder stored before it had the ceiling (#428). */
        const val KEY_NATIVE_KWH_SANITY_DONE = "native_kwh_sanity_v1_done"
        /** DriveMode trigger value "0" (old "NORMAL") rewritten to the real NORMAL code "3". */
        const val KEY_DRIVEMODE_RULE_MIGRATION = "drivemode_rule_migration_v2"
        /** Trunk trigger value "0" (old "closed") rewritten to the real closed code "2". */
        const val KEY_TRUNK_RULE_MIGRATION = "trunk_rule_migration_v1"
        /** PowerState conditions rewritten to the DiKa start or gear D, rules needing the car off removed. */
        const val KEY_POWERSTATE_RULE_MIGRATION = "powerstate_rule_migration_v1"
        /** Telegram report actions dropped; rules left without any action removed. */
        const val KEY_TELEGRAM_RULE_MIGRATION = "telegram_rule_migration_v1"
        const val KEY_OPENROUTER_API_KEY = "openrouter_api_key"
        const val KEY_OPENROUTER_MODEL = "openrouter_model"
        // Wave J: multi-provider LLM connections for the voice agent
        /** Legacy key kept only so old backups restore it and LlmConnectionMigration can move it. */
        const val KEY_ZAI_API_KEY = "zai_api_key"
        const val KEY_CUSTOM_NAME = "custom_llm_name"
        const val KEY_CUSTOM_BASE_URL = "custom_llm_base_url"
        const val KEY_CUSTOM_API_KEY = "custom_llm_api_key"
        const val KEY_CUSTOM_MODEL = "custom_llm_model"
        /** Optional JSON object merged into every chat-completions body of the custom connection
         *  (e.g. {"thinking": false} to switch off reasoning). Blank = nothing extra. */
        const val KEY_CUSTOM_EXTRA_JSON = "custom_llm_extra_json"
        /** "openrouter" | "custom"; blank = openrouter (pre-wave-J default). */
        const val KEY_AGENT_PRIMARY_CONN = "agent_primary_conn"
        /** Same values; blank = no fallback. */
        const val KEY_AGENT_FALLBACK_CONN = "agent_fallback_conn"
        /** Per-connection connectivity-check results JSON (device state, excluded from backups). */
        const val KEY_LLM_CONNECTION_CHECKS = "llm_connection_checks"
        /** Car model name the voice agent and the telemetry payload print; free text, no picker. */
        const val KEY_CAR_MODEL_NAME = "car_model_name"
        /** Слать JSON телеметрии POST-запросом на свой URL. */
        const val KEY_WEBHOOK_ENABLED = "webhook_enabled"
        /** URL вебхука (http/https). Пустой = вебхук выключен, даже если KEY_WEBHOOK_ENABLED="true". */
        const val KEY_WEBHOOK_URL = "webhook_url"
        /** Необязательный секрет; уходит заголовком `Authorization: Bearer`. */
        const val KEY_WEBHOOK_SECRET = "webhook_secret"
        /** Отправлять GPS-координаты и курс на вебхук (opt-in, по умолчанию выкл). */
        const val KEY_WEBHOOK_SEND_LOCATION = "webhook_send_location"
        /** Upload a finished log recording to debug.cosvast.com automatically (on by default). */
        const val KEY_LOG_UPLOAD_AUTO = "log_upload_auto"
        // Automatic backup (#237). Period = AutoBackupPeriod.key; last_ts = 0 until the first export.
        const val KEY_AUTO_BACKUP_PERIOD = "auto_backup_period"
        const val KEY_AUTO_BACKUP_LAST_TS = "auto_backup_last_ts"
        /** Short result key for the Settings status line (`local_only`, `export_error`). */
        const val KEY_AUTO_BACKUP_LAST_RESULT = "auto_backup_last_result"
        /** Parts (#238) the automatic and the manual save export: BackupPart ids, comma separated. */
        const val KEY_AUTO_BACKUP_PARTS = "auto_backup_parts"
        const val KEY_MANUAL_BACKUP_PARTS = "manual_backup_parts"
        const val KEY_DATA_SOURCE = "data_source"
        /** "true" hides the native BYD voice assistant (pm disable-user); default "false". */
        const val KEY_DISABLE_NATIVE_ASSISTANT = "disable_native_assistant"
        /** Confirmed car type (VehicleKindMonitor): "EV" or "HYBRID"; absent until confirmed. */
        const val KEY_VEHICLE_KIND = "vehicle_kind"
        /** The raw words that confirmed it: "hev=…;ev=…;fuel=…". */
        const val KEY_VEHICLE_KIND_EVIDENCE = "vehicle_kind_evidence"
        /** Epoch ms of the confirmation. */
        const val KEY_VEHICLE_KIND_CONFIRMED_AT = "vehicle_kind_confirmed_at"
        const val KEY_LAST_MILEAGE_KM = "last_mileage_km"
        const val KEY_LAST_CAPACITY_KWH = "last_capacity_kwh"
        const val KEY_LAST_STATE_TS = "last_state_ts"
        // ChargingStateStore baseline. Kept separate from the old live-SOC key
        // "last_known_soc" (once overwritten on every DiPars poll) so the
        // cascade detector's pre-charging baseline survives polling and
        // runCatchUp can compute a real SOC delta on cold start.
        const val KEY_CHARGING_BASELINE_SOC = "charging_baseline_soc"
        // Set when runCatchUp saw the gun connected (a charge session is in
        // progress around the stored baseline); cleared once the session is
        // reconstructed or dismissed. Lets a later catch-up create the row
        // even if the odometer moved before the first successful run.
        const val KEY_CHARGE_PENDING = "charge_pending"
        // Persistent ring buffer of recent runCatchUp decisions (CatchUpJournal).
        // Included in the diagnostic dump — logcat rotates out the startup
        // window within minutes on DiLink, so field reports need this.
        const val KEY_CATCHUP_JOURNAL = "catchup_journal"
        /** Last positive BMS lifetime energy counter (kWh): the cycle count when the car reads none. */
        const val KEY_BMS_LIFETIME_KWH_LAST = "bms_lifetime_kwh_last"
        /** The owner's winter and summer tyre-sensor sets, TyreSetsCodec JSON; in the backup with the settings. */
        const val KEY_TYRE_SETS = "tyre_sets"
        /** Comma-separated automation rule ids in the order the driver dragged them into (#249). */
        const val KEY_AUTOMATION_RULE_ORDER = "automation_rule_order"
        const val KEY_MIGRATION_V2_4_17 = "migration_v2_4_17_done"
        const val KEY_INSIGHT_CACHE_V2_MIGRATION_DONE = "insight_cache_v2_migration_done"
        // One-shot migration flag: v2.8.1 — clear stale "DIPLUS" data_source value
        // left from pre-native-stack versions. The DataSource.DIPLUS enum was removed
        // in the native-stack migration; getDataSource() now always returns ENERGYDATA.
        const val KEY_MIGRATION_V281_DATA_SOURCE = "migration_v281_data_source_done"

        // Voice feature keys (also mirrored into SharedPreferences("voice") for SteeringWheelKeyService)
        const val KEY_VOICE_ENABLED = "voice_enabled"
        /**
         * The voice assistant is on until the owner turns it off, so an absent key means on.
         * Every reader of the mirror must use this, not its own guess: the mirror is written only
         * by [com.dika.app.ui.settings.SettingsViewModel.setVoiceEnabled], so on a fresh install the
         * key is absent and a `false` fallback silently kills PTT while the UI says "assistant on".
         */
        const val DEFAULT_VOICE_ENABLED = true
        /** "" = follow app language; "RU" or "EN" to override */
        const val KEY_VOICE_KEYCODE = "voice_keycode"
        /** Other keycodes one press of the voice button sends, comma-separated; "" when none. */
        const val KEY_VOICE_COMPANIONS = "voice_keycode_companions"
        /** Offline TTS for agent replies; also mirrored into SharedPreferences("voice") for VoiceGate. */
        const val KEY_TTS_ENABLED = "tts_enabled"
        /**
         * The wake word listens while the service runs. OFF by default (555, owner call after the
         * Song Pro field round 2026-12-20): arming the wake path arms the stock-assistant takeover
         * with it, and on a car whose assistant shares the system uid that engagement used to take
         * DiKa down within seconds of every boot — a factory default must not walk into it. The
         * driver opts in from Settings, where the coexistence branch (552+) listens beside the
         * assistant instead. Mirrored into SharedPreferences("voice") because the wake loop
         * re-reads it per audio frame.
         */
        const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
        const val DEFAULT_WAKE_WORD_ENABLED = false
        /** One of [com.dika.voice.input.WakeWords].id; absent means the default phrase. */
        const val KEY_WAKE_WORD_ID = "wake_word_id"
        /** Hits the spotter reported since install — the driver's own evidence about false wakes. */
        const val KEY_WAKE_WORD_HITS = "wake_word_hits"
        // Wave N: online TTS backends (provider selection is wired in a later task)
        const val KEY_MINIMAX_TTS_KEY = "minimax_tts_key"

        const val DEFAULT_BATTERY_CAPACITY = "72.9"
        const val DEFAULT_HOME_TARIFF = Region.HOME_TARIFF
        const val DEFAULT_DC_TARIFF = Region.DC_TARIFF
        const val DEFAULT_UNITS = "km"
        const val DEFAULT_PRESSURE_UNIT = "bar"
        const val DEFAULT_CURRENCY = Region.CURRENCY
        const val DEFAULT_CONSUMPTION_GOOD = "20"
        const val DEFAULT_CONSUMPTION_BAD = "30"
        const val RANGE_CALC_AUTO = "auto"
        const val RANGE_CALC_MANUAL = "manual"
        const val DEFAULT_RANGE_CALC_METHOD = RANGE_CALC_AUTO

        /** Consumption defaults ported from the nordpool1hprices companion app's BYD Atto 3
         *  reference table (kWh/km converted to kWh/100km to match this app's existing
         *  consumption unit). The range-at-100%-SOC column is left empty on purpose: the
         *  Atto 3 figures imply a ~57 kWh pack and would silently override the user's own
         *  battery capacity setting on every other vehicle. */
        fun defaultManualRangeTable(): List<ManualRangePoint> = listOf(
            ManualRangePoint(20, 16.3),
            ManualRangePoint(10, 18.5),
            ManualRangePoint(0, 20.6),
            ManualRangePoint(-10, 25.0),
            ManualRangePoint(-20, 27.2),
        )

        val CURRENCIES = listOf(
            // First, because resolveCurrency() falls back to CURRENCIES.first() for any code it
            // does not know: a Chinese interface whose unknown-currency fallback printed BYN (the
            // Belarusian ruble) would price every trip in a currency the owner cannot even read.
            Currency("CNY", "¥"),
            Currency("BYN", "BYN"),
            Currency("RUB", "₽"),
            Currency("UAH", "₴"),
            Currency("KZT", "₸"),
            Currency("AMD", "֏"),
            Currency("AZN", "₼"),
            Currency("GEL", "₾"),
            Currency("USD", "$"),
            Currency("EUR", "€"),
            Currency("PLN", "zł"),
            Currency("UZS", "UZS"),
            Currency("KGS", "сом"),
            Currency("MDL", "MDL"),
            Currency("RON", "lei"),
            Currency("BRL", "R$"),
            Currency("IDR", "Rp"),
        )
        fun resolveCurrency(code: String, customSymbol: String = ""): Currency {
            if (code == CUSTOM_CURRENCY_CODE) {
                val custom = customSymbol.trim().take(CUSTOM_CURRENCY_MAX_CHARS)
                if (custom.isNotEmpty()) return Currency(CUSTOM_CURRENCY_CODE, custom)
            }
            return CURRENCIES.find { it.code == code } ?: CURRENCIES.first()
        }
    }

    data class Currency(val code: String, val symbol: String)

    enum class DataSource { ENERGYDATA }

    /**
     * One row of the user-editable manual range table: consumption (and optionally the
     * vehicle's own 100%-SOC range) at a reference temperature. [ManualRangeCalculator]
     * interpolates between rows for the vehicle's current average battery temperature.
     */
    data class ManualRangePoint(
        val temperatureC: Int,
        val consumptionKwhPer100Km: Double,
        val rangeKmAt100Soc: Double? = null,
    )

    suspend fun getString(key: String, default: String): String =
        settingsDao.get(key) ?: default

    fun observeString(key: String): Flow<String?> = settingsDao.observe(key)

    suspend fun setString(key: String, value: String) =
        settingsDao.set(SettingEntity(key, value))

    /** Writes all key/value pairs in one Room transaction (all or nothing). */
    suspend fun setStrings(values: Map<String, String>) =
        settingsDao.setAll(values.map { (k, v) -> SettingEntity(k, v) })

    suspend fun getBatteryCapacity(): Double =
        getString(KEY_BATTERY_CAPACITY, DEFAULT_BATTERY_CAPACITY).parseNumericSetting() ?: 72.9

    // An unparsable stored value falls back to the region default, and the default is read from
    // Region once instead of being repeated as a literal here: the two used to disagree on a
    // corrupted setting and quote tariffs in a currency this build does not use.
    suspend fun getHomeTariff(): Double =
        getString(KEY_HOME_TARIFF, DEFAULT_HOME_TARIFF).parseNumericSetting() ?: DEFAULT_HOME_TARIFF.toDouble()

    suspend fun getDcTariff(): Double =
        getString(KEY_DC_TARIFF, DEFAULT_DC_TARIFF).parseNumericSetting() ?: DEFAULT_DC_TARIFF.toDouble()

    suspend fun getCurrency(): Currency {
        val code = getString(KEY_CURRENCY, DEFAULT_CURRENCY)
        val custom = if (code == CUSTOM_CURRENCY_CODE) getString(KEY_CURRENCY_CUSTOM, "") else ""
        return resolveCurrency(code, custom)
    }

    /** Saves a user-defined currency symbol (trimmed, capped at [CUSTOM_CURRENCY_MAX_CHARS]); blank returns false and changes nothing. */
    suspend fun setCustomCurrency(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        setStrings(mapOf(
            KEY_CURRENCY to CUSTOM_CURRENCY_CODE,
            KEY_CURRENCY_CUSTOM to trimmed.take(CUSTOM_CURRENCY_MAX_CHARS),
        ))
        return true
    }

    suspend fun getCurrencySymbol(): String = getCurrency().symbol

    suspend fun getTyrePressureUnit(): TyrePressureUnit.Unit =
        TyrePressureUnit.fromSetting(getString(KEY_PRESSURE_UNIT, DEFAULT_PRESSURE_UNIT))

    suspend fun getTripCostTariffKey(): String =
        getString(KEY_TRIP_COST_TARIFF, "home")

    /**
     * Mirrors the period in force today into the three flat tariff keys. Nothing reads a
     * period directly except [com.dika.app.domain.cost.CostCalculator]; every pre-period reader
     * keeps working off these keys.
     */
    suspend fun mirrorCurrentTariffPeriod(homeRate: Double, dcRate: Double, tripRule: String) =
        setStrings(mapOf(
            KEY_HOME_TARIFF to homeRate.toString(),
            KEY_DC_TARIFF to dcRate.toString(),
            KEY_TRIP_COST_TARIFF to tripRule,
        ))

    /** Live (good, bad) pair for UI coloring. Emits on every Settings edit. */
    fun observeConsumptionThresholds(): Flow<Pair<Double, Double>> = combine(
        observeString(KEY_CONSUMPTION_GOOD).map {
            it?.parseNumericSetting() ?: DEFAULT_CONSUMPTION_GOOD.toDouble()
        },
        observeString(KEY_CONSUMPTION_BAD).map {
            it?.parseNumericSetting() ?: DEFAULT_CONSUMPTION_BAD.toDouble()
        },
    ) { good, bad -> good to bad }

    suspend fun getCustomConsumptionGoodThreshold(): Double? =
        settingsDao.get(KEY_CONSUMPTION_GOOD)?.parseNumericSetting()

    suspend fun getCustomConsumptionBadThreshold(): Double? =
        settingsDao.get(KEY_CONSUMPTION_BAD)?.parseNumericSetting()

    suspend fun getRangeCalcMethod(): String =
        getString(KEY_RANGE_CALC_METHOD, DEFAULT_RANGE_CALC_METHOD)

    suspend fun setRangeCalcMethod(value: String) =
        setString(KEY_RANGE_CALC_METHOD, value)

    private fun manualRangePointToJson(p: ManualRangePoint): JSONObject = JSONObject().apply {
        put("temperatureC", p.temperatureC)
        put("consumptionKwhPer100Km", p.consumptionKwhPer100Km)
        put("rangeKmAt100Soc", p.rangeKmAt100Soc ?: JSONObject.NULL)
    }

    private fun manualRangePointFromJson(o: JSONObject): ManualRangePoint = ManualRangePoint(
        temperatureC = o.getInt("temperatureC"),
        consumptionKwhPer100Km = o.getDouble("consumptionKwhPer100Km"),
        rangeKmAt100Soc = if (o.isNull("rangeKmAt100Soc")) null else o.getDouble("rangeKmAt100Soc"),
    )

    suspend fun getManualRangeTable(): List<ManualRangePoint> {
        val raw = getString(KEY_MANUAL_RANGE_TABLE, "")
        if (raw.isBlank()) return defaultManualRangeTable()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i -> manualRangePointFromJson(arr.getJSONObject(i)) }
                .ifEmpty { defaultManualRangeTable() }
        } catch (_: Exception) {
            defaultManualRangeTable()
        }
    }

    suspend fun setManualRangeTable(points: List<ManualRangePoint>) {
        val arr = JSONArray()
        points.sortedByDescending { it.temperatureC }.forEach { arr.put(manualRangePointToJson(it)) }
        setString(KEY_MANUAL_RANGE_TABLE, arr.toString())
    }

    suspend fun resetManualRangeTable() = setManualRangeTable(defaultManualRangeTable())

    suspend fun getLastEnergyImportTs(): Long =
        getString(KEY_LAST_ENERGYDATA_IMPORT_TS, "0").toLongOrNull() ?: 0L

    suspend fun setLastEnergyImportTs(ts: Long) =
        setString(KEY_LAST_ENERGYDATA_IMPORT_TS, ts.toString())

    suspend fun isSetupCompleted(): Boolean =
        getString(KEY_SETUP_COMPLETED, "false") == "true"

    suspend fun setSetupCompleted() = setString(KEY_SETUP_COMPLETED, "true")

    suspend fun isDedupCleanupDone(): Boolean =
        getString(KEY_DEDUP_CLEANUP_DONE, "false") == "true"

    suspend fun setDedupCleanupDone() =
        setString(KEY_DEDUP_CLEANUP_DONE, "true")

    suspend fun isEnergyIdsRecycled(): Boolean =
        getString(KEY_ENERGY_IDS_RECYCLED, "false") == "true"

    suspend fun setEnergyIdsRecycled() =
        setString(KEY_ENERGY_IDS_RECYCLED, "true")

    suspend fun isIdleDrainCleanupDone(): Boolean =
        getString(KEY_IDLE_DRAIN_CLEANUP_DONE, "false") == "true"

    suspend fun setIdleDrainCleanupDone() =
        setString(KEY_IDLE_DRAIN_CLEANUP_DONE, "true")

    suspend fun isConsumptionRecalcDone(): Boolean =
        getString(KEY_CONSUMPTION_RECALC_DONE, "false") == "true"

    suspend fun setConsumptionRecalcDone() =
        setString(KEY_CONSUMPTION_RECALC_DONE, "true")

    suspend fun isEnergyKwhSanityDone(): Boolean =
        getString(KEY_ENERGY_KWH_SANITY_DONE, "false") == "true"

    suspend fun setEnergyKwhSanityDone() =
        setString(KEY_ENERGY_KWH_SANITY_DONE, "true")

    suspend fun isNativeKwhSanityDone(): Boolean =
        getString(KEY_NATIVE_KWH_SANITY_DONE, "false") == "true"

    suspend fun setNativeKwhSanityDone() =
        setString(KEY_NATIVE_KWH_SANITY_DONE, "true")

    suspend fun isIdleDrainV2CleanupDone(): Boolean =
        getString(KEY_IDLE_DRAIN_V2_CLEANUP, "false") == "true"

    suspend fun setIdleDrainV2CleanupDone() =
        setString(KEY_IDLE_DRAIN_V2_CLEANUP, "true")

    suspend fun isDriveModeRuleMigrationDone(): Boolean =
        getString(KEY_DRIVEMODE_RULE_MIGRATION, "false") == "true"

    suspend fun setDriveModeRuleMigrationDone() =
        setString(KEY_DRIVEMODE_RULE_MIGRATION, "true")

    suspend fun isTrunkRuleMigrationDone(): Boolean =
        getString(KEY_TRUNK_RULE_MIGRATION, "false") == "true"

    suspend fun setTrunkRuleMigrationDone() =
        setString(KEY_TRUNK_RULE_MIGRATION, "true")

    suspend fun isPowerStateRuleMigrationDone(): Boolean =
        getString(KEY_POWERSTATE_RULE_MIGRATION, "false") == "true"

    suspend fun setPowerStateRuleMigrationDone() =
        setString(KEY_POWERSTATE_RULE_MIGRATION, "true")

    suspend fun isTelegramRuleMigrationDone(): Boolean =
        getString(KEY_TELEGRAM_RULE_MIGRATION, "false") == "true"

    suspend fun setTelegramRuleMigrationDone() =
        setString(KEY_TELEGRAM_RULE_MIGRATION, "true")

    suspend fun getDataSource(): DataSource = DataSource.ENERGYDATA

    suspend fun getChargingBaselineSoc(): Int? =
        getString(KEY_CHARGING_BASELINE_SOC, "").toIntOrNull()

    suspend fun getChargePending(): Boolean =
        getString(KEY_CHARGE_PENDING, "") == "true"

    suspend fun setChargePending(pending: Boolean) =
        setString(KEY_CHARGE_PENDING, pending.toString())

    suspend fun getLastMileageKm(): Float? =
        getString(KEY_LAST_MILEAGE_KM, "").toFloatOrNull()

    suspend fun getLastCapacityKwh(): Float? =
        getString(KEY_LAST_CAPACITY_KWH, "").toFloatOrNull()

    suspend fun getBmsLifetimeKwhLast(): Float? =
        getString(KEY_BMS_LIFETIME_KWH_LAST, "").toFloatOrNull()?.takeIf { it > 0f }

    suspend fun setBmsLifetimeKwhLast(kwh: Float) {
        if (kwh > 0f) setString(KEY_BMS_LIFETIME_KWH_LAST, kwh.toString())
    }

    suspend fun getLastStateTs(): Long =
        getString(KEY_LAST_STATE_TS, "0").toLongOrNull() ?: 0L

    /** Trip 1/2 dashboard counter anchors (n = 1 or 2). Generic settings rows, no migration. */
    suspend fun getTripResetState(n: Int): TripResetState = TripResetState(
        resetTs = getString("trip${n}_reset_ts", "0").toLongOrNull() ?: 0L,
        corrKm = getString("trip${n}_corr_km", "0").toDoubleOrNull() ?: 0.0,
        corrKwh = getString("trip${n}_corr_kwh", "0").toDoubleOrNull() ?: 0.0,
        corrMs = getString("trip${n}_corr_ms", "0").toLongOrNull() ?: 0L,
        excludeStraddling = getString("trip${n}_corr_excl", "0") == "1",
        unrecordedLandedKwh = getString("trip${n}_corr_unrec_kwh", "0").toDoubleOrNull() ?: 0.0,
    )

    /** All 6 keys written in a single Room transaction so a process kill cannot
     *  leave a partial anchor (e.g. resetTs updated but corrMs stale). */
    suspend fun setTripResetState(n: Int, state: TripResetState) = setStrings(mapOf(
        "trip${n}_reset_ts" to state.resetTs.toString(),
        "trip${n}_corr_km" to state.corrKm.toString(),
        "trip${n}_corr_kwh" to state.corrKwh.toString(),
        "trip${n}_corr_ms" to state.corrMs.toString(),
        "trip${n}_corr_excl" to if (state.excludeStraddling) "1" else "0",
        "trip${n}_corr_unrec_kwh" to state.unrecordedLandedKwh.toString(),
    ))

    /** Trip 1/2 auto-reset after charging (#235); unknown or absent value = OFF. */
    suspend fun getTripAutoResetMode(n: Int): TripAutoResetMode =
        TripAutoResetMode.fromKey(settingsDao.get("trip${n}_auto_reset"))

    suspend fun setTripAutoResetMode(n: Int, mode: TripAutoResetMode) =
        setString("trip${n}_auto_reset", mode.key)

    fun observeTripAutoResetMode(n: Int): Flow<TripAutoResetMode> =
        observeString("trip${n}_auto_reset").map { TripAutoResetMode.fromKey(it) }

    /** «Разъём для зарядки»; unknown or absent value = GB/T. */
    suspend fun getChargeConnector(): ChargeConnector =
        ChargeConnector.fromKey(settingsDao.get(KEY_CHARGE_CONNECTOR))

    suspend fun setChargeConnector(connector: ChargeConnector) =
        setString(KEY_CHARGE_CONNECTOR, connector.key)

    // --- Automatic backup (#237) ---

    suspend fun getAutoBackupPeriod(): AutoBackupPeriod =
        AutoBackupPeriod.fromKey(settingsDao.get(KEY_AUTO_BACKUP_PERIOD))

    suspend fun setAutoBackupPeriod(period: AutoBackupPeriod) =
        setString(KEY_AUTO_BACKUP_PERIOD, period.key)

    fun observeAutoBackupPeriod(): Flow<AutoBackupPeriod> =
        observeString(KEY_AUTO_BACKUP_PERIOD).map { AutoBackupPeriod.fromKey(it) }

    suspend fun getAutoBackupLastTs(): Long =
        getString(KEY_AUTO_BACKUP_LAST_TS, "0").toLongOrNull() ?: 0L

    suspend fun setAutoBackupLastTs(ts: Long) =
        setString(KEY_AUTO_BACKUP_LAST_TS, ts.toString())

    fun observeAutoBackupLastTs(): Flow<Long> =
        observeString(KEY_AUTO_BACKUP_LAST_TS).map { it?.toLongOrNull() ?: 0L }

    suspend fun getAutoBackupLastResult(): String =
        getString(KEY_AUTO_BACKUP_LAST_RESULT, "")

    suspend fun setAutoBackupLastResult(result: String) =
        setString(KEY_AUTO_BACKUP_LAST_RESULT, result)

    fun observeAutoBackupLastResult(): Flow<String> =
        observeString(KEY_AUTO_BACKUP_LAST_RESULT).map { it.orEmpty() }

    suspend fun getAutoBackupParts(): Set<BackupPart> =
        BackupPart.parseCsv(settingsDao.get(KEY_AUTO_BACKUP_PARTS))

    suspend fun setAutoBackupParts(parts: Set<BackupPart>) =
        setString(KEY_AUTO_BACKUP_PARTS, BackupPart.toCsv(parts))

    fun observeAutoBackupParts(): Flow<Set<BackupPart>> =
        observeString(KEY_AUTO_BACKUP_PARTS).map { BackupPart.parseCsv(it) }

    suspend fun getManualBackupParts(): Set<BackupPart> =
        BackupPart.parseCsv(settingsDao.get(KEY_MANUAL_BACKUP_PARTS))

    suspend fun setManualBackupParts(parts: Set<BackupPart>) =
        setString(KEY_MANUAL_BACKUP_PARTS, BackupPart.toCsv(parts))

    suspend fun getTyreSets(): String =
        getString(KEY_TYRE_SETS, "")

    suspend fun setTyreSets(json: String) =
        setString(KEY_TYRE_SETS, json)

    suspend fun getAutomationRuleOrder(): String =
        getString(KEY_AUTOMATION_RULE_ORDER, "")

    suspend fun setAutomationRuleOrder(ids: String) =
        setString(KEY_AUTOMATION_RULE_ORDER, ids)

    suspend fun isMigrationV2_4_17Done(): Boolean =
        getString(KEY_MIGRATION_V2_4_17, "false") == "true"

    suspend fun setMigrationV2_4_17Done() =
        setString(KEY_MIGRATION_V2_4_17, "true")

    suspend fun isInsightCacheV2MigrationDone(): Boolean =
        getString(KEY_INSIGHT_CACHE_V2_MIGRATION_DONE, "false") == "true"

    suspend fun setInsightCacheV2MigrationDone() =
        setString(KEY_INSIGHT_CACHE_V2_MIGRATION_DONE, "true")

    // --- Voice settings ---

    // Both are on until the owner turns them off: the app replaces the car's own voice assistant, and
    // an install that stays silent until someone finds two switches in Settings is not a replacement.
    suspend fun isVoiceEnabled(): Boolean =
        getString(KEY_VOICE_ENABLED, DEFAULT_VOICE_ENABLED.toString()) == "true"

    suspend fun setVoiceEnabled(enabled: Boolean) =
        setString(KEY_VOICE_ENABLED, enabled.toString())

    suspend fun getVoiceKeycode(): Int =
        getString(KEY_VOICE_KEYCODE, "").toIntOrNull() ?: 0

    suspend fun setVoiceKeycode(keycode: Int) =
        setString(KEY_VOICE_KEYCODE, keycode.toString())

    suspend fun isTtsEnabled(): Boolean =
        getString(KEY_TTS_ENABLED, "true") == "true"

    suspend fun setTtsEnabled(enabled: Boolean) =
        setString(KEY_TTS_ENABLED, enabled.toString())

    /**
     * The wake word is on until the owner turns it off, and its phrase is one of
     * [com.dika.voice.input.WakeWords] — an unknown or absent id means the default, never "no phrase".
     */
    suspend fun isWakeWordEnabled(): Boolean =
        getString(KEY_WAKE_WORD_ENABLED, DEFAULT_WAKE_WORD_ENABLED.toString()) == "true"

    suspend fun setWakeWordEnabled(enabled: Boolean) =
        setString(KEY_WAKE_WORD_ENABLED, enabled.toString())

    suspend fun getWakeWordId(): String =
        getString(KEY_WAKE_WORD_ID, "")

    suspend fun setWakeWordId(id: String) =
        setString(KEY_WAKE_WORD_ID, id)

    /** Total wakes since install; the settings row shows it, support asks about it. */
    suspend fun getWakeWordHits(): Int =
        getString(KEY_WAKE_WORD_HITS, "0").toIntOrNull() ?: 0

    suspend fun setWakeWordHits(hits: Int) =
        setString(KEY_WAKE_WORD_HITS, hits.coerceAtLeast(0).toString())

    /** A finished log recording goes to debug.cosvast.com automatically unless the owner opts out. */
    suspend fun isLogUploadAutoEnabled(): Boolean =
        getString(KEY_LOG_UPLOAD_AUTO, "true") == "true"

    suspend fun setLogUploadAutoEnabled(enabled: Boolean) =
        setString(KEY_LOG_UPLOAD_AUTO, enabled.toString())


    /**
     * One-shot: if KEY_DATA_SOURCE is still "DIPLUS" (persisted by a pre-native-stack
     * version), overwrite it to "ENERGYDATA". The DIPLUS enum value was removed in
     * the native-stack migration; leaving the stale string in storage is harmless but
     * confusing for future readers.
     */
    suspend fun migrateDataSourceIfNeeded() {
        if (getString(KEY_MIGRATION_V281_DATA_SOURCE, "false") == "true") return
        val stored = getString(KEY_DATA_SOURCE, "")
        if (stored == "DIPLUS") {
            setString(KEY_DATA_SOURCE, "ENERGYDATA")
        }
        setString(KEY_MIGRATION_V281_DATA_SOURCE, "true")
    }
}
